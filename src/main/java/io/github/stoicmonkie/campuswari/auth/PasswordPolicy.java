package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Password rules, following NIST SP 800-63B: <b>length and blocklists, not composition rules</b>.
 * "Must contain a symbol" produces {@code Password1!}; a long passphrase that is not on a breach
 * list is far stronger.
 *
 * <p>Messages never repeat the password. Min and max length come from configuration; the maximum
 * exists so nobody can make the server hash a megabyte of input.
 */
@Component
public class PasswordPolicy {

    private static final String COMMON_PASSWORDS_RESOURCE = "security/common-passwords.txt";
    private static final int MIN_DISTINCT_CHARACTERS = 5;
    private static final int MIN_CONTEXT_WORD_LENGTH = 3;

    private final int minLength;
    private final int maxLength;
    private final Set<String> common;

    public PasswordPolicy(AppProperties props) {
        this.minLength = props.security().password().minLength();
        this.maxLength = props.security().password().maxLength();
        this.common = loadCommonPasswords();
    }

    /**
     * @param password     the candidate password
     * @param contextWords values the password must not contain (username, display name, email
     *                     local part); words shorter than 3 characters are ignored
     * @throws BadRequestException with a client-safe reason when the password is not acceptable
     */
    public void check(String password, String... contextWords) {
        if (password == null) {
            throw reject("Password is required.");
        }

        int length = password.codePointCount(0, password.length());
        if (length < minLength) {
            throw reject("Password must be at least " + minLength + " characters long.");
        }
        if (length > maxLength) {
            throw reject("Password must be at most " + maxLength + " characters long.");
        }
        if (password.codePoints().distinct().count() < MIN_DISTINCT_CHARACTERS) {
            throw reject("Password is too repetitive.");
        }

        String lower = password.toLowerCase(Locale.ROOT);
        if (isCommon(lower)) {
            throw reject("Password is too common.");
        }

        for (String word : contextWords) {
            if (word != null && word.length() >= MIN_CONTEXT_WORD_LENGTH
                    && lower.contains(word.toLowerCase(Locale.ROOT))) {
                throw reject("Password must not contain your name, username or email.");
            }
        }
    }

    /** Exact match, or a common word with only digits/symbols added at the end ("welcome@123"). */
    private boolean isCommon(String lower) {
        if (common.contains(lower)) {
            return true;
        }
        String base = lower.replaceAll("[^\\p{L}]+$", "");
        return !base.isEmpty() && !base.equals(lower) && common.contains(base);
    }

    private static BadRequestException reject(String reason) {
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, reason);
    }

    private static Set<String> loadCommonPasswords() {
        Set<String> result = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource(COMMON_PASSWORDS_RESOURCE).getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String entry = line.strip().toLowerCase(Locale.ROOT);
                if (!entry.isEmpty() && !entry.startsWith("#")) {
                    result.add(entry);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + COMMON_PASSWORDS_RESOURCE, e);
        }
        return Set.copyOf(result);
    }
}
