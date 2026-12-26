package com.example.hms.service.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.ProcedureOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** QA r115, provisional rule PROCEDURE_CONSENT_TO_START: which acts need a consent or a reason to start. */
class ProcedureConsentToStartTest {

    @ParameterizedTest(name = "anaesthesia « {0} » needs a consent: {1}")
    @CsvSource(nullValues = "-", value = {
        "Générale,true", "Anesthésie loco-régionale,true", "locorégionale,true", "Rachianesthésie,true",
        "Péridurale,true", "spinal,true", "Raquídea,true", "locale + sédation,true", "Bloc axillaire,true",
        "-,true", "'',true", "AG,true",
        "Locale,false", "local,false", "Topique,false"})
    void theKindOfAnaesthesiaDecides(String kind, boolean needed) {
        assertThat(ProcedureConsentToStart.appliesTo(ProcedureOrder.builder().procedureName("Biopsie")
            .requiresAnesthesia(true).anesthesiaType(kind).build())).isEqualTo(needed);
    }

    @ParameterizedTest(name = "{0} / {1}: {2}")
    @CsvSource(nullValues = "-", value = {
        "Chirurgie,Appendicectomie,true", "SURGICAL,Appendectomy,true", "Quirúrgico,Apendicectomía,true",
        "-,Chirurgie de la main,true",
        "Soins,Pansement,false", "-,Suture,false", "Diagnostic,Biopsie,false"})
    void surgeryIsReadFromTheCategoryOrTheName(String category, String name, boolean needed) {
        assertThat(ProcedureConsentToStart.appliesTo(ProcedureOrder.builder().procedureName(name)
            .procedureCategory(category).build())).isEqualTo(needed);
    }

    @Test
    @DisplayName("sedation needs a consent, or a reason long enough to read; with a consent no reason is kept")
    void aConsentOrAReason() {
        ProcedureOrder act = ProcedureOrder.builder().procedureName("Biopsie").requiresSedation(true).build();

        for (String reason : new String[] {null, "  ", "x"}) {
            assertThatThrownBy(() -> ProcedureConsentToStart.requireConsentOrReason(act, false, reason))
                .isInstanceOf(FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "procedureOrder.start.consentOrReason");
        }
        assertThat(ProcedureConsentToStart.requireConsentOrReason(act, false, "  Life-threatening emergency "))
            .isEqualTo("Life-threatening emergency");
        assertThat(ProcedureConsentToStart.requireConsentOrReason(act, true, "Life-threatening emergency")).isNull();
        assertThat(ProcedureConsentToStart.requireConsentOrReason(
            ProcedureOrder.builder().procedureName("Suture").build(), false, null)).isNull();
    }
}
