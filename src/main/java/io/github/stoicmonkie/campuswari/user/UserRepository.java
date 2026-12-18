package io.github.stoicmonkie.campuswari.user;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * All SQL for the {@code users} table, written out in full.
 *
 * <p>Rules followed here:
 * <ul>
 *   <li>Every value goes in as a named parameter ({@code :name}), never concatenated into the SQL,
 *       so SQL injection is structurally impossible.</li>
 *   <li>Callers pass already-normalised values (lowercase email and username). The CHECK
 *       constraints in V1 are the safety net if one forgets.</li>
 *   <li>{@code INSERT} and {@code UPDATE} use {@code RETURNING}, so the caller gets the row exactly
 *       as the database stored it (defaults, triggers) in a single round trip.</li>
 * </ul>
 *
 * <p>Unique violations (email or username already taken) surface as Spring's
 * {@code DuplicateKeyException}; Patch 4 turns that into a safe response.
 */
@Repository
public class UserRepository {

    private static final String COLUMNS = """
            id, email, username, display_name, password_hash, bio, avatar_url, role, status,
            email_verified_at, failed_login_attempts, locked_until, last_login_at,
            password_changed_at, created_at, updated_at""";

    private static final RowMapper<User> MAPPER = UserRepository::map;

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<User> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE id = :id")
                .param("id", id)
                .query(MAPPER)
                .optional();
    }

    public Optional<User> findByUsername(String username) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE username = :username")
                .param("username", username)
                .query(MAPPER)
                .optional();
    }

    public Optional<User> findByEmail(String email) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE email = :email")
                .param("email", email)
                .query(MAPPER)
                .optional();
    }

    /** Creates a STUDENT / ACTIVE user with unverified email. Used by registration (Patch 4). */
    public User insert(String email, String username, String displayName, String passwordHash) {
        return jdbc.sql("""
                        INSERT INTO users (email, username, display_name, password_hash)
                        VALUES (:email, :username, :displayName, :passwordHash)
                        RETURNING\s""" + COLUMNS)
                .param("email", email)
                .param("username", username)
                .param("displayName", displayName)
                .param("passwordHash", passwordHash)
                .query(MAPPER)
                .single();
    }

    /**
     * Partial update of an ACTIVE user's profile.
     *
     * @param displayName new name, or {@code null} to leave it unchanged
     * @param setBio      whether to touch the bio at all
     * @param bio         new bio when {@code setBio} is true; {@code null} clears it
     * @param setAvatar   whether to touch the avatar at all
     * @param avatarUrl   new avatar URL when {@code setAvatar} is true
     * @return the updated row, or empty if the user does not exist or is not ACTIVE
     */
    public Optional<User> updateProfile(UUID id, String displayName, boolean setBio, String bio,
                                        boolean setAvatar, String avatarUrl) {
        // CAST(... AS text) tells PostgreSQL the type of a parameter that may be NULL;
        // without it, "COALESCE(?, col)" with a null can fail with "could not determine data type".
        return jdbc.sql("""
                        UPDATE users
                        SET display_name = COALESCE(CAST(:displayName AS text), display_name),
                            bio = CASE WHEN :setBio THEN CAST(:bio AS text) ELSE bio END,
                            avatar_url = CASE WHEN :setAvatar THEN CAST(:avatarUrl AS text) ELSE avatar_url END
                        WHERE id = :id AND status = 'ACTIVE'
                        RETURNING\s""" + COLUMNS)
                .param("id", id)
                .param("displayName", displayName)
                .param("setBio", setBio)
                .param("bio", bio)
                .param("setAvatar", setAvatar)
                .param("avatarUrl", avatarUrl)
                .query(MAPPER)
                .optional();
    }

    /**
     * Records one failed login in a single atomic statement, so parallel guesses cannot slip past
     * the counter. In PostgreSQL every expression on the right of SET sees the OLD row, which is
     * what makes the repeated CASE below correct.
     *
     * <p>Rules: if a previous lock has expired, this failure starts a fresh count at 1; otherwise the
     * count goes up by one. Reaching {@code maxAttempts} sets {@code locked_until}.
     *
     * @return the user as stored after the update, or empty if the id is unknown
     */
    public Optional<User> recordFailedLogin(UUID id, OffsetDateTime now, int maxAttempts, OffsetDateTime lockUntil) {
        return jdbc.sql("""
                        UPDATE users SET
                            failed_login_attempts = CASE
                                WHEN locked_until IS NOT NULL AND locked_until <= :now THEN 1
                                ELSE failed_login_attempts + 1 END,
                            locked_until = CASE
                                WHEN (CASE WHEN locked_until IS NOT NULL AND locked_until <= :now THEN 1
                                           ELSE failed_login_attempts + 1 END) >= :maxAttempts THEN :lockUntil
                                WHEN locked_until IS NOT NULL AND locked_until <= :now THEN NULL
                                ELSE locked_until END
                        WHERE id = :id
                        RETURNING\s""" + COLUMNS)
                .param("id", id)
                .param("now", now)
                .param("maxAttempts", maxAttempts)
                .param("lockUntil", lockUntil)
                .query(MAPPER)
                .optional();
    }

    /** Clears the failure counter and lock, and stamps the login time. */
    public void recordSuccessfulLogin(UUID id, OffsetDateTime now) {
        jdbc.sql("""
                        UPDATE users
                        SET failed_login_attempts = 0, locked_until = NULL, last_login_at = :now
                        WHERE id = :id""")
                .param("id", id)
                .param("now", now)
                .update();
    }


    /**
     * Replaces the details of an account whose email was never verified. "The latest registration
     * wins": whoever has not proven they own the address cannot hold it against someone who is
     * registering again (typically the real owner, after missing the first email).
     * Does nothing if the account has meanwhile been verified.
     */
    public Optional<User> refreshPendingRegistration(UUID id, String username, String displayName, String passwordHash) {
        return jdbc.sql("""
                        UPDATE users
                        SET username = :username, display_name = :displayName, password_hash = :passwordHash,
                            password_changed_at = now(), failed_login_attempts = 0, locked_until = NULL
                        WHERE id = :id AND email_verified_at IS NULL AND status = 'ACTIVE'
                        RETURNING\s""" + COLUMNS)
                .param("id", id)
                .param("username", username)
                .param("displayName", displayName)
                .param("passwordHash", passwordHash)
                .query(MAPPER)
                .optional();
    }

    /**
     * Sets a new password and ends everything tied to the old one: the change time voids older
     * access tokens, and failed-login state is cleared. Also stamps the email as verified, because
     * a successful reset proves the owner reads that mailbox.
     */
    public void updatePassword(UUID id, String passwordHash, OffsetDateTime now) {
        jdbc.sql("""
                        UPDATE users
                        SET password_hash = :hash, password_changed_at = :now,
                            failed_login_attempts = 0, locked_until = NULL,
                            email_verified_at = COALESCE(email_verified_at, :now)
                        WHERE id = :id AND status = 'ACTIVE'""")
                .param("id", id)
                .param("hash", passwordHash)
                .param("now", now)
                .update();
    }

    /** Stamps the email as verified (first time only). */
    public void markEmailVerified(UUID id, OffsetDateTime now) {
        jdbc.sql("UPDATE users SET email_verified_at = COALESCE(email_verified_at, :now) WHERE id = :id AND status = 'ACTIVE'")
                .param("id", id)
                .param("now", now)
                .update();
    }

    /** The two facts an access token must still agree with on every request. */
    public record AuthState(UserStatus status, Instant passwordChangedAt) {
    }

    public Optional<AuthState> findAuthState(UUID id) {
        return jdbc.sql("SELECT status, password_changed_at FROM users WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new AuthState(
                        UserStatus.valueOf(rs.getString("status")),
                        instant(rs, "password_changed_at")))
                .optional();
    }

    /**
     * Marks "every access token issued before now is void". Used by logout-all (and, in Patch 5,
     * by password change and reset). Access tokens are stateless, so this timestamp is the only
     * way to cut them off before they expire.
     */
    public void markSessionsInvalidated(UUID id, OffsetDateTime now) {
        jdbc.sql("UPDATE users SET password_changed_at = :now WHERE id = :id")
                .param("id", id)
                .param("now", now)
                .update();
    }

    /**
     * ACTIVE to SUSPENDED, and every access token issued before this moment becomes void (so a later
     * reinstatement does not revive them). Never touches an ADMIN row. {@code clock_timestamp()} is the
     * real time, not the transaction's start.
     *
     * @return true if this call suspended the account
     */
    public boolean suspend(UUID id) {
        return jdbc.sql("""
                        UPDATE users SET status = 'SUSPENDED', password_changed_at = clock_timestamp()
                        WHERE id = :id AND status = 'ACTIVE' AND role <> 'ADMIN'""")
                .param("id", id)
                .update() == 1;
    }

    /** SUSPENDED to ACTIVE. @return true if this call reinstated the account */
    public boolean reinstate(UUID id) {
        return jdbc.sql("UPDATE users SET status = 'ACTIVE' WHERE id = :id AND status = 'SUSPENDED'")
                .param("id", id)
                .update() == 1;
    }

    // ---- mapping ----

    private static User map(ResultSet rs, int rowNum) throws SQLException {
        return new User(
                rs.getObject("id", UUID.class),
                rs.getString("email"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("password_hash"),
                rs.getString("bio"),
                rs.getString("avatar_url"),
                Role.valueOf(rs.getString("role")),
                UserStatus.valueOf(rs.getString("status")),
                instant(rs, "email_verified_at"),
                rs.getInt("failed_login_attempts"),
                instant(rs, "locked_until"),
                instant(rs, "last_login_at"),
                instant(rs, "password_changed_at"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
