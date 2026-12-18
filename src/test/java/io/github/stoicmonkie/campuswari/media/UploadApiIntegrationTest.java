package io.github.stoicmonkie.campuswari.media;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.media.ObjectStorage.Area;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.awt.Color;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 10 through the real security chain and the test database. Storage is the in-memory implementation
 * ({@code app.media.mode=memory} in the test settings); "the client uploads to the bucket" is simulated by
 * writing the bytes straight into it.
 */
@IntegrationTest
class UploadApiIntegrationTest {

    private static final String BASE_URL = "https://media.test.example";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private ObjectStorage objectStorage;

    private MockMvc mvc;
    private ApiTestKit kit;
    private InMemoryObjectStorage storage;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        kit = new ApiTestKit(jdbc, users, encoder, props);
        storage = (InMemoryObjectStorage) objectStorage;
        storage.clear();
    }

    // =====================================================================================
    // Who may ask
    // =====================================================================================

    @Test
    void bothEndpointsRequireAuthentication() throws Exception {
        mvc.perform(post("/api/uploads").contentType(MediaType.APPLICATION_JSON)
                        .content(slotBody("POST_IMAGE", "image/jpeg", 1000)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/uploads/" + UUID.randomUUID() + "/complete")).andExpect(status().isUnauthorized());
    }

    @Test
    void anUnverifiedAccountCannotRequestAnUpload() throws Exception {
        User unverified = kit.unverifiedUser();

        requestSlot(unverified, "POST_IMAGE", "image/jpeg", 1000)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        assertThat(kit.count("SELECT count(*) FROM uploads", Map.of())).isZero();
    }

    // =====================================================================================
    // Asking for a slot
    // =====================================================================================

    @Test
    void aSlotComesWithAOneShotUrlAndPinnedHeaders() throws Exception {
        User user = kit.verifiedUser();

        String body = requestSlot(user, "POST_IMAGE", "image/jpeg", 1234)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.method").value("PUT"))
                .andExpect(jsonPath("$.uploadUrl").isNotEmpty())
                .andExpect(jsonPath("$.headers['Content-Type']").value("image/jpeg"))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();

        UUID id = UUID.fromString(JsonPath.read(body, "$.uploadId"));
        assertThat(uploadStatus(id)).isEqualTo("PENDING");
        assertThat(kit.count("SELECT count(*) FROM uploads WHERE id = :id AND owner_id = :o",
                Map.of("id", id, "o", user.id()))).isEqualTo(1);
        // object keys are random: nothing about the user or the request is in them
        String key = incomingKey(id);
        assertThat(key).startsWith("in/").doesNotContain(user.username()).doesNotContain(user.id().toString());
    }

    @Test
    void badRequestsAreRefused() throws Exception {
        User user = kit.verifiedUser();

        requestSlot(user, "BANNER", "image/jpeg", 1000).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "image/gif", 1000).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "image/svg+xml", 1000).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "text/html", 1000).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "image/jpeg", 0).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "image/jpeg", -5).andExpect(status().isBadRequest());
        requestSlot(user, "POST_IMAGE", "image/jpeg", 5L * 1024 * 1024 + 1).andExpect(status().isBadRequest());

        for (String broken : List.of("{}", "{\"purpose\":\"POST_IMAGE\"}", "{\"contentType\":\"image/png\",\"size\":10}")) {
            mvc.perform(kit.authed(post("/api/uploads"), user).contentType(MediaType.APPLICATION_JSON).content(broken))
                    .andExpect(status().isBadRequest());
        }
        // unknown fields are refused, like everywhere else
        mvc.perform(kit.authed(post("/api/uploads"), user).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"POST_IMAGE\",\"contentType\":\"image/png\",\"size\":10,\"ownerId\":\""
                                + UUID.randomUUID() + "\",\"incomingKey\":\"x\"}"))
                .andExpect(status().isBadRequest());
        assertThat(kit.count("SELECT count(*) FROM uploads", Map.of())).isZero();
    }

    @Test
    void theLargestAllowedSizeIsAccepted() throws Exception {
        requestSlot(kit.verifiedUser(), "AVATAR", "image/png", 5L * 1024 * 1024).andExpect(status().isCreated());
    }

    // =====================================================================================
    // Completing
    // =====================================================================================

    @Test
    void completingAValidUploadPublishesACleanCopyAndRemovesTheOriginal() throws Exception {
        User user = kit.verifiedUser();
        byte[] original = ImageFixtures.withExif(ImageFixtures.jpeg(80, 40, Color.GREEN), 1, "GPS-LAT-12.345");
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", original.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", original);

        String body = complete(user, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.purpose").value("POST_IMAGE"))
                .andExpect(jsonPath("$.width").value(80))
                .andExpect(jsonPath("$.height").value(40))
                .andReturn().getResponse().getContentAsString();

        String url = JsonPath.read(body, "$.url");
        assertThat(url).startsWith(BASE_URL + "/img/").endsWith(".jpg");
        assertThat(storage.count(Area.INCOMING)).isZero();          // raw file gone
        assertThat(storage.count(Area.PUBLIC)).isEqualTo(1);
        String publicKey = url.substring((BASE_URL + "/").length());
        byte[] stored = storage.read(Area.PUBLIC, publicKey, 10_000_000);
        assertThat(ImageFixtures.contains(stored, "GPS-LAT-12.345")).isFalse();   // metadata gone
        assertThat(ImageFixtures.read(stored)).isNotNull();
        assertThat(uploadStatus(id)).isEqualTo("READY");
    }

    @Test
    void aPngKeepsItsTypeAndExtension() throws Exception {
        User user = kit.verifiedUser();
        byte[] png = ImageFixtures.translucentPng(30, 30);
        UUID id = slot(user, "AVATAR", "image/png", png.length);
        storage.simulateClientUpload(incomingKey(id), "image/png", png);

        complete(user, id).andExpect(status().isOk()).andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.endsWith(".png")));
    }

    @Test
    void completingTwiceIsHarmlessAndGivesTheSameAnswer() throws Exception {
        User user = kit.verifiedUser();
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", jpeg.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", jpeg);

        String first = complete(user, id).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String second = complete(user, id).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(second, "$.url")).isEqualTo(JsonPath.read(first, "$.url"));
        assertThat(storage.count(Area.PUBLIC)).isEqualTo(1);
    }

    @Test
    void completingBeforeTheFileArrivedFailsAndCanBeRetried() throws Exception {
        User user = kit.verifiedUser();
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", jpeg.length);

        complete(user, id).andExpect(status().isBadRequest());
        assertThat(uploadStatus(id)).isEqualTo("PENDING");

        storage.simulateClientUpload(incomingKey(id), "image/jpeg", jpeg);
        complete(user, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"));
    }

    @Test
    void someoneElsesUploadAndAnUnknownUploadLookTheSame() throws Exception {
        User owner = kit.verifiedUser();
        User other = kit.verifiedUser();
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        UUID id = slot(owner, "POST_IMAGE", "image/jpeg", jpeg.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", jpeg);

        String foreign = complete(other, id).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        String unknown = complete(other, UUID.randomUUID()).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(foreign, "$.detail")).isEqualTo(JsonPath.read(unknown, "$.detail"));
        assertThat(uploadStatus(id)).isEqualTo("PENDING");
        assertThat(storage.exists(Area.INCOMING, incomingKey(id))).isTrue();   // untouched
    }

    // ---- refusals ----

    @Test
    void aFileBiggerThanAllowedIsRejectedAndRemoved() throws Exception {
        User user = kit.verifiedUser();
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", 1000);       // declared small
        byte[] huge = new byte[5 * 1024 * 1024 + 10];                  // actually larger than the limit
        huge[0] = (byte) 0xFF;
        huge[1] = (byte) 0xD8;
        huge[2] = (byte) 0xFF;
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", huge);

        complete(user, id).andExpect(status().isBadRequest());

        assertThat(uploadStatus(id)).isEqualTo("REJECTED");
        assertThat(storage.count(Area.INCOMING)).isZero();
        assertThat(storage.count(Area.PUBLIC)).isZero();
        complete(user, id).andExpect(status().isBadRequest());         // a rejected upload stays rejected
    }

    @Test
    void aFileThatIsNotAnImageIsRejected() throws Exception {
        User user = kit.verifiedUser();
        byte[] html = "<html><script>alert(1)</script></html>".getBytes();
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", html.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", html);

        String body = complete(user, id).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("script");   // nothing from the file is echoed
        assertThat(uploadStatus(id)).isEqualTo("REJECTED");
        assertThat(storage.count(Area.INCOMING)).isZero();
        assertThat(storage.count(Area.PUBLIC)).isZero();
    }

    @Test
    void aFileWhoseRealTypeDiffersFromTheDeclaredTypeIsRejected() throws Exception {
        User user = kit.verifiedUser();
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        UUID id = slot(user, "POST_IMAGE", "image/png", jpeg.length);
        storage.simulateClientUpload(incomingKey(id), "image/png", jpeg);

        complete(user, id).andExpect(status().isBadRequest());

        assertThat(uploadStatus(id)).isEqualTo("REJECTED");
        assertThat(storage.count(Area.PUBLIC)).isZero();
    }

    @Test
    void anImageWithAbsurdDimensionsIsRejected() throws Exception {
        User user = kit.verifiedUser();
        byte[] bomb = ImageFixtures.pngHeaderOnly(60_000, 60_000);
        UUID id = slot(user, "POST_IMAGE", "image/png", bomb.length);
        storage.simulateClientUpload(incomingKey(id), "image/png", bomb);

        complete(user, id).andExpect(status().isBadRequest());

        assertThat(uploadStatus(id)).isEqualTo("REJECTED");
    }

    @Test
    void anExpiredSlotCannotBeCompleted() throws Exception {
        User user = kit.verifiedUser();
        byte[] jpeg = ImageFixtures.jpeg(20, 20, Color.RED);
        UUID id = slot(user, "POST_IMAGE", "image/jpeg", jpeg.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", jpeg);
        jdbc.sql("UPDATE uploads SET expires_at = :t WHERE id = :id")
                .param("t", OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)).param("id", id).update();

        complete(user, id).andExpect(status().isBadRequest());

        assertThat(uploadStatus(id)).isEqualTo("REJECTED");
        assertThat(storage.count(Area.INCOMING)).isZero();
        assertThat(storage.count(Area.PUBLIC)).isZero();
    }

    // =====================================================================================
    // Attaching to a post
    // =====================================================================================

    @Test
    void aPostCanCarryAnImageAndItShowsEverywhere() throws Exception {
        User author = kit.verifiedUser();
        UUID upload = readyUpload(author, "POST_IMAGE");

        String body = createPost(author, "look at this", upload)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imageUrl").value(org.hamcrest.Matchers.startsWith(BASE_URL + "/img/")))
                .andReturn().getResponse().getContentAsString();
        String postId = JsonPath.read(body, "$.id");
        String url = JsonPath.read(body, "$.imageUrl");

        assertThat(uploadStatus(upload)).isEqualTo("ATTACHED");
        mvc.perform(kit.authed(get("/api/posts/" + postId), author)).andExpect(jsonPath("$.imageUrl").value(url));
        mvc.perform(kit.authed(get("/api/posts"), author)).andExpect(jsonPath("$.items[0].imageUrl").value(url));
        mvc.perform(kit.authed(get("/api/users/" + author.username() + "/posts"), author))
                .andExpect(jsonPath("$.items[0].imageUrl").value(url));
    }

    @Test
    void aPostWithoutAnImageHasNoImageUrl() throws Exception {
        User author = kit.verifiedUser();

        createPost(author, "text only", null)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imageUrl").doesNotExist());
    }

    @Test
    void anUploadCanBeUsedOnlyOnce() throws Exception {
        User author = kit.verifiedUser();
        UUID upload = readyUpload(author, "POST_IMAGE");
        createPost(author, "first", upload).andExpect(status().isCreated());

        createPost(author, "second", upload).andExpect(status().isBadRequest());

        assertThat(kit.count("SELECT count(*) FROM posts", Map.of())).isEqualTo(1);
    }

    @Test
    void anUploadThatIsNotUsableGivesTheSameGenericAnswer() throws Exception {
        User author = kit.verifiedUser();
        User other = kit.verifiedUser();
        UUID someoneElses = readyUpload(other, "POST_IMAGE");
        UUID pending = slot(author, "POST_IMAGE", "image/jpeg", 1000);
        UUID wrongPurpose = readyUpload(author, "AVATAR");
        UUID unknown = UUID.randomUUID();

        String[] details = new String[4];
        UUID[] ids = {someoneElses, pending, wrongPurpose, unknown};
        for (int i = 0; i < ids.length; i++) {
            String body = createPost(author, "nope", ids[i]).andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString();
            details[i] = JsonPath.read(body, "$.detail");
        }

        assertThat(details).containsOnly(details[0]);
        assertThat(kit.count("SELECT count(*) FROM posts", Map.of())).isZero();
        assertThat(uploadStatus(someoneElses)).isEqualTo("READY");   // not consumed by the failed attempt
        assertThat(uploadStatus(wrongPurpose)).isEqualTo("READY");
    }

    @Test
    void aPostThatFailsValidationDoesNotUseUpTheUpload() throws Exception {
        User author = kit.verifiedUser();
        UUID upload = readyUpload(author, "POST_IMAGE");

        createPost(author, "   ", upload).andExpect(status().isBadRequest());

        assertThat(uploadStatus(upload)).isEqualTo("READY");
        createPost(author, "now with text", upload).andExpect(status().isCreated());
    }

    @Test
    void aClientCannotSetTheImageUrlDirectly() throws Exception {
        User author = kit.verifiedUser();

        for (String field : List.of("\"imageUrl\":\"https://evil.example/x.png\"", "\"image_url\":\"https://evil.example/x.png\"")) {
            mvc.perform(kit.authed(post("/api/posts"), author).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"hi\"," + field + "}"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(kit.count("SELECT count(*) FROM posts", Map.of())).isZero();
    }

    // =====================================================================================
    // Avatars
    // =====================================================================================

    @Test
    void anAvatarCanBeSetFromAnUpload() throws Exception {
        User user = kit.verifiedUser();
        UUID upload = readyUpload(user, "AVATAR");

        String body = mvc.perform(kit.authed(patch("/api/users/me"), user).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatarUploadId\":\"" + upload + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.startsWith(BASE_URL + "/img/")))
                .andReturn().getResponse().getContentAsString();
        String url = JsonPath.read(body, "$.avatarUrl");

        assertThat(uploadStatus(upload)).isEqualTo("ATTACHED");
        mvc.perform(kit.authed(get("/api/users/" + user.username()), user)).andExpect(jsonPath("$.avatarUrl").value(url));
        kit.insertPost(user, "hello", ApiTestKit.BASE);
        mvc.perform(kit.authed(get("/api/posts"), user)).andExpect(jsonPath("$.items[0].author.avatarUrl").value(url));
    }

    @Test
    void anAvatarUploadCannotBeReusedOrTakenFromSomeoneElse() throws Exception {
        User user = kit.verifiedUser();
        User other = kit.verifiedUser();
        UUID mine = readyUpload(user, "AVATAR");
        UUID theirs = readyUpload(other, "AVATAR");
        UUID postImage = readyUpload(user, "POST_IMAGE");

        patchAvatar(user, mine).andExpect(status().isOk());
        patchAvatar(user, mine).andExpect(status().isBadRequest());          // already used
        patchAvatar(user, theirs).andExpect(status().isBadRequest());         // not yours
        patchAvatar(user, postImage).andExpect(status().isBadRequest());      // wrong purpose
        assertThat(uploadStatus(theirs)).isEqualTo("READY");
    }

    @Test
    void profileUpdatesWithoutAnAvatarStillWork() throws Exception {
        User user = kit.verifiedUser();

        mvc.perform(kit.authed(patch("/api/users/me"), user).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"hello there\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").value("hello there"));
        mvc.perform(kit.authed(patch("/api/users/me"), user).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private static String slotBody(String purpose, String contentType, long size) {
        return "{\"purpose\":\"" + purpose + "\",\"contentType\":\"" + contentType + "\",\"size\":" + size + "}";
    }

    private ResultActions requestSlot(User user, String purpose, String contentType, long size) throws Exception {
        return mvc.perform(kit.authed(post("/api/uploads"), user).contentType(MediaType.APPLICATION_JSON)
                .content(slotBody(purpose, contentType, size)));
    }

    private UUID slot(User user, String purpose, String contentType, long size) throws Exception {
        String body = requestSlot(user, purpose, contentType, size).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.uploadId"));
    }

    private ResultActions complete(User user, UUID id) throws Exception {
        return mvc.perform(kit.authed(post("/api/uploads/" + id + "/complete"), user));
    }

    /** A finished upload, ready to be attached. */
    private UUID readyUpload(User user, String purpose) throws Exception {
        byte[] jpeg = ImageFixtures.jpeg(24, 24, Color.CYAN);
        UUID id = slot(user, purpose, "image/jpeg", jpeg.length);
        storage.simulateClientUpload(incomingKey(id), "image/jpeg", jpeg);
        complete(user, id).andExpect(status().isOk());
        return id;
    }

    private ResultActions createPost(User author, String content, UUID imageUploadId) throws Exception {
        String json = imageUploadId == null
                ? "{\"content\":\"" + content + "\"}"
                : "{\"content\":\"" + content + "\",\"imageUploadId\":\"" + imageUploadId + "\"}";
        return mvc.perform(kit.authed(post("/api/posts"), author).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions patchAvatar(User user, UUID uploadId) throws Exception {
        return mvc.perform(kit.authed(patch("/api/users/me"), user).contentType(MediaType.APPLICATION_JSON)
                .content("{\"avatarUploadId\":\"" + uploadId + "\"}"));
    }

    private String uploadStatus(UUID uploadId) {
        return jdbc.sql("SELECT status FROM uploads WHERE id = :id").param("id", uploadId).query(String.class).single();
    }

    private String incomingKey(UUID uploadId) {
        return jdbc.sql("SELECT incoming_key FROM uploads WHERE id = :id").param("id", uploadId).query(String.class).single();
    }
}
