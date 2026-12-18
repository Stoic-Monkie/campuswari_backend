package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CursorTest {

    private static final UUID ID = UUID.fromString("123e4567-e89b-42d3-a456-426614174000");

    @Test
    void roundTripPreservesMicrosecondPrecision() {
        Cursor original = new Cursor(Instant.parse("2026-11-03T10:15:30.123456Z"), ID);

        Cursor decoded = Cursor.decode(original.encode());

        assertThat(decoded).isEqualTo(original);
        assertThat(decoded.createdAt().getNano()).isEqualTo(123_456_000);
    }

    @Test
    void nanosecondsAreTruncatedToWhatPostgresStores() {
        Cursor cursor = new Cursor(Instant.parse("2026-11-03T10:15:30.123456789Z"), ID);

        assertThat(cursor.createdAt().getNano()).isEqualTo(123_456_000);
    }

    @Test
    void encodedFormIsUrlSafe() {
        String encoded = new Cursor(Instant.parse("2026-11-03T10:15:30Z"), ID).encode();

        assertThat(encoded).matches("^[A-Za-z0-9_-]+$");
    }

    @Test
    void nullOrBlankMeansFirstPage() {
        assertThat(Cursor.decodeNullable(null)).isNull();
        assertThat(Cursor.decodeNullable("")).isNull();
        assertThat(Cursor.decodeNullable("   ")).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "not-base64!!",
            "abc",
    })
    void rejectsMalformedInput(String bad) {
        assertInvalid(bad);
    }
    @Test
    void rejectsOverlongInput() {
        assertInvalid("x".repeat(500));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "no-colon-at-all",
            ":123e4567-e89b-42d3-a456-426614174000",           // missing time
            "1762164930123456:",                                // missing id
            "1762164930123456:not-a-uuid",
            "1762164930123456:1-1-1-1-1",                       // lenient UUID.fromString would accept this
            "1762164930123456:123E4567-E89B-42D3-A456-426614174000", // upper case is non-canonical
            "+1762164930123456:123e4567-e89b-42d3-a456-426614174000", // non-canonical number
            "01762164930123456:123e4567-e89b-42d3-a456-426614174000", // leading zero
            "abc:123e4567-e89b-42d3-a456-426614174000",
            "9223372036854775807:123e4567-e89b-42d3-a456-426614174000", // far outside DB range
            "-9223372036854775808:123e4567-e89b-42d3-a456-426614174000",
            "0:123e4567-e89b-42d3-a456-426614174000",           // before 2000: outside accepted window
    })
    void rejectsWellEncodedButInvalidPayloads(String payload) {
        assertInvalid(b64(payload));
    }

    @Test
    void rejectsPaddedBase64() {
        String valid = new Cursor(Instant.parse("2026-11-03T10:15:30Z"), ID).encode();

        assertInvalid(valid + "=");
    }

    private static void assertInvalid(String encoded) {
        assertThatThrownBy(() -> Cursor.decode(encoded))
                .isInstanceOf(BadRequestException.class)
                .satisfies(e -> assertThat(((BadRequestException) e).getCode()).isEqualTo(ErrorCode.INVALID_CURSOR));
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
