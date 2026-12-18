package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.common.Paging;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffCommentPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffCommentResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffPostPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffPostResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffUserPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffUserResponse;
import io.github.stoicmonkie.campuswari.user.UsernamePolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * The read-only staff listings (Patch 14): hidden posts, hidden comments, accounts by status.
 *
 * <p>Like {@link ReportService}'s staff methods, these do <b>not</b> check the caller's role: they are called
 * only by {@code ModerationService}, which does ({@link StaffGuard}). They write nothing and are not audited
 * (the same staff can already read hidden content through the report queue).
 *
 * <p>Input is validated before any query: an unknown status, a bad cursor, a too-short search or a limit below
 * one is a 400, never a database error.
 */
@Service
@Transactional(readOnly = true)
public class StaffListingService {

    static final String HIDDEN = "HIDDEN";
    static final String SUSPENDED = "SUSPENDED";
    static final String ACTIVE = "ACTIVE";

    static final int SEARCH_MIN = 2;
    static final int SEARCH_MAX = 30;

    private final StaffListingRepository listings;

    public StaffListingService(StaffListingRepository listings) {
        this.listings = listings;
    }

    public StaffPostPageResponse hiddenPosts(String rawStatus, String rawCursor, Integer rawLimit) {
        status(rawStatus, HIDDEN, List.of(HIDDEN));
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        Slice<StaffPostResponse> slice = slice(listings.hiddenPosts(after, limit + 1), limit,
                p -> new Cursor(p.createdAt(), p.id()));
        return new StaffPostPageResponse(slice.items(), slice.next());
    }

    public StaffCommentPageResponse hiddenComments(String rawStatus, String rawCursor, Integer rawLimit) {
        status(rawStatus, HIDDEN, List.of(HIDDEN));
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        Slice<StaffCommentResponse> slice = slice(listings.hiddenComments(after, limit + 1), limit,
                c -> new Cursor(c.createdAt(), c.id()));
        return new StaffCommentPageResponse(slice.items(), slice.next());
    }

    public StaffUserPageResponse users(String rawStatus, String rawQuery, String rawCursor, Integer rawLimit) {
        String status = status(rawStatus, SUSPENDED, List.of(SUSPENDED, ACTIVE));
        String prefix = searchPrefix(rawQuery);
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        Slice<StaffUserResponse> slice = slice(listings.usersByStatus(status, prefix, after, limit + 1), limit,
                u -> new Cursor(u.createdAt(), u.id()));
        return new StaffUserPageResponse(slice.items(), slice.next());
    }

    // ---- helpers ----

    /**
     * Missing or blank means the default. Anything outside {@code allowed} is a 400. The returned value is always
     * one of the fixed constants, never the caller's text (it is also written into SQL, see the repository).
     */
    private static String status(String raw, String defaultStatus, List<String> allowed) {
        if (raw == null || raw.isBlank()) {
            return defaultStatus;
        }
        String status = raw.strip().toUpperCase(Locale.ROOT);
        for (String candidate : allowed) {
            if (candidate.equals(status)) {
                return candidate;
            }
        }
        throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "status must be " + String.join(" or ", allowed) + ".");
    }

    /** Null or blank means no search. Otherwise 2 to 30 characters after trimming, NFKC and lower-casing. */
    private static String searchPrefix(String raw) {
        String normalised = UsernamePolicy.normalise(raw);
        if (normalised.isEmpty()) {
            return null;
        }
        if (normalised.length() < SEARCH_MIN || normalised.length() > SEARCH_MAX) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "q must be " + SEARCH_MIN + " to " + SEARCH_MAX + " characters.");
        }
        return normalised;
    }

    private record Slice<T>(List<T> items, String next) {
    }

    /** The repository was asked for {@code limit + 1} rows: an extra one means there is another page. */
    private static <T> Slice<T> slice(List<T> rows, int limit, Function<T, Cursor> cursorOf) {
        boolean hasMore = rows.size() > limit;
        List<T> items = hasMore ? rows.subList(0, limit) : rows;
        String next = hasMore ? cursorOf.apply(items.get(items.size() - 1)).encode() : null;
        return new Slice<>(items, next);
    }
}
