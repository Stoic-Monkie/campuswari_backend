package io.github.stoicmonkie.campuswari.common;

/** Small checks on user-written text that posts and comments both need. */
public final class TextChecks {

    private TextChecks() {
    }

    /**
     * Empty, or nothing but spaces. {@code String.strip()} leaves a non-breaking space (U+00A0) in
     * place, so a text of only those would look blank to readers but pass a plain {@code isEmpty()}.
     */
    public static boolean isBlank(String text) {
        return text.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }

    /** Length in Unicode characters, not UTF-16 units (an emoji counts once). */
    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }
}
