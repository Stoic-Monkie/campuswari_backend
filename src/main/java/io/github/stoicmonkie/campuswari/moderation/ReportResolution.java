package io.github.stoicmonkie.campuswari.moderation;

/** How a moderator closed a report. Mirrors the non-OPEN values of {@code reports_status_valid}. */
public enum ReportResolution {
    /** Action was taken (content hidden, user suspended, ...). */
    ACTIONED,
    /** Looked at, nothing to do. */
    DISMISSED
}
