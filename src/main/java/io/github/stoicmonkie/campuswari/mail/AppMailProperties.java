package io.github.stoicmonkie.campuswari.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code app.mail}. Every field has a safe default, so an existing config keeps working.
 *
 * <ul>
 *   <li>{@code mode}: {@code LOG} (default) only writes emails to the application log, which is what
 *       development and tests want; {@code SMTP} really sends them using {@link MailCredentials}.</li>
 *   <li>{@code from}: sender address. For Gmail it must be the account that owns the app password,
 *       otherwise Gmail rewrites it; blank means "use app.auth.sender-email".</li>
 *   <li>{@code smtpHost}, {@code smtpPort}: default {@code smtp.gmail.com}:587 (STARTTLS, required).</li>
 *   <li>{@code frontendBaseUrl}: where links in emails point, e.g. {@code https://app.example.edu}.</li>
 *   <li>{@code async}: send on a background thread (default), so response time does not reveal
 *       whether an email was sent. Tests switch it off.</li>
 * </ul>
 */
@ConfigurationProperties("app.mail")
public record AppMailProperties(Mode mode, String from, String frontendBaseUrl, Boolean async,
                                String smtpHost, Integer smtpPort) {

    public enum Mode {
        LOG,
        SMTP
    }

    public AppMailProperties {
        mode = mode == null ? Mode.LOG : mode;
        from = from == null || from.isBlank() ? null : from.strip();
        String base = frontendBaseUrl == null || frontendBaseUrl.isBlank() ? "http://localhost:3000" : frontendBaseUrl.strip();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (!base.matches("^https?://[^/\\s]+$")) {
            throw new IllegalArgumentException("app.mail.frontend-base-url must look like https://host[:port]");
        }
        frontendBaseUrl = base;
        async = async == null || async;
        smtpHost = smtpHost == null || smtpHost.isBlank() ? "smtp.gmail.com" : smtpHost.strip();
        smtpPort = smtpPort == null ? 587 : smtpPort;
    }
}
