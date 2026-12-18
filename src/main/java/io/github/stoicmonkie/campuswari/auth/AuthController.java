package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.auth.dto.AuthResponse;
import io.github.stoicmonkie.campuswari.auth.dto.EmailRequest;
import io.github.stoicmonkie.campuswari.auth.dto.LoginRequest;
import io.github.stoicmonkie.campuswari.auth.dto.MessageResponse;
import io.github.stoicmonkie.campuswari.auth.dto.RefreshRequest;
import io.github.stoicmonkie.campuswari.auth.dto.RegisterRequest;
import io.github.stoicmonkie.campuswari.auth.dto.ResetPasswordRequest;
import io.github.stoicmonkie.campuswari.auth.dto.TokenRequest;
import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import io.github.stoicmonkie.campuswari.user.EmailAddresses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Auth endpoints. All but {@code logout-all} are public (see {@code SecurityConfig.PUBLIC_POST_ENDPOINTS}).
 *
 * <p>Refresh-token transport: a request that carries the {@code cw_refresh} cookie is a web request
 * (and must pass the Origin check); otherwise the token is read from the JSON body (mobile). The
 * cookie wins if both are present, so a stray body cannot downgrade a web client.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String REGISTERED = "Registration received. Check your email for a link to verify your address, then sign in.";
    static final String RESENT = "If that address has an unverified account, a new verification link is on its way.";
    static final String RESET_REQUESTED = "If that address has an account, a password reset link is on its way.";
    static final String PASSWORD_CHANGED = "Password updated. Sign in with your new password.";
    static final String VERIFIED = "Email verified. You can now sign in.";
    static final String INVALID_REFRESH = "Invalid or expired refresh token.";

    private final AuthService auth;
    private final TokenService tokens;
    private final RefreshCookies cookies;
    private final EmailVerificationService verification;
    private final PasswordResetService passwordReset;
    private final RateLimits limits;
    private final AuditService audit;

    public AuthController(AuthService auth, TokenService tokens, RefreshCookies cookies,
                          EmailVerificationService verification, PasswordResetService passwordReset,
                          RateLimits limits, AuditService audit) {
        this.limits = limits;
        this.audit = audit;
        this.passwordReset = passwordReset;
        this.verification = verification;
        this.auth = auth;
        this.tokens = tokens;
        this.cookies = cookies;
    }

    @PostMapping("/register")
    public ResponseEntity<MessageResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        ClientInfo client = ClientInfo.from(http);
        limitByAccount(RateRule.REGISTER_ACCOUNT, "register", request.email(), client);
        auth.register(request, client);
        return ResponseEntity.accepted().body(new MessageResponse(REGISTERED));
    }

    /** Consumes the token from the emailed link. The web app's verify page calls this with a POST. */
    @PostMapping("/verify-email")
    public MessageResponse verifyEmail(@Valid @RequestBody TokenRequest request, HttpServletRequest http) {
        verification.verify(request.token(), ClientInfo.from(http));
        return new MessageResponse(VERIFIED);
    }

    /** Always 202 with the same message, whether or not the address has an unverified account. */
    @PostMapping("/resend-verification")
    public ResponseEntity<MessageResponse> resendVerification(@Valid @RequestBody EmailRequest request,
                                                              HttpServletRequest http) {
        limitByAccount(RateRule.EMAIL_ACCOUNT, "resend-verification", request.email(), ClientInfo.from(http));
        verification.resend(request.email());
        return ResponseEntity.accepted().body(new MessageResponse(RESENT));
    }

    /** Always 202 with the same message, whether or not the address has an account. */
    @PostMapping("/forgot-password")
    public ResponseEntity<MessageResponse> forgotPassword(@Valid @RequestBody EmailRequest request,
                                                          HttpServletRequest http) {
        ClientInfo client = ClientInfo.from(http);
        limitByAccount(RateRule.EMAIL_ACCOUNT, "forgot-password", request.email(), client);
        passwordReset.request(request.email(), client);
        return ResponseEntity.accepted().body(new MessageResponse(RESET_REQUESTED));
    }

    /** Spends the emailed token and sets a new password; ends all of the user's sessions. */
    @PostMapping("/reset-password")
    public MessageResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request, HttpServletRequest http) {
        passwordReset.reset(request.token(), request.password(), ClientInfo.from(http));
        return new MessageResponse(PASSWORD_CHANGED);
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http,
                              HttpServletResponse response) {
        TokenDelivery delivery = request.deliveryOrDefault();
        if (delivery == TokenDelivery.COOKIE) {
            cookies.requireTrustedOrigin(http);   // before any password check or side effect
        }
        ClientInfo client = ClientInfo.from(http);
        limitByAccount(RateRule.LOGIN_ACCOUNT, "login", request.email(), client);
        IssuedTokens issued = auth.login(request.email(), request.password(), client);
        if (delivery == TokenDelivery.COOKIE) {
            cookies.write(response, issued.refreshToken());
        }
        return AuthResponse.bearer(issued, delivery);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@RequestBody(required = false) RefreshRequest body, HttpServletRequest http,
                                HttpServletResponse response) {
        Optional<String> cookie = cookies.read(http);
        TokenDelivery delivery = cookie.isPresent() ? TokenDelivery.COOKIE : TokenDelivery.BODY;
        if (delivery == TokenDelivery.COOKIE) {
            cookies.requireTrustedOrigin(http);
        }
        String presented = cookie.orElseGet(() -> body == null ? null : body.refreshToken());

        TokenService.RefreshOutcome outcome = tokens.refresh(presented, ClientInfo.from(http));
        if (outcome instanceof TokenService.RefreshOutcome.Rotated rotated) {
            if (delivery == TokenDelivery.COOKIE) {
                cookies.write(response, rotated.tokens().refreshToken());
            }
            return AuthResponse.bearer(rotated.tokens(), delivery);
        }
        // Every rejection looks the same to the client; the reason is only in the server log.
        if (delivery == TokenDelivery.COOKIE) {
            cookies.clear(response);
        }
        throw new UnauthorizedException(INVALID_REFRESH);
    }

    /** Ends this login chain. Always 204, so it cannot be used to test whether a token exists. */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@RequestBody(required = false) RefreshRequest body, HttpServletRequest http,
                                       HttpServletResponse response) {
        Optional<String> cookie = cookies.read(http);
        if (cookie.isPresent()) {
            cookies.requireTrustedOrigin(http);
            tokens.logout(cookie.get());
            cookies.clear(response);
        } else if (body != null) {
            tokens.logout(body.refreshToken());
        }
        return ResponseEntity.noContent().build();
    }

    /** Ends every session of the caller: all refresh tokens revoked, all older access tokens voided. */
    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(@AuthenticationPrincipal Jwt jwt, HttpServletRequest http,
                                          HttpServletResponse response) {
        UUID userId;
        try {
            userId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException("Not authenticated.");
        }
        tokens.logoutEverywhere(userId);
        audit.record(AuditEvent.LOGOUT_ALL, userId, ClientInfo.from(http), Map.of());
        if (cookies.read(http).isPresent()) {
            cookies.clear(response);
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * Per-account limit, keyed by the email the request names (real or not), so the answer is the
     * same for every address. The per-address limit has already run in the filter.
     */
    private void limitByAccount(RateRule rule, String scope, String rawEmail, ClientInfo client) {
        limits.enforce(rule, RateLimits.accountKey(scope, EmailAddresses.normalise(rawEmail)), client);
    }
}
