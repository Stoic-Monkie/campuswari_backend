package io.github.stoicmonkie.campuswari.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The sending account, read from {@code app.auth.sender-email} and {@code app.auth.sender-app-password}.
 * For Gmail this is an <b>app password</b> (Google Account, Security, 2-Step Verification, App passwords),
 * never the real account password. Spaces in it (Google shows it in groups of four) are ignored.
 *
 * <p>Bound separately from {@code AppProperties} so that record stays free of secrets, and
 * {@code toString} hides the password.
 */
@ConfigurationProperties("app.auth")
public record MailCredentials(String senderEmail, String senderAppPassword) {

    public MailCredentials {
        senderEmail = senderEmail == null ? null : senderEmail.strip();
        senderAppPassword = senderAppPassword == null ? null : senderAppPassword.replace(" ", "");
    }

    boolean complete() {
        return senderEmail != null && !senderEmail.isBlank()
                && senderAppPassword != null && !senderAppPassword.isBlank();
    }

    @Override
    public String toString() {
        return "MailCredentials[senderEmail=" + senderEmail + ", senderAppPassword=redacted]";
    }
}
