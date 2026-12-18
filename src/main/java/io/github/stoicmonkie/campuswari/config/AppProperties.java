package io.github.stoicmonkie.campuswari.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * Typed, validated view of every {@code app.*} setting.
 *
 * <p>If any value is missing or invalid, the application refuses to start. That is deliberate:
 * a security-relevant setting must never silently fall back to a weak default.
 */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @Valid @NotNull Security security,
        @Valid @NotNull Auth auth) {

    public record Security(
            @Valid @NotNull Jwt jwt,
            @Valid @NotNull Login login,
            @Valid @NotNull Password password,
            @Valid @NotNull Cors cors) {
    }

    public record Jwt(
            @NotBlank String issuer,
            @NotBlank @Pattern(regexp = "ES256", message = "only ES256 is supported") String algorithm,
            @NotNull Duration accessTokenTtl,
            @NotNull Duration refreshTokenTtl,
            @NotNull Resource privateKey,
            @NotNull Resource publicKey) {

        public Jwt {
            accessTokenTtl = positive(accessTokenTtl, "access-token-ttl");
            refreshTokenTtl = positive(refreshTokenTtl, "refresh-token-ttl");
            if (accessTokenTtl != null && refreshTokenTtl != null
                    && refreshTokenTtl.compareTo(accessTokenTtl) <= 0) {
                throw new IllegalArgumentException("refresh-token-ttl must be longer than access-token-ttl");
            }
        }
    }

    public record Login(
            @Min(1) @Max(20) int maxFailedAttempts,
            @NotNull Duration lockoutDuration) {

        public Login {
            lockoutDuration = positive(lockoutDuration, "lockout-duration");
        }
    }

    public record Password(
            @Min(8) int minLength,
            @Max(256) int maxLength) {

        public Password {
            if (minLength > maxLength) {
                throw new IllegalArgumentException("password min-length must not exceed max-length");
            }
        }
    }

    /** Exact origins only: scheme://host[:port], no path, no trailing slash, no wildcard. */
    public record Cors(
            @NotEmpty List<@Pattern(regexp = "^https?://[^/*\\s]+$",
                    message = "must be an exact origin like https://app.example.edu") String> allowedOrigins) {

        public Cors {
            allowedOrigins = normalise(allowedOrigins);
        }
    }

    public record Auth(
            @NotEmpty List<@Pattern(regexp = "^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$",
                    message = "must be a bare domain like college.edu") String> allowedEmailDomains,
            @NotNull Duration emailVerificationTtl,
            @NotNull Duration passwordResetTtl) {

        public Auth {
            allowedEmailDomains = normalise(allowedEmailDomains);
            emailVerificationTtl = positive(emailVerificationTtl, "email-verification-ttl");
            passwordResetTtl = positive(passwordResetTtl, "password-reset-ttl");
        }
    }

    // ---- helpers (null-safe: missing values are reported by the @NotNull/@NotEmpty constraints) ----

    private static Duration positive(Duration value, String name) {
        if (value != null && (value.isZero() || value.isNegative())) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static List<String> normalise(List<String> values) {
        return values == null ? null : values.stream().map(v -> v == null ? null : v.trim().toLowerCase()).toList();
    }
}
