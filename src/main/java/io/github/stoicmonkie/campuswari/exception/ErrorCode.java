package io.github.stoicmonkie.campuswari.exception;

import java.net.URI;
import java.util.Locale;

/**
 * Stable, machine-readable error identifiers. Clients switch on {@code code}, never on message text,
 * so messages can change without breaking anyone.
 */
public enum ErrorCode {
    BAD_REQUEST("Bad request"),
    VALIDATION_FAILED("Validation failed"),
    INVALID_CURSOR("Invalid pagination cursor"),
    UNAUTHORIZED("Authentication required"),
    FORBIDDEN("Access denied"),
    EMAIL_NOT_VERIFIED("Email address not verified"),
    INVALID_TOKEN("Invalid or expired token"),
    NOT_FOUND("Resource not found"),
    CONFLICT("Conflict"),
    RATE_LIMITED("Too many requests"),
    INTERNAL_ERROR("Internal server error");

    private final String title;

    ErrorCode(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }

    /** RFC 9457 {@code type}: a URN, so there is no fake URL to maintain. */
    public URI type() {
        return URI.create("urn:campuswari:problem:" + name().toLowerCase(Locale.ROOT).replace('_', '-'));
    }

    /** The value sent to clients in the {@code code} property. */
    public String code() {
        return name();
    }
}
