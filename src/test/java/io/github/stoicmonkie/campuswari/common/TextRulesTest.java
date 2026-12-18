package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextRulesTest {

    private static String name(String raw) {
        return TextRules.clean("displayName", raw, false);
    }

    private static String bio(String raw) {
        return TextRules.clean("bio", raw, true);
    }

    @Test
    void trimsAndCollapsesSpacesInSingleLineText() {
        assertThat(name("  Ada   Lovelace  ")).isEqualTo("Ada Lovelace");
    }

    @Test
    void collapsesNonBreakingAndOtherUnicodeSpaces() {
        assertThat(name("A  B C")).isEqualTo("A B C");
    }

    @Test
    void normalisesToNfc() {
        assertThat(name("é")).isEqualTo("é");
    }

    @Test
    void returnsEmptyForBlankInputAndLeavesTheDecisionToTheCaller() {
        assertThat(name("   ")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "a\u0000b",       // NUL
            "a\tb",           // tab
            "a\u001Bb",       // escape
            "a\u007Fb",       // delete
            "a\u0085b",       // NEL (C1 control)
    })
    void rejectsControlCharacters(String raw) {
        assertThatThrownBy(() -> name(raw)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> bio(raw)).isInstanceOf(BadRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "abc‮def",   // right-to-left override
            "abc‪def",   // left-to-right embedding
            "abc⁦def",   // left-to-right isolate
            "abc⁩def",   // pop directional isolate
            "ab​cd",     // zero-width space
            "﻿abc",      // byte order mark
            "ab cd",     // line separator
            "ab cd",     // paragraph separator
    })
    void rejectsSpoofingAndInvisibleCharacters(String raw) {
        assertThatThrownBy(() -> name(raw)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> bio(raw)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void allowsZeroWidthJoinersNeededByIndicScriptsAndEmoji() {
        String conjunct = "क्‍ष";                          // Devanagari with ZWJ
        String malayalam = "ന്‌മ";                         // with ZWNJ
        String family = "👨‍👩‍👧";    // emoji ZWJ sequence

        assertThat(name(conjunct)).isEqualTo(conjunct);
        assertThat(name(malayalam)).isEqualTo(malayalam);
        assertThat(name(family)).isEqualTo(family);
    }

    @Test
    void singleLineTextRejectsNewlines() {
        assertThatThrownBy(() -> name("line one\nline two")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void multiLineTextKeepsNewlinesAndNormalisesLineEndings() {
        assertThat(bio("  first\r\nsecond\rthird  ")).isEqualTo("first\nsecond\nthird");
    }

    @Test
    void errorNamesTheFieldButNeverEchoesTheContent() {
        assertThatThrownBy(() -> name("secret‮value"))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.getMessage()).contains("displayName").doesNotContain("secret");
                });
    }
}
