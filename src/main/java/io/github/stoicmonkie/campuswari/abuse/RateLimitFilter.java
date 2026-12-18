package io.github.stoicmonkie.campuswari.abuse;

import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Per-address rate limiting for the auth endpoints, and the single place the client address is
 * resolved for the whole request.
 *
 * <p><b>Where it runs:</b> inside the security filter chain, right after the CORS filter. After CORS,
 * so a browser can read the 429 and its {@code Retry-After} (a response without CORS headers is
 * invisible to the calling script). Before authentication, so a flood is refused before any token
 * parsing, database lookup or password hashing happens.
 *
 * <p><b>Not a bean on purpose.</b> {@code SecurityConfig} builds it and adds it to the chain. A
 * servlet {@code Filter} bean would also be registered by Spring Boot in the servlet container,
 * running a second time and <i>before</i> CORS.
 *
 * <p>Only {@code POST /api/auth/**} is limited here. Per-account limits live in the controller,
 * because the account is only known once the body is parsed.
 */
public final class RateLimitFilter extends OncePerRequestFilter {

    private static final String AUTH_PREFIX = "/api/auth/";

    private static final Map<String, RateRule> RULES = Map.of(
            "/api/auth/login", RateRule.LOGIN_IP,
            "/api/auth/register", RateRule.REGISTER_IP,
            "/api/auth/resend-verification", RateRule.EMAIL_IP,
            "/api/auth/forgot-password", RateRule.EMAIL_IP,
            "/api/auth/verify-email", RateRule.TOKEN_IP,
            "/api/auth/reset-password", RateRule.TOKEN_IP,
            "/api/auth/refresh", RateRule.REFRESH_IP);

    private final ClientIpResolver resolver;
    private final RateLimits limits;

    public RateLimitFilter(ClientIpResolver resolver, RateLimits limits) {
        this.resolver = resolver;
        this.limits = limits;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Resolve once; ClientInfo (stored with tokens and written to the audit log) reads this.
        request.setAttribute(ClientInfo.RESOLVED_IP_ATTRIBUTE, resolver.resolve(request));

        RateRule rule = ruleFor(request);
        if (rule != null) {
            TokenBucketLimiter.Decision decision = limits.check(
                    rule, RateLimits.ipKey((String) request.getAttribute(ClientInfo.RESOLVED_IP_ATTRIBUTE)),
                    ClientInfo.from(request));
            if (!decision.allowed()) {
                tooManyRequests(response, Math.max(1, decision.retryAfter().toSeconds()));
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** Which limit applies to this request, or null if it is not rate-limited here. */
    static RateRule ruleFor(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return null;
        }
        String path = request.getRequestURI();
        if (path == null || !path.startsWith(AUTH_PREFIX)) {
            return null;
        }
        return RULES.getOrDefault(path, RateRule.AUTH_OTHER_IP);
    }

    /** Same JSON shape as every other error; built from constants only. */
    private static void tooManyRequests(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        ErrorCode code = ErrorCode.RATE_LIMITED;
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"type\":\"" + code.type()
                + "\",\"title\":\"" + code.title()
                + "\",\"status\":429"
                + ",\"detail\":\"Too many requests. Please try again later."
                + "\",\"code\":\"" + code.code() + "\"}");
    }
}
