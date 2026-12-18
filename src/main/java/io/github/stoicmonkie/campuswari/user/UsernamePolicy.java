package io.github.stoicmonkie.campuswari.user;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Username rules, used by registration (Patch 4) and public profile lookups.
 *
 * <ul>
 *   <li>3 to 30 characters: lowercase ASCII letters, digits and underscores;</li>
 *   <li>starts and ends with a letter or digit, and never has two underscores in a row;</li>
 *   <li>not on the reserved list (so nobody can be "admin", or "me", which would clash with
 *       {@code /api/users/me}).</li>
 * </ul>
 *
 * <p>Input is normalised with Unicode NFKC first, so full-width look-alikes ("ＡＤＭＩＮ") collapse
 * to plain ASCII and hit the reserved list. Anything still non-ASCII afterwards (Cyrillic
 * look-alikes, for example) fails the format check. The database CHECK is looser
 * ({@code ^[a-z0-9_]{3,30}$}); this policy is the stricter, application-level rule.
 */
public final class UsernamePolicy {

    private static final Pattern FORMAT = Pattern.compile("^[a-z0-9][a-z0-9_]{1,28}[a-z0-9]$");

    static final Set<String> RESERVED = Set.of(
            "me", "admin", "administrator", "root", "system", "support", "help", "staff", "official",
            "moderator", "moderators", "mod", "mods", "security", "abuse", "postmaster", "webmaster",
            "campuswari", "campus", "api", "www", "app", "null", "undefined", "anonymous", "deleted",
            "login", "logout", "signin", "signup", "register", "settings", "profile", "account",
            "user", "users", "post", "posts", "comment", "comments", "report", "reports", "block",
            "explore", "search", "notifications", "feed", "home", "about", "terms", "privacy");

    private UsernamePolicy() {
    }

    /** Trims, applies NFKC and lowercases. Never returns null. */
    public static String normalise(String raw) {
        if (raw == null) {
            return "";
        }
        return Normalizer.normalize(raw.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** Format only: used for lookups, where an ill-formed name simply means "not found". */
    public static boolean isWellFormed(String normalised) {
        return FORMAT.matcher(normalised).matches() && !normalised.contains("__");
    }

    public static boolean isReserved(String normalised) {
        return RESERVED.contains(normalised);
    }

    /** Full check for choosing a username. Expects the output of {@link #normalise}. */
    public static void check(String normalised) {
        if (!isWellFormed(normalised)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "Username must be 3 to 30 characters: lowercase letters, digits and underscores, "
                            + "starting and ending with a letter or digit.");
        }
        if (isReserved(normalised)) {
            // Same wording a "taken" username will get in Patch 4, so reserved names are not revealed.
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "That username is not available.");
        }
    }
}
