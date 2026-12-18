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
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/**
 * Email ownership: sending the link, resending it, and consuming it.
 *
 * <ul>
 *   <li><b>One live link.</b> Issuing a new link voids earlier ones, so a leaked old email is useless
 *       once a new one was requested.</li>
 *   <li><b>Single use, and POST only.</b> The link opens a page in the web app, which POSTs the token
 *       here. A plain GET link would be consumed by mail scanners that pre-fetch URLs.</li>
 *   <li><b>Resend cooldown</b> ({@value #RESEND_COOLDOWN_SECONDS} s per account), so the endpoint cannot be used to
 *       flood someone's inbox. Skipping a resend is silent, like every other outcome.</li>
 *   <li>Callers learn nothing about whether an account exists: {@link #resend} never says.</li>
 * </ul>
 */
@Service
public class EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);

    static final long RESEND_COOLDOWN_SECONDS = 60;
    static final String INVALID_LINK = "This link is invalid or has expired. If you already verified your email, sign in.";

    private final OneTimeTokenRepository tokens;
    private final UserRepository users;
    private final MailService mail;
    private final MailTemplates templates;
    private final AppProperties props;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AuditService audit;

    public EmailVerificationService(OneTimeTokenRepository tokens, UserRepository users, MailService mail,
                                    MailTemplates templates, AppProperties props, Clock clock, TransactionTemplate tx,
                                    AuditService audit) {
        this.tokens = tokens;
        this.users = users;
        this.mail = mail;
        this.templates = templates;
        this.props = props;
        this.clock = clock;
        this.tx = tx;
        this.audit = audit;
    }

    /** Issues a fresh link and emails it, unless one was issued within the cooldown. */
    public void sendVerification(User user) {
        Instant now = clock.instant();
        var last = tokens.latestUnconsumedCreatedAt(user.id(), OneTimePurpose.EMAIL_VERIFY);
        if (last.isPresent() && last.get().isAfter(now.minus(Duration.ofSeconds(RESEND_COOLDOWN_SECONDS)))) {
            log.info("verification_skipped reason=cooldown userId={}", user.id());
            return;
        }

        String raw = SecureTokens.generate();
        OffsetDateTime expires = OffsetDateTime.ofInstant(now.plus(props.auth().emailVerificationTtl()), ZoneOffset.UTC);
        tx.executeWithoutResult(status -> {
            tokens.deleteUnconsumed(user.id(), OneTimePurpose.EMAIL_VERIFY);
            tokens.insert(user.id(), OneTimePurpose.EMAIL_VERIFY, SecureTokens.hash(raw), expires);
        });
        mail.send(templates.verification(user.email(), user.displayName(), raw));
        log.info("verification_issued userId={}", user.id());
    }

    /** Public resend. Does nothing, silently, unless the email belongs to an active, unverified account. */
    public void resend(String rawEmail) {
        String email = EmailAddresses.normalise(rawEmail);
        if (!EmailAddresses.isPlausible(email)) {
            return;
        }
        users.findByEmail(email)
                .filter(User::isActive)
                .filter(u -> !u.isEmailVerified())
                .ifPresent(this::sendVerification);
    }

    /** Consumes a link. Every failure (unknown, used, expired) gives the same error. */
    public void verify(String rawToken, ClientInfo client) {
        if (!SecureTokens.looksLikeToken(rawToken)) {
            throw invalidLink();
        }
        byte[] hash = SecureTokens.hash(rawToken);
        Instant now = clock.instant();
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        UUID verifiedUser = tx.execute(status -> {
            var found = tokens.findForUpdate(hash, OneTimePurpose.EMAIL_VERIFY);
            if (found.isEmpty() || found.get().consumedAt() != null || !found.get().expiresAt().isAfter(now)) {
                return null;
            }
            tokens.markConsumed(found.get().id(), nowUtc);
            users.markEmailVerified(found.get().userId(), nowUtc);
            return found.get().userId();
        });
        if (verifiedUser == null) {
            throw invalidLink();
        }
        audit.record(AuditEvent.EMAIL_VERIFIED, verifiedUser, client, Map.of());
    }

    private static BadRequestException invalidLink() {
        return new BadRequestException(ErrorCode.INVALID_TOKEN, INVALID_LINK);
    }
}
