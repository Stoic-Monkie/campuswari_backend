package io.github.stoicmonkie.campuswari.moderation;

/** Mirrors the {@code reports_reason_valid} CHECK constraint. */
public enum ReportReason {
    SPAM,
    HARASSMENT,
    HATE,
    NSFW,
    IMPERSONATION,
    OTHER
}
