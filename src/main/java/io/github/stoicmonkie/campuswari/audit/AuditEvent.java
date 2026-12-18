package io.github.stoicmonkie.campuswari.audit;

/**
 * Security-relevant events written to {@code audit_log}. The column is plain text, so adding an event
 * needs no migration, but every name here is a promise to whoever reads the log later: do not rename.
 */
public enum AuditEvent {
    LOGIN_SUCCESS,
    /** Wrong password, unknown account, locked or inactive account. The reason is in the metadata. */
    LOGIN_FAILURE,
    /** Correct password, but the email address was never verified. */
    LOGIN_BLOCKED,
    ACCOUNT_LOCKED,
    /** A spent refresh token was presented again: the whole token family was revoked. */
    REFRESH_TOKEN_REUSE,
    LOGOUT_ALL,
    EMAIL_VERIFIED,
    PASSWORD_RESET_REQUESTED,
    PASSWORD_RESET,
    /** Someone registered with the address of a verified account; also the daily cap for the owner notice. */
    REGISTRATION_ON_EXISTING_ACCOUNT,
    /** A moderator or admin deleted someone else's post. */
    POST_DELETED_BY_MODERATOR,
    /** A moderator or admin deleted someone else's comment. */
    COMMENT_DELETED_BY_MODERATOR,
    /** A moderator or admin resolved a report (actioned or dismissed). */
    REPORT_RESOLVED,
    /** A moderator or admin hid a post (it stays in the database, invisible to readers). */
    POST_HIDDEN,
    POST_UNHIDDEN,
    COMMENT_HIDDEN,
    COMMENT_UNHIDDEN,
    /** An admin suspended an account: the user is locked out at once and their content disappears. */
    USER_SUSPENDED,
    USER_REINSTATED,
    /** First refusal of a rate-limit episode (not every refused request). */
    RATE_LIMITED
}
