package com.example.hms.service.support;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.service.MedicationCourseStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/** QA R108-03 review of #1711: one reading of a course's length, and a bare count of any shape is unitless. */
class TreatmentDurationsTest {

    @ParameterizedTest(name = "{0} lasts {1} days")
    @CsvSource({"7 days,7", "3 jours,3", "2 weeks,14", "2 semaines,14", "1 month,30", "1 mois,30",
        "3 meses,90", "1 year,365", "every 8 hours for 7 days,7", "2 fois par heure pendant 3 jours,3", "3 times an hour for 2 days,2", "quincenal durante 2 meses,60", "continue for 7 days,7", "every 48 hours for 7 days,7", "every other day for 10 days,10", "for 7 days every 8 hours,7", "for 10 days every other day,10", "for 7 days every morning,7", "pendant 7 jours chaque soir,7", "durante 5 días cada mañana,5", "for 7 days every day,7", "twice daily for 1 day,1", "'for 7 days, stop thereafter',7", "for 5 days then stop,5", "'for 7 days, stop sooner if rash develops',7", "'pendant 10 jours, arrêter si éruption cutanée',10", "'durante 5 días, suspender si hay fiebre',5", "'daily for 7 days, stop if symptoms continue',7", "for 7 days (stop if rash develops),7", "'pendant 7 jours, arrêter si les symptômes persistent ou continuent',7", "pendant 10 jours puis arrêter,10", "durante 5 días y luego suspender,5", "durante 5 días y luego suspender el tratamiento,5", "deux fois par jour pendant 1 jour,1", "una vez por semana durante 1 semana,7", "pendant 5 jours toutes les 12 heures,5", "durante 10 días cada 6 horas,10", "1 tablet every other day for 2 weeks,14", "after meals for 7 days,7", "après les repas pendant 5 jours,5", "después de las comidas durante 10 días,10", "1 tablet after each meal for 3 days,3", "continuer pendant 10 jours,10", "continuar durante 2 semanas,14", "poursuivre pendant 5 jours,5",
        "toutes les 6 h pendant 5 jours,5", "cada 12 horas durante 2 semanas,14", "every 2 days for 10 days,10", "tous les jours pendant 10 jours,10", "every day for 7 days,7", "'pendant 7 jours, chaque matin',7", "'for 7 days, every evening',7",
        "2 jours par semaine pendant 3 mois,90", "3 days per week for 2 weeks,14", "3 fois par jour pendant 10 jours,10"})
    @DisplayName("a course's length counts days, weeks, months and years as the portal's UNIT_DAYS does")
    void courseDaysMatchesThePortal(String text, int days) {
        assertThat(TreatmentDurations.courseDays(text)).contains(days);
    }

    @ParameterizedTest
    @ValueSource(strings = {"12 hours", "3", "en continu", "0 days", " ", "1.5 months", "2,5 semaines",
        "every 8 hours", "2 jours par semaine", "3 days per week",
        "10 jours puis arrêt", "5 jours puis réévaluer", "pendant 3 jours puis pendant 7 jours",
        "for 2 weeks then for 1 week", "pendant 3 jours puis 7 jours", "pendant 5 jours, 10 jours si besoin",
        "for 2 days per week over 6 weeks", "pendant 2 jours / semaine en continu", "pendant 5 jours, répéter toutes les 4 semaines",
        "pendant 5 jours, une fois par trimestre", "for 7 days once a quarter", "durante 5 días una vez al semestre", "pendant 5 jours, tous les 2 trimestres", "for 5 days quarterly", "pendant 7 jours, prise trimestrielle", "durante 5 días, trimestral", "for 3 days fortnightly", "for 5 days, after that 1 tablet daily", "for 2 days every 72 hours", "pendant 2 jours toutes les 72 heures", "durante 3 días cada 96 horas", "pendant 5 jours, continuer à demi-dose au long cours", "for 7 days, then continue indefinitely", "for 5 days, ongoing maintenance at half dose", "durante 5 días y continuar de por vida", "pendant 10 jours puis poursuivre jusqu’à nouvel ordre", "pendant 5 jours, semestriel", "for 7 days every 2 quarters", "durante 5 días cada 2 quincenas",
        "pendant 5 jours chaque trimestre", "pendant 5 jours, une fois par saison",
        "pendant 5 jours, toutes les deux semaines", "for 5 days every two weeks", "durante 5 días cada dos meses",
        "pendant 5 jours un mois sur deux", "for 5 days, on alternate weeks", "for 5 days every other month", "for 7 days every other week", "for 5 days, every  other month", "for 3 days every 2 weeks", "3 days every week", "twice daily for 1 month then stop the morning dose", "twice daily for 1 month, stop the morning dose only", "pendant 2 semaines, arrêter le comprimé du matin", "pendant 10 jours puis arrêter la dose du soir", "daily for 7 days, stop if rash develops otherwise continue indefinitely", "pendant 7 jours, arrêter si éruption sinon poursuivre au long cours", "pendant 7 jours (arrêter si éruption) puis poursuivre à vie", "for 7 days (stop if rash) then continue for life", "twice daily for 1 month, once daily thereafter", "pendant 10 jours, une fois par jour par la suite", "durante 7 días, posteriormente una vez al día", "for 5 days and afterwards once a week", "pendant 5 jours, tous les 5 jours",
        "pendant 5 jours en alternance", "durante 5 días, un mes de cada dos",
        "pendant 5 jours consécutifs par mois", "for 7 consecutive days per month", "for 5 days once a month",
        "durante 5 días seguidos por mes", "pendant 5 jours / mois",
        "pendant 5 jours tous les mois", "for 7 days every month", "pendant 3 jours chaque semaine",
        "durante 5 días cada mes", "for 5 days monthly", "pendant 5 jours, cure mensuelle",
        "pendant 5 jours toutes les 4 semaines", "for 7 days, repeat monthly", "pendant 10 jours, cure à renouveler",
        "pendant 2 jours/semaine", "for 3 days / week",
        "pendant 2 jours par semaine sur 6 semaines"})
    @DisplayName("hours, a bare count, wording without a count and zero give no end")
    void noLength(String text) {
        assertThat(TreatmentDurations.courseDays(text)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"3", "2.5", "2,5", ".5", ",5", "1.0000", "1234567", "0.25"})
    @DisplayName("a bare count is unitless whatever its digits, decimals or leading zero")
    void bareCountsOfAnyShape(String text) {
        assertThat(TreatmentDurations.isUnitless(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"3 jours", "en continu", "1.5 days", "."})
    @DisplayName("a count with a unit, or wording, is not a bare count")
    void notBare(String text) {
        assertThat(TreatmentDurations.isUnitless(text)).isFalse();
    }

    @Test
    @DisplayName("a long run of articles after \"after\" is read at once (no exponential backtracking)")
    void noBacktrackingOnArticles() {
        String wording = "pendant 5 jours après " + "de las ".repeat(5000) + "x";
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(1),
            () -> assertThat(TreatmentDurations.courseDays(wording)).isEmpty());
    }

    @Test
    @DisplayName("a pasted non-breaking or narrow space reads as a space: the course ends, a bare count is unitless")
    void unicodeSpaces() {
        assertThat(TreatmentDurations.courseDays("5\u00a0jours")).contains(5);
        assertThat(TreatmentDurations.courseDays("2\u202fsemaines")).contains(14);
        assertThat(TreatmentDurations.courseDays("5\u200bjours")).contains(5);
        assertThat(TreatmentDurations.courseDays("every 8 hours for\u00a07\u00a0days")).contains(7);
        assertThat(TreatmentDurations.isUnitless("\u00a03\u00a0")).isTrue();
        assertThat(TreatmentDurations.isUnitless("\u202f2,5")).isTrue();
    }

    @Test
    @DisplayName("a monthly prescription signed 40 days ago has ended; the same written in weeks too")
    void aMonthlyCourseEnds() {
        Prescription monthly = signed("1 month", 40);
        assertThat(MedicationCourseStatus.endDate(monthly)).isEqualTo(LocalDate.now().minusDays(10));
        assertThat(MedicationCourseStatus.of(monthly, List.of())).isEqualTo(MedicationCourseStatus.COMPLETED);
        assertThat(MedicationCourseStatus.of(signed("1 mois", 10), List.of())).isEqualTo(MedicationCourseStatus.ACTIVE);
        assertThat(MedicationCourseStatus.endDate(signed("2 weeks", 3))).isEqualTo(LocalDate.now().plusDays(11));
        assertThat(Optional.ofNullable(MedicationCourseStatus.endDate(signed("en continu", 3)))).isEmpty();
        // Day ten of an alternating course is still in force; a plain five-day course has ended (review of #1711).
        assertThat(MedicationCourseStatus.of(signed("pendant 5 jours un mois sur deux", 10), List.of()))
            .isEqualTo(MedicationCourseStatus.ACTIVE);
        assertThat(MedicationCourseStatus.of(signed("for 5 days, on alternate weeks", 10), List.of()))
            .isEqualTo(MedicationCourseStatus.ACTIVE);
        assertThat(MedicationCourseStatus.of(signed("pendant 5 jours", 10), List.of()))
            .isEqualTo(MedicationCourseStatus.COMPLETED);
    }

    private static Prescription signed(String duration, int daysAgo) {
        Prescription p = new Prescription();
        p.setStatus(PrescriptionStatus.SIGNED);
        p.setDuration(duration);
        p.setCreatedAt(LocalDateTime.now().minusDays(daysAgo));
        return p;
    }
}
