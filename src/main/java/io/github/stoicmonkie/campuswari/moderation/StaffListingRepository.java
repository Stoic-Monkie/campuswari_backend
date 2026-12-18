package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffCommentResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffPostResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffUserResponse;
import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * All SQL for the staff listings (Patch 14): hidden posts, hidden comments, accounts by status. Reads only.
 *
 * <p>Same rules as the feed ({@code PostRepository}): named parameters only, keyset paging on
 * {@code (created_at, id)} newest first, and the first page and the later pages are separate SQL strings so
 * PostgreSQL keeps using the index.
 *
 * <p>Unlike the feed, nothing here filters by block or by the author's status: staff see hidden content and
 * the accounts behind it (that is the point), and the author's status is returned so the screen can act on it.
 *
 * <p><b>The status is written into the SQL, not bound.</b> The hidden-content indexes are <i>partial</i>
 * ({@code WHERE status = 'HIDDEN'}); a bound status could lead PostgreSQL to a generic plan that cannot use
 * them. The values come from fixed constants chosen by the service after validation, never from request text.
 */
@Repository
class StaffListingRepository {

    private static final String POST_SELECT = """
            SELECT p.id, p.author_id, u.username, u.display_name, u.avatar_url, u.status AS author_status,
                   p.content, p.image_url, p.status, p.like_count, p.comment_count, p.created_at
            FROM posts p
            JOIN users u ON u.id = p.author_id
            WHERE p.status = 'HIDDEN'""";
    private static final String POST_ORDER = " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit";

    private static final String COMMENT_SELECT = """
            SELECT c.id, c.post_id, c.author_id, u.username, u.display_name, u.avatar_url, u.status AS author_status,
                   c.content, c.status, c.created_at
            FROM comments c
            JOIN users u ON u.id = c.author_id
            WHERE c.status = 'HIDDEN'""";
    private static final String COMMENT_ORDER = " ORDER BY c.created_at DESC, c.id DESC LIMIT :limit";

    private static final String USER_COLUMNS = "SELECT id, username, display_name, avatar_url, role, status, created_at FROM users WHERE ";
    private static final String USER_ORDER = " ORDER BY created_at DESC, id DESC LIMIT :limit";
    /** {@code !} is the LIKE escape character: the search text is escaped with it, see {@link #escapeLike}. */
    private static final String USER_PREFIX = " AND username LIKE :prefix ESCAPE '!'";
    private static final String AFTER_PLAIN = " AND (created_at, id) < (:afterTs, :afterId)";

    private static final RowMapper<StaffPostResponse> POST_MAPPER = (rs, n) -> new StaffPostResponse(
            rs.getObject("id", UUID.class),
            new AuthorResponse(rs.getObject("author_id", UUID.class), rs.getString("username"),
                    rs.getString("display_name"), rs.getString("avatar_url")),
            rs.getString("author_status"),
            rs.getString("content"),
            rs.getString("image_url"),
            rs.getString("status"),
            rs.getInt("like_count"),
            rs.getInt("comment_count"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<StaffCommentResponse> COMMENT_MAPPER = (rs, n) -> new StaffCommentResponse(
            rs.getObject("id", UUID.class),
            rs.getObject("post_id", UUID.class),
            new AuthorResponse(rs.getObject("author_id", UUID.class), rs.getString("username"),
                    rs.getString("display_name"), rs.getString("avatar_url")),
            rs.getString("author_status"),
            rs.getString("content"),
            rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final RowMapper<StaffUserResponse> USER_MAPPER = (rs, n) -> new StaffUserResponse(
            rs.getObject("id", UUID.class),
            rs.getString("username"),
            rs.getString("display_name"),
            rs.getString("avatar_url"),
            rs.getString("role"),
            rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    StaffListingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Hidden posts, newest first, strictly older than {@code after} when given. */
    List<StaffPostResponse> hiddenPosts(Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(POST_SELECT + POST_ORDER)
                    .param("limit", limit)
                    .query(POST_MAPPER)
                    .list();
        }
        return jdbc.sql(POST_SELECT + " AND (p.created_at, p.id) < (:afterTs, :afterId)" + POST_ORDER)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(POST_MAPPER)
                .list();
    }

    /** Hidden comments, newest first, strictly older than {@code after} when given. */
    List<StaffCommentResponse> hiddenComments(Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(COMMENT_SELECT + COMMENT_ORDER)
                    .param("limit", limit)
                    .query(COMMENT_MAPPER)
                    .list();
        }
        return jdbc.sql(COMMENT_SELECT + " AND (c.created_at, c.id) < (:afterTs, :afterId)" + COMMENT_ORDER)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(COMMENT_MAPPER)
                .list();
    }

    /**
     * Accounts in one status, newest first. {@code status} must be one of the service's fixed constants (it is
     * written into the SQL so the partial indexes apply). {@code prefix} is an already normalised, unescaped
     * username start, or null for no search.
     */
    List<StaffUserResponse> usersByStatus(String status, String prefix, Cursor after, int limit) {
        String sql = USER_COLUMNS + "status = '" + status + "'"
                + (prefix == null ? "" : USER_PREFIX)
                + (after == null ? "" : AFTER_PLAIN)
                + USER_ORDER;
        var spec = jdbc.sql(sql).param("limit", limit);
        if (prefix != null) {
            spec = spec.param("prefix", escapeLike(prefix) + "%");
        }
        if (after != null) {
            spec = spec.param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                    .param("afterId", after.id());
        }
        return spec.query(USER_MAPPER).list();
    }

    /** Makes {@code %}, {@code _} and the escape character itself literal, so search text cannot act as a pattern. */
    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
