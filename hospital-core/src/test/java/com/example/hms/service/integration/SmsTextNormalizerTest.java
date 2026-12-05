package com.example.hms.service.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SmsTextNormalizer (D5800)")
class SmsTextNormalizerTest {

    @Test
    @DisplayName("maps the characters the operator replaced with '?' to their closest form")
    void mapsClosestForms() {
        assertThat(SmsTextNormalizer.normalize("l\u2019h\u00f4pital")).isEqualTo("l'hopital");
        assertThat(SmsTextNormalizer.normalize("\u00ea \u00e2 \u00ee \u00fb \u00e7 \u00eb \u00ef")).isEqualTo("e a i u c e i");
        assertThat(SmsTextNormalizer.normalize("c\u0153ur \u0152uvre")).isEqualTo("coeur OEuvre");
        assertThat(SmsTextNormalizer.normalize("\u00ab 1 \u00bb \u201cx\u201d \u2018y\u2019")).isEqualTo("\" 1 \" \"x\" 'y'");
        assertThat(SmsTextNormalizer.normalize("a\u2026 b\u00a0c\u202fd \u2013 \u2014")).isEqualTo("a... b c d - -");
        assertThat(SmsTextNormalizer.normalize("\u00e0 votre")).isEqualTo("a votre");
    }

    @Test
    @DisplayName("keeps ASCII and the proven accented letters, URLs and codes untouched")
    void keepsAllowed() {
        String text = "Gu\u00e9 \u00c9t\u00e9 https://e-keneya.example/r?t=Ab-9_x&c=1234 [1] {2} ~ ^ | \\ \n";
        assertThat(SmsTextNormalizer.normalize(text)).isEqualTo(text);
    }

    @Test
    @DisplayName("a decomposed accent composes: e + acute stays é, o + circumflex becomes o, a lone mark is dropped")
    void decomposedAccents() {
        assertThat(SmsTextNormalizer.normalize("M" + "é" + "dical")).isEqualTo("Médical");
        assertThat(SmsTextNormalizer.normalize("h" + "ô" + "pital")).isEqualTo("hopital");
        assertThat(SmsTextNormalizer.normalize("á̧ ́x")).doesNotContain("?");
    }

    @Test
    @DisplayName("falls to the NFD base letter, then to '?'")
    void fallbacks() {
        assertThat(SmsTextNormalizer.normalize("\u0161 \u017e")).isEqualTo("s z");
        assertThat(SmsTextNormalizer.normalize("\u4e2d")).isEqualTo("?");
        assertThat(SmsTextNormalizer.normalize("\ud83d\ude00")).isEqualTo("?");
    }

    @Test
    @DisplayName("is idempotent, null-safe, and counts extension characters twice")
    void properties() {
        String once = SmsTextNormalizer.normalize("L\u2019h\u00f4pital \u00ab ok \u00bb \u20ac");
        assertThat(SmsTextNormalizer.normalize(once)).isEqualTo(once);
        assertThat(SmsTextNormalizer.isGsm7(once)).isTrue();
        assertThat(SmsTextNormalizer.normalize(null)).isNull();
        assertThat(SmsTextNormalizer.septets("a[b]")).isEqualTo(6);
    }
}
