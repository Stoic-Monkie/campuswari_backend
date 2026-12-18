package io.github.stoicmonkie.campuswari.user;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Email normalisation and basic shape checks.
 *
 * <p>Normalising means trim and lowercase, so {@code Ada@College.EDU} and {@code ada@college.edu}
 * are the same account. (Strictly, the local part of an address can be case-sensitive; in practice
 * no mail provider treats it that way, and treating them as distinct invites impersonation.) The
 * database enforces the same rule with a CHECK ({@code email = lower(email)}).
 *
 * <p>{@link #isPlausible} is intentionally conservative, not a full RFC 5322 parser: the only
 * real proof an address works is the verification email (Patch 5). It rejects anything exotic
 * (quoted local parts, IP-literal domains, consecutive dots) that a student address never needs.
 */
public final class EmailAddresses {

    private static final Pattern PLAUSIBLE = Pattern.compile(
            "^[a-z0-9][a-z0-9._%+'-]{0,63}@[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$");

    private EmailAddresses() {
    }

    public static String normalise(String raw) {
        return raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
    }

    /** Expects a normalised address. */
    public static boolean isPlausible(String normalised) {
        return normalised.length() <= 254
                && !normalised.contains("..")
                && PLAUSIBLE.matcher(normalised).matches();
    }

    /** Part before the last '@'. Expects a plausible address. */
    public static String localPart(String normalised) {
        int at = normalised.lastIndexOf('@');
        return at < 0 ? normalised : normalised.substring(0, at);
    }

    /** Part after the last '@'. Expects a plausible address. */
    public static String domain(String normalised) {
        int at = normalised.lastIndexOf('@');
        return at < 0 ? "" : normalised.substring(at + 1);
    }
}
