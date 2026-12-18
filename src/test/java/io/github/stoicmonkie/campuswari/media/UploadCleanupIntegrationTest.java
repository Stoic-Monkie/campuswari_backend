package io.github.stoicmonkie.campuswari.media;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.media.ObjectStorage.Area;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The upload part of the cleanup job: rows are written directly with chosen states and ages, files go in the in-memory storage. */
@IntegrationTest
class UploadCleanupIntegrationTest {

    private static final Duration GRACE = Duration.ofDays(1);
    private static final byte[] BYTES = {1, 2, 3};

    @Autowired
    private UploadCleanup cleanup;
    @Autowired
    private ObjectStorage objectStorage;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;
    @Autowired
    private Clock clock;

    private InMemoryObjectStorage storage;
    private ApiTestKit kit;
    private Instant now;

    @BeforeEach
    void setUp() {
        storage = (InMemoryObjectStorage) objectStorage;
        storage.clear();
        kit = new ApiTestKit(jdbc, users, encoder, props);
        now = clock.instant();
    }

    private record Row(UUID id, String incomingKey, String publicKey) {
    }

    private static String hex48() {
        return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "").substring(0, 48);
    }

    /** Inserts an upload row and puts the matching files in storage. */
    private Row upload(User owner, String status, Instant expiresAt, Instant updatedAt) {
        String incomingKey = "in/" + hex48();
        String publicKey = status.equals("READY") || status.equals("ATTACHED") ? "img/" + hex48() + ".jpg" : null;
        UUID id = jdbc.sql("INSERT INTO uploads (owner_id, purpose, status, declared_content_type, declared_size, incoming_key, "
                        + "public_key, expires_at, created_at, updated_at) VALUES (:o, 'POST_IMAGE', :s, 'image/jpeg', 10, :ik, :pk, :e, :u, :u) RETURNING id")
                .param("o", owner.id()).param("s", status).param("ik", incomingKey).param("pk", publicKey)
                .param("e", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .param("u", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
                .query(UUID.class).single();
        if (status.equals("PENDING")) {
            storage.put(Area.INCOMING, incomingKey, "image/jpeg", BYTES);
        }
        if (publicKey != null) {
            storage.put(Area.PUBLIC, publicKey, "image/jpeg", BYTES);
        }
        return new Row(id, incomingKey, publicKey);
    }

    private boolean rowExists(Row r) {
        return kit.count("SELECT count(*) FROM uploads WHERE id = :id", Map.of("id", r.id())) == 1;
    }

    private Instant ago(Duration d) {
        return now.minus(d);
    }

    // ---- pending and rejected ----

    @Test
    void abandonedSlotsAreRemovedWithTheirRawFile() {
        User user = kit.verifiedUser();
        Row abandoned = upload(user, "PENDING", ago(Duration.ofDays(3)), ago(Duration.ofDays(3)));
        Row stillOpen = upload(user, "PENDING", now.plus(Duration.ofMinutes(10)), now);
        Row justClosed = upload(user, "PENDING", ago(Duration.ofHours(2)), ago(Duration.ofHours(3)));   // inside the grace

        UploadCleanup.Result result = cleanup.run(GRACE, 100);

        assertThat(rowExists(abandoned)).isFalse();
        assertThat(storage.exists(Area.INCOMING, abandoned.incomingKey())).isFalse();
        assertThat(rowExists(stillOpen)).isTrue();
        assertThat(storage.exists(Area.INCOMING, stillOpen.incomingKey())).isTrue();
        assertThat(rowExists(justClosed)).isTrue();
        assertThat(result.pending()).isEqualTo(1);
    }

    @Test
    void oldRejectedRowsAreRemovedAndRecentOnesKept() {
        User user = kit.verifiedUser();
        Row old = upload(user, "REJECTED", ago(Duration.ofDays(3)), ago(Duration.ofDays(3)));
        Row recent = upload(user, "REJECTED", ago(Duration.ofDays(3)), ago(Duration.ofHours(1)));

        UploadCleanup.Result result = cleanup.run(GRACE, 100);

        assertThat(rowExists(old)).isFalse();
        assertThat(rowExists(recent)).isTrue();
        assertThat(result.rejected()).isEqualTo(1);
    }

    // ---- finished but never used ----

    @Test
    void finishedUploadsNobodyUsedAreRemovedWithTheirPublicFile() {
        User user = kit.verifiedUser();
        Row unused = upload(user, "READY", now.plus(Duration.ofHours(1)), ago(Duration.ofDays(3)));
        Row fresh = upload(user, "READY", now.plus(Duration.ofHours(1)), ago(Duration.ofHours(2)));

        UploadCleanup.Result result = cleanup.run(GRACE, 100);

        assertThat(rowExists(unused)).isFalse();
        assertThat(storage.exists(Area.PUBLIC, unused.publicKey())).isFalse();
        assertThat(rowExists(fresh)).isTrue();
        assertThat(storage.exists(Area.PUBLIC, fresh.publicKey())).isTrue();
        assertThat(result.unused()).isEqualTo(1);
    }

    // ---- attached: used or orphaned ----

    private void pointPostAt(User author, String imageUrl) {
        UUID post = kit.insertPost(author, "with image", ApiTestKit.BASE);
        jdbc.sql("UPDATE posts SET image_url = :u WHERE id = :id").param("u", imageUrl).param("id", post).update();
    }

    private UUID pointPostAtAndReturn(User author, String imageUrl) {
        UUID post = kit.insertPost(author, "with image", ApiTestKit.BASE);
        jdbc.sql("UPDATE posts SET image_url = :u WHERE id = :id").param("u", imageUrl).param("id", post).update();
        return post;
    }

    @Test
    void anImageUsedByAPostOrAnAvatarIsKeptWhateverTheBaseUrlWas() {
        User user = kit.verifiedUser();
        Row onPost = upload(user, "ATTACHED", ago(Duration.ofDays(5)), ago(Duration.ofDays(5)));
        Row onHiddenPost = upload(user, "ATTACHED", ago(Duration.ofDays(5)), ago(Duration.ofDays(5)));
        Row onAvatar = upload(user, "ATTACHED", ago(Duration.ofDays(5)), ago(Duration.ofDays(5)));
        pointPostAt(user, "https://some-old-domain.example/" + onPost.publicKey());   // base URL changed since: still in use
        UUID hiddenPost = pointPostAtAndReturn(user, "https://media.test.example/" + onHiddenPost.publicKey());
        kit.setPostStatus(hiddenPost, "HIDDEN");
        jdbc.sql("UPDATE users SET avatar_url = :u WHERE id = :id")
                .param("u", "https://media.test.example/" + onAvatar.publicKey()).param("id", user.id()).update();

        UploadCleanup.Result result = cleanup.run(GRACE, 100);

        for (Row kept : new Row[]{onPost, onHiddenPost, onAvatar}) {
            assertThat(rowExists(kept)).isTrue();
            assertThat(storage.exists(Area.PUBLIC, kept.publicKey())).isTrue();
        }
        assertThat(result.orphaned()).isZero();
    }

    @Test
    void anImageNothingPointsToAnyMoreIsRemoved() {
        User user = kit.verifiedUser();
        Row replacedAvatar = upload(user, "ATTACHED", ago(Duration.ofDays(5)), ago(Duration.ofDays(5)));
        Row deletedPostImage = upload(user, "ATTACHED", ago(Duration.ofDays(5)), ago(Duration.ofDays(5)));
        Row recentlyAttached = upload(user, "ATTACHED", ago(Duration.ofHours(1)), ago(Duration.ofHours(1)));   // inside the grace
        UUID gone = pointPostAtAndReturn(user, "https://media.test.example/" + deletedPostImage.publicKey());
        kit.setPostStatus(gone, "DELETED");

        UploadCleanup.Result result = cleanup.run(GRACE, 100);

        assertThat(rowExists(replacedAvatar)).isFalse();
        assertThat(storage.exists(Area.PUBLIC, replacedAvatar.publicKey())).isFalse();
        assertThat(rowExists(deletedPostImage)).isFalse();
        assertThat(storage.exists(Area.PUBLIC, deletedPostImage.publicKey())).isFalse();
        assertThat(rowExists(recentlyAttached)).isTrue();
        assertThat(storage.exists(Area.PUBLIC, recentlyAttached.publicKey())).isTrue();
        assertThat(result.orphaned()).isEqualTo(2);
    }

    @Test
    void usedImagesAreNotStarvedOutOfTheWayOfOrphans() {
        // more used images than the batch size must not stop an orphan behind them from being found
        User user = kit.verifiedUser();
        for (int i = 0; i < 12; i++) {
            Row used = upload(user, "ATTACHED", ago(Duration.ofDays(9)), ago(Duration.ofDays(9)));
            pointPostAt(user, "https://media.test.example/" + used.publicKey());
        }
        Row orphan = upload(user, "ATTACHED", ago(Duration.ofDays(2)), ago(Duration.ofDays(2)));

        cleanup.run(GRACE, 10);

        assertThat(rowExists(orphan)).isFalse();
        assertThat(storage.exists(Area.PUBLIC, orphan.publicKey())).isFalse();
    }

    @Test
    void aSecondRunFindsNothingMore() {
        User user = kit.verifiedUser();
        upload(user, "PENDING", ago(Duration.ofDays(3)), ago(Duration.ofDays(3)));
        upload(user, "READY", now.plus(Duration.ofHours(1)), ago(Duration.ofDays(3)));

        cleanup.run(GRACE, 100);
        UploadCleanup.Result second = cleanup.run(GRACE, 100);

        assertThat(second).isEqualTo(new UploadCleanup.Result(0, 0, 0, 0));
    }

    @Test
    void cleanupRemovesRowsInSeveralBatches() {
        User user = kit.verifiedUser();
        Row[] rows = new Row[25];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = upload(user, "PENDING", ago(Duration.ofDays(3)), ago(Duration.ofDays(3)));
        }

        UploadCleanup.Result result = cleanup.run(GRACE, 10);

        assertThat(result.pending()).isEqualTo(25);
        for (Row r : rows) {
            assertThat(rowExists(r)).isFalse();
        }
        assertThat(storage.count(Area.INCOMING)).isZero();
    }
}
