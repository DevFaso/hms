package com.example.hms.service.billing;

import com.example.hms.enums.EncounterType;
import com.example.hms.enums.PriceListSystemKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4221 (round 81): which consultation tariff a visit takes, and the guard of the class: every consultation key
 * a hospital can link in its price list is one some visit is billed by. A key added to
 * {@link PriceListSystemKey} that no visit ever takes would be offered in the price list screen and price nothing.
 */
@DisplayName("Consultation tariff: the visit's kind picks the price-list key")
class ConsultationTariffContextTest {

    /** A Friday. */
    private static final LocalDateTime FRIDAY_MORNING = LocalDateTime.of(2026, 11, 27, 10, 0);

    @ParameterizedTest(name = "{0} / {1} / {2} at {3} -> {4}")
    @CsvSource(delimiter = ';', nullValues = "-", value = {
        // the QA case: an emergency walk-in at 05:35
        "EMERGENCY;Urgences;URG;2026-11-27T05:35;CONSULTATION_EMERGENCY_NIGHT,CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "EMERGENCY;Urgences;URG;2026-11-27T06:00;CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "EMERGENCY;Urgences;URG;2026-11-27T19:59;CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "EMERGENCY;Urgences;URG;2026-11-27T20:00;CONSULTATION_EMERGENCY_NIGHT,CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "EMERGENCY;-;-;2026-11-29T11:00;CONSULTATION_EMERGENCY_NIGHT,CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "EMERGENCY;-;-;-;CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        // a consultation opened in the emergency department is an emergency visit
        "CONSULTATION;Service des urgences;-;2026-11-27T10:00;CONSULTATION_EMERGENCY,CONSULTATION_DEFAULT",
        "CONSULTATION;Médecine générale;MG;2026-11-27T05:35;CONSULTATION_DEFAULT",
        "CONSULTATION;-;-;-;CONSULTATION_DEFAULT",
        "-;-;-;-;CONSULTATION_DEFAULT",
        "FOLLOW_UP;Médecine générale;MG;2026-11-27T10:00;CONSULTATION_FOLLOW_UP,CONSULTATION_DEFAULT",
        "FOLLOW_UP;Pédiatrie;PED;2026-11-27T10:00;CONSULTATION_FOLLOW_UP,CONSULTATION_PAEDIATRICS,CONSULTATION_DEFAULT",
        "CONSULTATION;Pédiatrie;PED;2026-11-27T10:00;CONSULTATION_PAEDIATRICS,CONSULTATION_DEFAULT",
        "CONSULTATION;Paediatrics;-;2026-11-27T10:00;CONSULTATION_PAEDIATRICS,CONSULTATION_DEFAULT",
        "CONSULTATION;Gynécologie-obstétrique;GYN;2026-11-27T10:00;CONSULTATION_GYNAECOLOGY,CONSULTATION_DEFAULT",
        "CONSULTATION;Chirurgie générale;CHIR;2026-11-27T10:00;CONSULTATION_SURGERY,CONSULTATION_DEFAULT",
        "CONSULTATION;Médecine interne;MED;2026-11-27T10:00;CONSULTATION_INTERNAL_MEDICINE,CONSULTATION_DEFAULT",
        "CONSULTATION;Consultation prénatale;CPN;2026-11-27T10:00;CONSULTATION_PRENATAL,CONSULTATION_DEFAULT",
        "CONSULTATION;Maternité;CPON;2026-11-27T10:00;CONSULTATION_POSTNATAL,CONSULTATION_DEFAULT",
        "OUTPATIENT;Cardiologie;CARDIO;2026-11-27T10:00;CONSULTATION_DEFAULT"})
    void theKeysOfAVisit(EncounterType type, String department, String code, LocalDateTime at, String expected) {
        List<PriceListSystemKey> keys = ConsultationTariffContext.keysFor(type, department, code, at);

        assertThat(keys).extracting(Enum::name).containsExactly(expected.split(","));
    }

    @Test
    @DisplayName("the default consultation always closes the list, so a hospital with one tariff is billed as before")
    void theDefaultIsAlwaysTheLastResort() {
        for (EncounterType type : EncounterType.values()) {
            assertThat(ConsultationTariffContext.keysFor(type, "Urgences pédiatriques", "CPN", FRIDAY_MORNING))
                .last().isEqualTo(PriceListSystemKey.CONSULTATION_DEFAULT);
        }
    }

    @Test
    @DisplayName("guard: every CONSULTATION_ key the price list offers is taken by some visit")
    void everyConsultationKeyIsReachable() {
        Set<PriceListSystemKey> reached = EnumSet.noneOf(PriceListSystemKey.class);
        String[] departments = {null, "Urgences", "Pédiatrie", "Gynécologie", "Chirurgie", "Médecine interne",
            "CPN", "CPON"};
        LocalDateTime[] times = {FRIDAY_MORNING, LocalDateTime.of(2026, 11, 27, 23, 0)};
        for (EncounterType type : EncounterType.values()) {
            for (String department : departments) {
                for (LocalDateTime time : times) {
                    reached.addAll(ConsultationTariffContext.keysFor(type, department, null, time));
                }
            }
        }
        for (var role : com.example.hms.enums.JobTitle.values()) {
            var encounter = new com.example.hms.model.Encounter();
            var staff = new com.example.hms.model.Staff();
            staff.setJobTitle(role);
            staff.setSpecialization("CARDIOLOGY");
            encounter.setStaff(staff);
            reached.addAll(ConsultationTariffContext.keysFor(encounter, FRIDAY_MORNING));
        }
        Set<PriceListSystemKey> offered = EnumSet.noneOf(PriceListSystemKey.class);
        for (PriceListSystemKey key : PriceListSystemKey.values()) {
            if (key.name().startsWith("CONSULTATION_")) {
                offered.add(key);
            }
        }
        assertThat(reached).containsExactlyInAnyOrderElementsOf(offered);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "CONSULTATION,MIDWIFE,CPN,CS-CPN",
        "OUTPATIENT,DOCTOR,Consultation prénatale,CS-CPN",
        "CONSULTATION,MIDWIFE,CPON,CS-CPON",
        "CONSULTATION,MIDWIFE,,CS-SF",
        "CONSULTATION,NURSE,,CS-INF",
        "CONSULTATION,PHYSICIAN,,CS-SPE",
        "FOLLOW_UP,MIDWIFE,CPN,CS-CTRL",
        "SURGERY,SURGEON,,CS-CHIR",
        "SURGERY,SURGEON,Douleurs post-partum,CS-CHIR",
        "SURGERY,SURGEON,CPN2,CS-CHIR",
        "SURGERY,SURGEON,CPON,CS-CHIR",
        "EMERGENCY,NURSE,CPN,CS-URG",
        "TELEHEALTH,DOCTOR,,CS-GEN"
    })
    void visitAndClinicianPickGridCode(EncounterType type, com.example.hms.enums.JobTitle role, String reason,
                                       String code) {
        var visit = new com.example.hms.model.Encounter();
        visit.setEncounterType(type);
        var staff = new com.example.hms.model.Staff();
        staff.setJobTitle(role);
        if (role == com.example.hms.enums.JobTitle.PHYSICIAN) staff.setSpecialization("CARDIOLOGY");
        visit.setStaff(staff);
        visit.setDeskChiefComplaint(reason);
        var key = ConsultationTariffContext.keysFor(visit, FRIDAY_MORNING).getFirst();
        assertThat(ConsultationTariffContext.gridCode(key.name())).isEqualTo(code);
    }

    // R113M-01: the spellings a maternity desk actually types name an antenatal or postnatal visit.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = ';', value = {
        "CPN2 — 28 SA;CS-CPN",
        "1ère CPN;CS-CPN",
        "CPN 3;CS-CPN",
        "Suivi de grossesse 30 SA;CS-CPN",
        "Suivi de la grossesse;CS-CPN",
        "Visite prénatale;CS-CPN",
        "CPON2;CS-CPON",
        "2e CPON J7;CS-CPON",
        "Consultation post-natale;CS-CPON",
        "Première consultation prénatale;CS-CPN",
        "Douleurs pelviennes;CS-SF",
        "Fièvre, aucune CPN réalisée;CS-SF",
        "CPN2 non réalisée;CS-SF",
        "CPN 3 pas faite;CS-SF",
        "1ère CPN annulée;CS-SF",
        "CPON manquée;CS-SF",
        "CPN2 : non effectuée;CS-SF",
        "CPN2 (reportée);CS-SF",
        "CPN, patiente n'a pas fait ses examens;CS-CPN",
        "CPN2, n'a pas effectué l'échographie;CS-CPN",
        "CPN2 n'a pas pu être réalisée;CS-SF",
        "CPN2, patiente n'est pas venue;CS-SF",
        "CPN2 n'a pas été réalisée;CS-SF",
        "CPN2 n’a pas été faite;CS-SF",
        "CPN2 n'a pas eu lieu;CS-SF",
        "CPN 2 pas encore faite;CS-SF",
        "CPN2, patiente non venue;CS-SF",
        "CPN2 a été annulée;CS-SF",
        "CPN2 a été réalisée;CS-CPN",
        "CPN2, n'a pas de fièvre;CS-CPN",
        "CPN2, pas;CS-CPN",
        "Suivi de grossesse annulé;CS-SF",
        "Suivi de grossesse reporté;CS-SF",
        "Suivi de grossesse manqué;CS-SF",
        "Suivi de grossesse non réalisé;CS-SF",
        "Suivi de grossesse, manque d'appétit;CS-CPN",
        "CPN2 — non réalisée;CS-SF",
        "CPN2 – annulée;CS-SF",
        "CPN2. Pas faite;CS-SF",
        "CPN2, pas de saignement;CS-CPN",
        "CPN2 non compliquée;CS-CPN",
        "CPN2 manque de fer;CS-CPN",
        "Douleurs post-partum;CS-SF",
        "Pas de suivi de grossesse;CS-SF",
        "Suivi;CS-CTRL"
    })
    void aMaternityDeskReasonNamesTheVisitAtItsStart(String reason, String code) {
        var visit = new com.example.hms.model.Encounter();
        visit.setEncounterType(EncounterType.CONSULTATION);
        var staff = new com.example.hms.model.Staff();
        staff.setJobTitle(com.example.hms.enums.JobTitle.MIDWIFE);
        visit.setStaff(staff);
        visit.setDeskChiefComplaint(reason);
        var key = ConsultationTariffContext.keysFor(visit, FRIDAY_MORNING).getFirst();
        assertThat(ConsultationTariffContext.gridCode(key.name())).as(reason).isEqualTo(code);
    }

    @Test void aBookedVisitTypePrecedesAnUnrelatedDepartmentOrIntakeReason() {
        var visit = new com.example.hms.model.Encounter();
        visit.setEncounterType(EncounterType.CONSULTATION);
        var department = new com.example.hms.model.Department();
        department.setName("Gynécologie");
        visit.setDepartment(department);
        visit.setChiefComplaint("CPON");
        assertThat(ConsultationTariffContext.keysFor(visit, FRIDAY_MORNING, "CS-CPN"))
            .containsExactly(PriceListSystemKey.CONSULTATION_PRENATAL, PriceListSystemKey.CONSULTATION_DEFAULT);
    }

    @Test void everyVisitAndEveryConsultationLinkHasAGridMapping() {
        for (var type : EncounterType.values()) {
            assertThat(ConsultationTariffContext.baseKey(type)).as(type.name()).isNotNull();
        }
        for (var key : PriceListSystemKey.values()) {
            if (key.name().startsWith("CONSULTATION_")) {
                assertThat(ConsultationTariffContext.gridCode(key.name())).as(key.name()).isNotBlank();
            }
        }
    }
}
