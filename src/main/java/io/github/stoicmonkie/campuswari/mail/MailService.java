package io.github.stoicmonkie.campuswari.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.concurrent.RejectedExecutionException;

/**
 * Hands emails to a background thread and returns immediately. Two reasons:
 * <ul>
 *   <li><b>No timing oracle.</b> Sending takes about a second; if the request waited for it, "this
 *       email is registered" would be visible in the response time.</li>
 *   <li><b>Failures do not break requests.</b> A mail outage is logged and the user can ask for a
 *       new link; it never turns a registration into a 500.</li>
 * </ul>
 * The recipient is logged as a domain only, to keep addresses out of routine logs.
 */
@Service
public class MailService {

    private static final Logger log = LoggerFactory.getLogger(MailService.class);

    private final EmailSender sender;
    private final TaskExecutor executor;

    public MailService(EmailSender sender, TaskExecutor mailTaskExecutor) {
        this.sender = sender;
        this.executor = mailTaskExecutor;
    }

    public void send(Email email) {
        try {
            executor.execute(() -> deliver(email));
        } catch (RejectedExecutionException queueFull) {
            log.error("mail_dropped reason=queue_full toDomain={}", domainOf(email.to()));
        }
    }

    private void deliver(Email email) {
        try {
            sender.send(email);
            log.info("mail_sent toDomain={} subject=\"{}\"", domainOf(email.to()), email.subject());
        } catch (Exception e) {
            log.error("mail_failed toDomain={} subject=\"{}\" error={}", domainOf(email.to()), email.subject(),
                    e.toString());
        }
    }

    private static String domainOf(String address) {
        int at = address.lastIndexOf('@');
        return at < 0 ? "?" : address.substring(at + 1);
    }
}
