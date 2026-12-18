package io.github.stoicmonkie.campuswari.support;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The fixtures the post, comment and like tests share: users, tokens, and rows written straight to
 * the database (so a test controls timestamps and states that the API would not let it set).
 * Build one per test in {@code @BeforeEach}.
 */
public final class ApiTestKit {

    public static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final JwtEncoder encoder;
    private final AppProperties props;
    private final List<UUID> createdUserIds = new ArrayList<>();

    public ApiTestKit(JdbcClient jdbc, UserRepository users, JwtEncoder encoder, AppProperties props) {
        this.jdbc = jdbc;
        this.users = users;
        this.encoder = encoder;
        this.props = props;
    }

    // ---- users ----

    public User verifiedUser() {
        User user = unverifiedUser();
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE id = :id").param("id", user.id()).update();
        return users.findById(user.id()).orElseThrow();
    }

    public User unverifiedUser() {
        String username = uniqueName();
        User user = users.insert(username + "@example.edu", username, "Display " + username, "{argon2}not-a-real-hash");
        createdUserIds.add(user.id());
        return user;
    }

    public void setRole(User user, String role) {
        jdbc.sql("UPDATE users SET role = :r WHERE id = :id").param("r", role).param("id", user.id()).update();
    }

    public void suspend(User user) {
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :id").param("id", user.id()).update();
    }

    /**
     * For {@code @CommittingIntegrationTest} only: removes every user this kit created. Their posts,
     * comments and likes go with them (ON DELETE CASCADE).
     */
    public void deleteCreatedUsers() {
        for (UUID id : createdUserIds) {
            jdbc.sql("DELETE FROM users WHERE id = :id").param("id", id).update();
        }
        createdUserIds.clear();
    }

    public static String uniqueName() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    // ---- posts and comments, written directly ----

    public UUID insertPost(User author, String content, Instant createdAt) {
        return jdbc.sql("INSERT INTO posts (author_id, content, created_at) VALUES (:a, :c, :t) RETURNING id")
                .param("a", author.id())
                .param("c", content)
                .param("t", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .query(UUID.class).single();
    }

    public void setPostStatus(UUID postId, String status) {
        jdbc.sql("UPDATE posts SET status = :s WHERE id = :id").param("s", status).param("id", postId).update();
    }

    /** Inserts a visible comment and counts it, exactly as the real code path does. */
    public UUID insertComment(UUID postId, User author, String content, Instant createdAt) {
        UUID id = jdbc.sql("""
                        INSERT INTO comments (post_id, author_id, content, created_at)
                        VALUES (:p, :a, :c, :t) RETURNING id""")
                .param("p", postId)
                .param("a", author.id())
                .param("c", content)
                .param("t", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .query(UUID.class).single();
        jdbc.sql("UPDATE posts SET comment_count = comment_count + 1 WHERE id = :id").param("id", postId).update();
        return id;
    }

    /**
     * Moves a comment out of {@code VISIBLE} (what moderation will do in Patch 9) and takes it off the
     * post's counter, keeping the "count = visible comments" rule true.
     */
    public void hideComment(UUID commentId) {
        UUID postId = jdbc.sql("UPDATE comments SET status = 'HIDDEN' WHERE id = :id AND status = 'VISIBLE' RETURNING post_id")
                .param("id", commentId).query(UUID.class).single();
        jdbc.sql("UPDATE posts SET comment_count = comment_count - 1 WHERE id = :id").param("id", postId).update();
    }

    public String postStatus(UUID postId) {
        return jdbc.sql("SELECT status FROM posts WHERE id = :id").param("id", postId).query(String.class).single();
    }

    public String commentStatus(UUID commentId) {
        return jdbc.sql("SELECT status FROM comments WHERE id = :id").param("id", commentId).query(String.class).single();
    }

    public int likeCount(UUID postId) {
        return count("SELECT like_count FROM posts WHERE id = :id", Map.of("id", postId));
    }

    public int likeRows(UUID postId) {
        return count("SELECT count(*) FROM post_likes WHERE post_id = :id", Map.of("id", postId));
    }

    public int commentCount(UUID postId) {
        return count("SELECT comment_count FROM posts WHERE id = :id", Map.of("id", postId));
    }

    public int visibleCommentRows(UUID postId) {
        return count("SELECT count(*) FROM comments WHERE post_id = :id AND status = 'VISIBLE'", Map.of("id", postId));
    }

    public int count(String sql, Map<String, Object> params) {
        var spec = jdbc.sql(sql);
        for (var entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query(Integer.class).single();
    }

    // ---- tokens ----

    public String tokenFor(UUID userId, String roleClaim) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.security().jwt().issuer())
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(15)))
                .id(UUID.randomUUID().toString())
                .claim("role", roleClaim)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }

    public MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, User user) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user.id(), user.role().name()));
    }
}
