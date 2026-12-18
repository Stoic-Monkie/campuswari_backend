package io.github.stoicmonkie.campuswari.mail;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** The wording of every email we send. Plain text on purpose: nothing to inject, nothing to render wrongly. */
@Component
public class MailTemplates {

    private final AppMailProperties mail;
    private final AppProperties props;

    public MailTemplates(AppMailProperties mail, AppProperties props) {
        this.mail = mail;
        this.props = props;
    }

    public Email verification(String to, String displayName, String rawToken) {
        String link = mail.frontendBaseUrl() + "/verify-email?token=" + rawToken;
        return new Email(to, "Verify your CampusWari email", """
                Hi %s,

                Confirm your email address to finish creating your CampusWari account:

                %s

                This link works once and expires in %s. If you did not sign up, ignore this email: nothing will happen.

                CampusWari
                """.formatted(displayName, link, describe(props.auth().emailVerificationTtl())));
    }

    public Email passwordReset(String to, String displayName, String rawToken) {
        String link = mail.frontendBaseUrl() + "/reset-password?token=" + rawToken;
        return new Email(to, "Reset your CampusWari password", """
                Hi %s,

                Someone asked to reset the password for this CampusWari account. To choose a new one, open:

                %s

                This link works once and expires in %s. If you did not ask for this, ignore this email: your password stays as it is.

                CampusWari
                """.formatted(displayName, link, describe(props.auth().passwordResetTtl())));
    }

    public Email passwordChanged(String to, String displayName) {
        return new Email(to, "Your CampusWari password was changed", """
                Hi %s,

                The password for your CampusWari account was just changed, and you were signed out everywhere.

                If this was you, there is nothing more to do. If it was not, reset your password again right away.

                CampusWari
                """.formatted(displayName));
    }

    /**
     * Sent to the owner of a verified account when someone registers with their address. Says nothing
     * about who tried, contains no link or token, and changes nothing: it is information only.
     */
    public Email registrationAttempt(String to, String displayName) {
        return new Email(to, "Someone tried to register with your CampusWari email", """
                Hi %s,

                Someone just tried to create a new CampusWari account using this email address. Nothing was changed: your account and your password are exactly as they were.

                If it was you, you already have an account, so just sign in at %s. If you forgot your password, use "Forgot password" on the sign-in page.

                If it was not you, you can ignore this email. We send at most one of these a day.

                CampusWari
                """.formatted(displayName, mail.frontendBaseUrl()));
    }

    private static String describe(Duration ttl) {
        long minutes = ttl.toMinutes();
        if (minutes >= 60 && minutes % 60 == 0) {
            return (minutes / 60) + (minutes == 60 ? " hour" : " hours");
        }
        return Math.max(minutes, 1) + " minutes";
    }
}
