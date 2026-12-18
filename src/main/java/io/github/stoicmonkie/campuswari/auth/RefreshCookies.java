package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.exception.ForbiddenException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * The web client's refresh-token cookie, and the CSRF defence that goes with it.
 *
 * <p>A cookie is attached by the browser automatically, which is exactly what makes cross-site
 * request forgery possible, so the cookie is locked down in layers:
 * <ol>
 *   <li>{@code HttpOnly}: scripts cannot read it (the point of using a cookie at all).</li>
 *   <li>{@code Secure}: HTTPS only. (Browsers treat {@code localhost} as secure, so development works.)</li>
 *   <li>{@code SameSite=Strict}: the browser does not send it on any cross-site request.</li>
 *   <li>{@code Path=/api/auth}: it is sent only to the auth endpoints, never to the rest of the API.</li>
 *   <li><b>Origin check</b> ({@link #requireTrustedOrigin}): any request that relies on the cookie must
 *       carry an {@code Origin} header from the configured allow-list. Browsers add this header to
 *       every cross-origin and every POST request and scripts cannot forge it, so it still protects a
 *       browser that does not enforce SameSite.</li>
 * </ol>
 * The cookie is useless without those layers; the access token (not a cookie) is what authorises
 * normal API calls, so CSRF protection elsewhere stays off.
 */
@Component
public class RefreshCookies {

    static final String NAME = "cw_refresh";
    static final String PATH = "/api/auth";

    private final AppProperties props;

    public RefreshCookies(AppProperties props) {
        this.props = props;
    }

    /** The cookie's value if the browser sent one. */
    public Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie cookie : cookies) {
            if (NAME.equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                return Optional.of(cookie.getValue());
            }
        }
        return Optional.empty();
    }

    public void write(HttpServletResponse response, String refreshToken) {
        response.addHeader(HttpHeaders.SET_COOKIE, build(refreshToken, props.security().jwt().refreshTokenTtl()).toString());
    }

    public void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, build("", Duration.ZERO).toString());
    }

    /**
     * Rejects a cookie-based request whose {@code Origin} is missing or not on the allow-list.
     * Missing counts as untrusted: a real browser always sends it on a POST.
     */
    public void requireTrustedOrigin(HttpServletRequest request) {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || !props.security().cors().allowedOrigins().contains(origin)) {
            throw new ForbiddenException("Request origin is not allowed.");
        }
    }

    private static ResponseCookie build(String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path(PATH)
                .maxAge(maxAge)
                .build();
    }
}
