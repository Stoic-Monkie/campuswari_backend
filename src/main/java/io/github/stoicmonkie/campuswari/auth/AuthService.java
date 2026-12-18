package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import io.github.stoicmonkie.campuswari.mail.MailService;
import io.github.stoicmonkie.campuswari.mail.MailTemplates;
import io.github.stoicmonkie.campuswari.auth.dto.RegisterRequest;
import io.github.stoicmonkie.campuswari.user.EmailAddresses;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import io.github.stoicmonkie.campuswari.user.UserService;
import io.github.stoicmonkie.campuswari.user.UsernamePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Registration and login.
 *
 * <p>Design rules, each of which has a test:
 * <ul>
 *   <li><b>No account enumeration.</b> Registering an email that already exists looks exactly like
 *       registering a new one, and every login failure (unknown email, wrong password, locked,
 *       suspended) returns the same response. Usernames are public anyway (profiles are), so
 *       "username not available" is allowed.</li>
 *   <li><b>No timing oracle.</b> Hashing is the slow part, and it happens on every path: registration
 *       always hashes, and a login for an unknown, locked or suspended account verifies against a
 *       dummy hash, so response time does not reveal which case it was.</li>
 *   <li><b>Brute-force protection.</b> After N wrong passwords the account locks for a while,
 *       counted atomically in SQL. Because the lock hides behind the same generic error, an
 *       attacker also cannot tell whether a lock has started.</li>
 *   <li><b>No hashing under a DB transaction.</b> Argon2 takes ~100 ms; this class is not
 *       {@code @Transactional}, so no database connection is held while it runs.</li>
 * </ul>
 *
 * <p>An account whose email is not verified cannot sign in: the correct password gets a distinct
 * {@code EMAIL_NOT_VERIFIED} (403) so the client can offer "resend the link". Registering again with
 * the same unverified email replaces the pending account and sends a new link, so a missed email is
 * never a dead end.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    /** The owner of a verified account hears about a registration attempt at most this often. */
    static final Duration OWNER_NOTICE_INTERVAL = Duration.ofHours(24);

    static final String INVALID_CREDENTIALS = "Invalid email or password.";
    static final String USERNAME_UNAVAILABLE = "That username is not available.";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final TokenService tokens;
    private final EmailVerificationService verification;
    private final AppProperties props;
    private final Clock clock;
    private final AuditService audit;
    private final MailService mail;
    private final MailTemplates templates;

    /** A real hash of a throw-away password, verified against when no real hash should be used. */
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
                       TokenService tokens, EmailVerificationService verification, AppProperties props, Clock clock,
                       AuditService audit, MailService mail, MailTemplates templates) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicy = passwordPolicy;
        this.tokens = tokens;
        this.verification = verification;
        this.props = props;
        this.clock = clock;
        this.audit = audit;
        this.mail = mail;
        this.templates = templates;
        this.dummyHash = passwordEncoder.encode("campuswari-timing-equaliser");
    }

    // ---- registration ----

    public void register(RegisterRequest request, ClientInfo client) {
        String email = EmailAddresses.normalise(request.email());
        if (!EmailAddresses.isPlausible(email)) {
            throw invalid("Enter a valid email address.");
        }
        if (!props.auth().allowedEmailDomains().contains(EmailAddresses.domain(email))) {
            throw invalid("Registration is limited to college email addresses.");
        }

        String username = UsernamePolicy.normalise(request.username());
        UsernamePolicy.check(username);
        String displayName = UserService.cleanDisplayName(request.displayName());

        List<String> personalWords = new ArrayList<>(List.of(username, EmailAddresses.localPart(email)));
        personalWords.addAll(List.of(displayName.split(" ")));
        passwordPolicy.check(request.password(), personalWords.toArray(String[]::new));

        // Always hash, even if we are about to ignore the request, so timing is the same either way.
        String passwordHash = passwordEncoder.encode(request.password());

        Optional<User> existing = users.findByEmail(email);

        // Usernames are public, so saying one is taken reveals nothing. A pending (unverified)
        // registration may keep its own username when it registers again.
        Optional<User> usernameOwner = users.findByUsername(username);
        boolean ownUsername = usernameOwner.isPresent() && existing.isPresent()
                && usernameOwner.get().id().equals(existing.get().id());
        if (usernameOwner.isPresent() && !ownUsername) {
            throw invalid(USERNAME_UNAVAILABLE);
        }

        if (existing.isPresent()) {
            User user = existing.get();
            if (user.isEmailVerified() || !user.isActive()) {
                // Someone owns this address. Same response as success; nothing changes.
                log.info("registration_ignored reason=email_taken");
                if (user.isEmailVerified() && user.isActive()) {
                    notifyOwnerOfAttempt(user, client);
                }
                return;
            }
            // Pending registration (the "I missed the email" case): the newest attempt replaces it
            // and a new link is sent, so nobody is stuck behind an unverified address.
            try {
                users.refreshPendingRegistration(user.id(), username, displayName, passwordHash)
                        .ifPresent(verification::sendVerification);
            } catch (DuplicateKeyException race) {
                throw invalid(USERNAME_UNAVAILABLE);
            }
            return;
        }

        try {
            User created = users.insert(email, username, displayName, passwordHash);
            verification.sendVerification(created);
        } catch (DuplicateKeyException race) {
            // Another request won between the checks and the insert. The constraint name says which.
            if (String.valueOf(race.getMessage()).contains("users_username_key")) {
                throw invalid(USERNAME_UNAVAILABLE);
            }
            log.info("registration_ignored reason=email_exists_race");
        }
    }

    /**
     * Tells the owner of a verified account that someone tried to register with their address.
     *
     * <p>Two safeguards keep this from becoming an inbox-flooding tool: at most one notice per account per
     * {@link #OWNER_NOTICE_INTERVAL} (the durable count lives in {@code audit_log}, so it survives
     * restarts), and the per-address and per-email registration limits in front of it. The caller's response is identical
     * whether or not this runs, and the mail is sent on a background thread, so neither the body nor the
     * timing reveals that the address was registered.
     *
     * <p>If the cap cannot be checked or recorded (database trouble), nothing is sent: failing closed
     * is better than risking a flood.
     */
    private void notifyOwnerOfAttempt(User owner, ClientInfo client) {
        try {
            Instant since = clock.instant().minus(OWNER_NOTICE_INTERVAL);
            if (audit.countSince(AuditEvent.REGISTRATION_ON_EXISTING_ACCOUNT, owner.id(), since) > 0) {
                log.info("owner_notice_skipped reason=daily_cap userId={}", owner.id());
                return;
            }
        } catch (RuntimeException e) {
            log.error("owner_notice_skipped reason=cap_check_failed userId={} error={}", owner.id(), e.toString());
            return;
        }
        if (!audit.record(AuditEvent.REGISTRATION_ON_EXISTING_ACCOUNT, owner.id(), client, Map.of())) {
            return;
        }
        mail.send(templates.registrationAttempt(owner.email(), owner.displayName()));
        log.info("owner_notice_sent userId={}", owner.id());
    }

    // ---- login ----

    public IssuedTokens login(String rawEmail, String password, ClientInfo client) {
        Instant now = clock.instant();
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        Optional<User> found = users.findByEmail(EmailAddresses.normalise(rawEmail));
        boolean tooLong = password.codePointCount(0, password.length()) > props.security().password().maxLength();

        if (found.isEmpty() || !found.get().isActive() || isLocked(found.get(), now)) {
            // Spend the same time a real check would, then fail identically.
            if (!tooLong) {
                passwordEncoder.matches(password, dummyHash);
            }
            String reason = found.isEmpty() ? "unknown_account" : found.get().isActive() ? "locked" : "inactive";
            log.warn("login_failed reason={}", reason);
            audit.record(AuditEvent.LOGIN_FAILURE, found.map(User::id).orElse(null), client, Map.of("reason", reason));
            throw invalidCredentials();
        }

        User user = found.get();
        if (tooLong || !passwordEncoder.matches(password, user.passwordHash())) {
            registerFailure(user, now, nowUtc, client);
            throw invalidCredentials();
        }

        if (!user.isEmailVerified()) {
            // Only reached with the correct password, so this tells a guesser nothing.
            log.info("login_blocked reason=email_unverified userId={}", user.id());
            audit.record(AuditEvent.LOGIN_BLOCKED, user.id(), client, Map.of("reason", "email_unverified"));
            throw new EmailNotVerifiedException();
        }

        users.recordSuccessfulLogin(user.id(), nowUtc);
        IssuedTokens issued = tokens.issueForLogin(user, client);
        audit.record(AuditEvent.LOGIN_SUCCESS, user.id(), client, Map.of());
        return issued;
    }

    private void registerFailure(User user, Instant now, OffsetDateTime nowUtc, ClientInfo client) {
        AppProperties.Login rules = props.security().login();
        OffsetDateTime lockUntil = OffsetDateTime.ofInstant(now.plus(rules.lockoutDuration()), ZoneOffset.UTC);

        users.recordFailedLogin(user.id(), nowUtc, rules.maxFailedAttempts(), lockUntil).ifPresent(updated -> {
            Map<String, String> details = Map.of("reason", "wrong_password",
                    "attempts", Integer.toString(updated.failedLoginAttempts()));
            if (isLocked(updated, now)) {
                log.warn("account_locked userId={} attempts={}", updated.id(), updated.failedLoginAttempts());
                audit.record(AuditEvent.ACCOUNT_LOCKED, updated.id(), client, details);
            } else {
                log.warn("login_failed userId={} attempts={}", updated.id(), updated.failedLoginAttempts());
                audit.record(AuditEvent.LOGIN_FAILURE, updated.id(), client, details);
            }
        });
    }

    private static boolean isLocked(User user, Instant now) {
        return user.lockedUntil() != null && user.lockedUntil().isAfter(now);
    }

    private static BadRequestException invalid(String message) {
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, message);
    }

    private static UnauthorizedException invalidCredentials() {
        return new UnauthorizedException(INVALID_CREDENTIALS);
    }
}
