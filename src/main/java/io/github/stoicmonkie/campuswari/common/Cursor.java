package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Keyset-pagination position: the {@code (created_at, id)} of the last row the client saw.
 *
 * <p>Wire format: Base64URL of {@code "<epochMicros>:<uuid>"}. It is opaque to clients (they must
 * not build or parse it) but it is <b>not signed</b>. That is fine: a forged cursor only moves the
 * caller's own window over data they may already read. What matters is that decoding is strict, so
 * garbage becomes a 400 and never a 500 or a database error.
 */
public record Cursor(Instant createdAt, UUID id) {

    private static final int MAX_ENCODED_LENGTH = 100;
    private static final Pattern UUID_FORMAT =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    // PostgreSQL timestamptz supports roughly 4713 BC to 294276 AD; stay well inside it.
    private static final Instant MIN_TIME = Instant.parse("2000-01-01T00:00:00Z");
    private static final Instant MAX_TIME = Instant.parse("9999-12-31T23:59:59Z");

    public Cursor {
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(id, "id");
        // PostgreSQL stores microseconds; truncating keeps the cursor and the DB value identical.
        createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
    }

    public String encode() {
        long micros = Math.addExact(Math.multiplyExact(createdAt.getEpochSecond(), 1_000_000L),
                createdAt.getNano() / 1_000L);
        String raw = micros + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Null or blank means "first page". */
    public static Cursor decodeNullable(String encoded) {
        return (encoded == null || encoded.isBlank()) ? null : decode(encoded);
    }

    public static Cursor decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
            throw invalid();
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            int colon = raw.indexOf(':');
            if (colon <= 0 || colon == raw.length() - 1) {
                throw invalid();
            }
            String idPart = raw.substring(colon + 1);
            if (!UUID_FORMAT.matcher(idPart).matches()) {
                throw invalid();
            }
            long micros = Long.parseLong(raw.substring(0, colon));
            Cursor cursor = new Cursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), UUID.fromString(idPart));

            if (cursor.createdAt().isBefore(MIN_TIME) || cursor.createdAt().isAfter(MAX_TIME)) {
                throw invalid();
            }
            // Reject non-canonical spellings ("+123", leading zeros, padding variants).
            if (!cursor.encode().equals(encoded)) {
                throw invalid();
            }
            return cursor;
        } catch (BadRequestException e) {
            throw e;
        } catch (RuntimeException e) { // IllegalArgument, NumberFormat, DateTime, Arithmetic
            throw invalid();
        }
    }

    private static BadRequestException invalid() {
        return new BadRequestException(ErrorCode.INVALID_CURSOR, "Invalid pagination cursor.");
    }
}
