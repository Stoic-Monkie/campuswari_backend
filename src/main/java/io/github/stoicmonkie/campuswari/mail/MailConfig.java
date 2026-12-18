package io.github.stoicmonkie.campuswari.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration(proxyBeanMethods = false)
public class MailConfig {

    private static final Logger log = LoggerFactory.getLogger(MailConfig.class);

    /**
     * Fails at startup, not at the first registration, if SMTP mode is chosen without credentials.
     */
    @Bean
    public EmailSender emailSender(AppMailProperties props, MailCredentials credentials) {
        if (props.mode() == AppMailProperties.Mode.LOG) {
            log.warn("app.mail.mode=LOG: emails are written to the log and NOT sent. Fine for development only.");
            return new LogEmailSender();
        }
        if (!credentials.complete()) {
            throw new IllegalStateException(
                    "app.mail.mode=SMTP needs app.auth.sender-email and app.auth.sender-app-password");
        }
        String from = props.from() != null ? props.from() : credentials.senderEmail();
        log.info("Email: sending through {}:{} as {}", props.smtpHost(), props.smtpPort(), from);
        return SmtpEmailSender.create(props.smtpHost(), props.smtpPort(), credentials.senderEmail(),
                credentials.senderAppPassword(), from);
    }

    /** One small background pool: slow SMTP calls must never delay an HTTP response. */
    @Bean
    public TaskExecutor mailTaskExecutor(AppMailProperties props) {
        if (!props.async()) {
            return new SyncTaskExecutor();
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mail-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(200);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }
}
