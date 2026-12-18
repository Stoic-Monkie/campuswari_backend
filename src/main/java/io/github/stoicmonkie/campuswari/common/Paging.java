package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;

/** The page-size rules shared by every paged endpoint (feed, a user's posts, comments). */
public final class Paging {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 50;

    private Paging() {
    }

    /** Missing means the default; too small is a client bug (400); too big is quietly capped. */
    public static int clampLimit(Integer requested) {
        if (requested == null) {
            return DEFAULT_LIMIT;
        }
        if (requested < 1) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "limit must be at least 1.");
        }
        return Math.min(requested, MAX_LIMIT);
    }
}
