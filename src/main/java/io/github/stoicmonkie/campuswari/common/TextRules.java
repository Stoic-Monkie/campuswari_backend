package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;

import java.text.Normalizer;

/**
 * Cleans user-written text (display names, bios, later posts and comments) before it is stored.
 *
 * <p>What it does: Unicode NFC normalisation, trimming, collapsing runs of spaces (single-line
 * text), and rejection of characters that are used to spoof or break layouts:
 * <ul>
 *   <li>control characters (NUL, tab, escape, ...), and newlines in single-line fields;</li>
 *   <li>bidirectional overrides and isolates (U+202A to U+202E, U+2066 to U+2069), which can make
 *       text display reversed or disguise other text;</li>
 *   <li>zero-width space, BOM, and line or paragraph separators.</li>
 * </ul>
 *
 * <p>Deliberately <b>allowed</b>: zero-width joiner and non-joiner (U+200D, U+200C). Indic scripts
 * (Hindi, Malayalam, Bengali, ...) and emoji sequences need them to render correctly, and this is
 * a campus app where many names are written in those scripts.
 *
 * <p>Output encoding (HTML escaping) is the client's job; this class does not try to strip markup.
 */
public final class TextRules {

    private TextRules() {
    }

    /**
     * @param field     name used in the error message (never the content)
     * @param multiline true for bios and posts (newlines kept), false for names (single line)
     * @return cleaned text, possibly empty; callers decide whether empty is acceptable
     */
    public static String clean(String field, String raw, boolean multiline) {
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC);
        if (multiline) {
            text = text.replace("\r\n", "\n").replace('\r', '\n');
        }
        if (text.codePoints().anyMatch(cp -> isForbidden(cp, multiline))) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    field + " contains characters that are not allowed.");
        }
        return multiline ? text.strip() : text.replaceAll("[\\p{Z}\\s]+", " ").strip();
    }

    private static boolean isForbidden(int codePoint, boolean multiline) {
        if (codePoint == '\n') {
            return !multiline;
        }
        if (Character.getType(codePoint) == Character.CONTROL) {
            return true;
        }
        return codePoint == 0x200B                                // zero-width space
                || codePoint == 0xFEFF                            // BOM / zero-width no-break space
                || codePoint == 0x2028 || codePoint == 0x2029     // line / paragraph separator
                || (codePoint >= 0x202A && codePoint <= 0x202E)   // bidi embeddings and overrides
                || (codePoint >= 0x2066 && codePoint <= 0x2069);  // bidi isolates
    }
}
