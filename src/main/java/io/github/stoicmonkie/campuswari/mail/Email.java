package io.github.stoicmonkie.campuswari.mail;

/** A plain-text message. {@code to} is always a normalised, validated address (no line breaks). */
public record Email(String to, String subject, String body) {
}
