package io.github.stoicmonkie.campuswari.support;

import io.github.stoicmonkie.campuswari.mail.Email;
import io.github.stoicmonkie.campuswari.mail.EmailSender;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Test double: remembers every email instead of sending it. Can be told to fail, to test outages. */
public class RecordingEmailSender implements EmailSender {

    private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9_-]{43})");

    private final List<Email> sent = new CopyOnWriteArrayList<>();
    private volatile boolean failing;

    @Override
    public void send(Email email) throws Exception {
        if (failing) {
            throw new IllegalStateException("simulated SMTP outage");
        }
        sent.add(email);
    }

    public void clear() {
        sent.clear();
        failing = false;
    }

    public void failFromNowOn() {
        failing = true;
    }

    public List<Email> sentTo(String address) {
        return sent.stream().filter(e -> e.to().equals(address)).toList();
    }

    /** The raw token inside the most recent email to this address. */
    public String latestTokenFor(String address) {
        List<Email> mails = sentTo(address);
        if (mails.isEmpty()) {
            throw new AssertionError("no email was sent to " + address);
        }
        Matcher m = TOKEN.matcher(mails.get(mails.size() - 1).body());
        if (!m.find()) {
            throw new AssertionError("no token link in the email to " + address);
        }
        return m.group(1);
    }
}
