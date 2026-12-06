package com.example.hms.architecture;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.service.clinicalrules.ClinicalRuleRegistry;
import com.example.hms.service.clinicalrules.ClinicalRuleSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.MessageSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards the texts shared by the clinical rules page and the sign-off pack. */
class ClinicalRuleTextGuardTest {

    private static final Pattern INTERNAL_REFERENCE = Pattern.compile(
        "\\bD[0-9]{3,5}\\b|\\b(?-i:r)[0-9]{2,}\\b|\\bQA\\b|"
            + "\\b(?:fiche|scorecard)\\s+K[0-9]+\\b|"
            + "\\b(?:coordinateur|coordinator|coordinador)\\b",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    // A rule's immutable version identifier (e.g. 2026-11-28.1) is not a prose date.
    private static final Pattern ISO_PROSE_DATE = Pattern.compile("\\b[0-9]{4}-[0-9]{2}-[0-9]{2}\\b(?!\\.[0-9])");

    @Test
    void registeredRuleTextsContainNoInternalReferencesAndFrenchDatesAreReadable() {
        MessageSource messages = TestMessageSources.bundles();
        List<String> problems = new ArrayList<>();
        assertThat(ClinicalRuleRegistry.all()).isNotEmpty();
        for (ClinicalRuleSet rule : ClinicalRuleRegistry.all()) {
            for (String key : List.of(rule.titleKey(), rule.descriptionKey(), rule.sourceKey(), rule.approverKey())) {
                for (String language : List.of("fr", "en", "es")) {
                    String text = messages.getMessage(key, null, Locale.forLanguageTag(language));
                    // Preserve the decision date as cited in the approved minors' rights source.
                    String prose = key.equals("clinicalRules.rule.MINOR_PORTAL_RIGHTS.source")
                        ? text.replace("Décision du propriétaire du 2026-11-27", "") : text;
                    if (INTERNAL_REFERENCE.matcher(text).find()
                        || (language.equals("fr") && ISO_PROSE_DATE.matcher(prose).find())) {
                        problems.add(language + ": " + key);
                    }
                }
            }
        }
        assertThat(problems).as("clinician-facing rule texts with internal references or ISO prose dates").isEmpty();
    }

    @Test
    void maternityRoutingIsAttributedToThePlatform() {
        var messages = TestMessageSources.bundles();
        for (String rule : List.of("MATERNAL_EWS_ESCALATION", "URGENT_ALERT_ESCALATION")) {
            String key = "clinicalRules.rule." + rule + ".description";
            assertThat(messages.getMessage(key, null, Locale.FRENCH)).contains("décision de la plateforme du 28 novembre 2026");
            assertThat(messages.getMessage(key, null, Locale.ENGLISH)).contains("platform decision of 28 November 2026");
            assertThat(messages.getMessage(key, null, Locale.forLanguageTag("es")))
                .contains("decisión de la plataforma del 28 de noviembre de 2026");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"recette r77", "QA round r81", "D3862", "D4181", "fiche K4", "scorecard K4",
        "décision du coordinateur", "coordinator decision", "decisión del coordinador"})
    void detectsInternalReferences(String text) {
        assertThat(INTERNAL_REFERENCE.matcher(text).find()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OMS LQSI", "HAS 2014", "ISO 15189:2022 §7.4.1.3", "BSH G158",
        "CSP R4351-2", "Décision locale de la plateforme, provisoire", "28 novembre 2026", "version 2026-11-28.1"})
    void preservesSourcesLocalPolicyQualificationsAndVersionIdentifiers(String text) {
        assertThat(INTERNAL_REFERENCE.matcher(text).find()).isFalse();
        assertThat(ISO_PROSE_DATE.matcher(text).find()).isFalse();
    }

    @Test
    void detectsIsoDatesInFrenchProse() {
        assertThat(ISO_PROSE_DATE.matcher("Décision du 2026-11-28, provisoire").find()).isTrue();
    }
}
