package io.github.stoicmonkie.campuswari.mail;

/** Delivers one email, blocking until done. Callers go through {@link MailService}, which is asynchronous. */
public interface EmailSender {

    void send(Email email) throws Exception;
}
