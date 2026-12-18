package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.mail.MailService;
import io.github.stoicmonkie.campuswari.mail.MailTemplates;
import io.github.stoicmonkie.campuswari.user.EmailAddresses;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Forgot and reset password.
 *
 * <ul>
 *   <li><b>Asking is anonymous and silent.</b> {@link #request} gives the caller no sign of whether the
 *       address has an account; mail is sent on a background thread; a per-account cooldown stops it
 *       being used to flood an inbox.</li>
 *   <li><b>A reset proves mailbox ownership</b>, so it also verifies the email. That makes it a second
 *       way out of the "never verified" limbo: an unverified owner can simply reset.</li>
 *   <li><b>Resetting ends everything tied to the old password:</b> all refresh tokens are revoked, access
 *       tokens issued before now stop working, and lockout is cleared. The owner is emailed.</li>
 *   <li><b>Slow work happens outside the transaction.</b> The token is looked at first without a lock,
 *       the password is checked and hashed, and only then does a short transaction re-check the token
 *       under a row lock and apply everything at once. A weak password therefore does not burn the
 *       token: the user can try again with the same link.</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    static final long RESEND_COOLDOWN_SECONDS = EmailVerificationService.RESEND_COOLDOWN_SECONDS;
    static final String INVALID_LINK = "This link is invalid or has expired. You can request a new one.";

    private final OneTimeTokenRepository tokens;
    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final MailService mail;
    private final MailTemplates templates;
    private final AppProperties props;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AuditService audit;

    public PasswordResetService(OneTimeTokenRepository tokens, UserRepository users, RefreshTokenRepository refreshTokens,
                                PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy, MailService mail,
                                MailTemplates templates, AppProperties props, Clock clock, TransactionTemplate tx,
                                AuditService audit) {
        this.tokens = tokens;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.mail = mail;
        this.templates = templates;
        this.props = props;
        this.clock = clock;
        this.tx = tx;
        this.audit = audit;
    }

    /** Emails a reset link if the address belongs to an active account. Says nothing either way. */
    public void request(String rawEmail, ClientInfo client) {
        String email = EmailAddresses.normalise(rawEmail);
        if (!EmailAddresses.isPlausible(email)) {
            return;
        }
        users.findByEmail(email).filter(User::isActive).ifPresent(user -> issueLink(user, client));
    }

    private void issueLink(User user, ClientInfo client) {
        Instant now = clock.instant();
        var last = tokens.latestUnconsumedCreatedAt(user.id(), OneTimePurpose.PASSWORD_RESET);
        if (last.isPresent() && last.get().isAfter(now.minus(Duration.ofSeconds(RESEND_COOLDOWN_SECONDS)))) {
            log.info("reset_skipped reason=cooldown userId={}", user.id());
            return;
        }
        String raw = SecureTokens.generate();
        OffsetDateTime expires = OffsetDateTime.ofInstant(now.plus(props.auth().passwordResetTtl()), ZoneOffset.UTC);
        tx.executeWithoutResult(status -> {
            tokens.deleteUnconsumed(user.id(), OneTimePurpose.PASSWORD_RESET);   // only the newest link works
            tokens.insert(user.id(), OneTimePurpose.PASSWORD_RESET, SecureTokens.hash(raw), expires);
        });
        mail.send(templates.passwordReset(user.email(), user.displayName(), raw));
        log.info("reset_issued userId={}", user.id());
        audit.record(AuditEvent.PASSWORD_RESET_REQUESTED, user.id(), client, Map.of());
    }

    /** Spends a reset link and sets the new password. Every bad-link case gives the same error. */
    public void reset(String rawToken, String newPassword, ClientInfo client) {
        if (!SecureTokens.looksLikeToken(rawToken)) {
            throw invalidLink();
        }
        byte[] tokenHash = SecureTokens.hash(rawToken);
        Instant now = clock.instant();

        // 1. First look, no lock: is this link usable, and whose is it?
        var first = tokens.find(tokenHash, OneTimePurpose.PASSWORD_RESET);
        if (first.isEmpty() || !usable(first.get(), now)) {
            throw invalidLink();
        }
        User user = users.findById(first.get().userId()).filter(User::isActive).orElseThrow(PasswordResetService::invalidLink);

        // 2. Slow work, outside any transaction. A weak password throws here and the link survives.
        List<String> personal = new ArrayList<>(List.of(user.username(), EmailAddresses.localPart(user.email())));
        personal.addAll(List.of(user.displayName().split(" ")));
        passwordPolicy.check(newPassword, personal.toArray(String[]::new));
        String newHash = passwordEncoder.encode(newPassword);

        // 3. Short transaction: re-check under a row lock, then apply everything together.
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        Boolean done = tx.execute(status -> {
            var locked = tokens.findForUpdate(tokenHash, OneTimePurpose.PASSWORD_RESET);
            if (locked.isEmpty() || !usable(locked.get(), now) || !tokens.markConsumed(locked.get().id(), nowUtc)) {
                return false;
            }
            users.updatePassword(user.id(), newHash, nowUtc);
            tokens.deleteUnconsumed(user.id(), OneTimePurpose.PASSWORD_RESET);
            refreshTokens.revokeAllForUser(user.id(), nowUtc);
            return true;
        });
        if (!Boolean.TRUE.equals(done)) {
            throw invalidLink();
        }

        log.info("password_reset userId={}", user.id());
        audit.record(AuditEvent.PASSWORD_RESET, user.id(), client, Map.of());
        mail.send(templates.passwordChanged(user.email(), user.displayName()));
    }

    private static boolean usable(OneTimeTokenRepository.Stored token, Instant now) {
        return token.consumedAt() == null && token.expiresAt().isAfter(now);
    }

    private static BadRequestException invalidLink() {
        return new BadRequestException(ErrorCode.INVALID_TOKEN, INVALID_LINK);
    }
}
