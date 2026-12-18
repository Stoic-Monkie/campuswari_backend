package io.github.stoicmonkie.campuswari.config;

import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 401 and 403 responses produced inside the security filter chain, before any controller runs
 * (so {@code GlobalExceptionHandler} never sees them). Same JSON shape as the rest of the API.
 *
 * <p>The body is assembled from constants only: nothing from the request or from the exception is
 * ever written to the response.
 */
final class ProblemJsonSecurityHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

    private static final String UNAUTHENTICATED = "Authentication is required.";
    private static final String FORBIDDEN = "You do not have permission to do this.";

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException exception) throws IOException {
        // RFC 6750: tell clients a presented token was bad (expired, wrong signature, ...) so they
        // know to refresh it, without saying why.
        String challenge = exception instanceof InvalidBearerTokenException
                ? "Bearer error=\"invalid_token\""
                : "Bearer";
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        write(response, HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, UNAUTHENTICATED);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException {
        write(response, HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, FORBIDDEN);
    }

    private static void write(HttpServletResponse response, HttpStatus status, ErrorCode code, String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"type\":\"" + code.type()
                + "\",\"title\":\"" + code.title()
                + "\",\"status\":" + status.value()
                + ",\"detail\":\"" + detail
                + "\",\"code\":\"" + code.code() + "\"}");
    }
}
