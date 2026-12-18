package io.github.stoicmonkie.campuswari.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development sender: writes the whole email, link included, to the log so you can click it.
 * <b>Never use in production</b>: it would put live verification and reset links in the logs.
 * {@code MailConfig} warns loudly at startup when this one is active.
 */
public class LogEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LogEmailSender.class);

    @Override
    public void send(Email email) {
        log.info("EMAIL (log mode, not sent) to={} subject=\"{}\"\n{}", email.to(), email.subject(), email.body());
    }
}
