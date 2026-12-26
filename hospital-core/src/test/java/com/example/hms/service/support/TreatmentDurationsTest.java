package com.example.hms.service.support;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.service.MedicationCourseStatus;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** QA R108-03 review of #1711: one reading of a course's length, and a bare count of any shape is unitless. */
class TreatmentDurationsTest {

    /**
     * One case table for the server and the portal (treatment-duration.spec.ts reads the same file): an end date only
     * for a text of the allowlisted shape, none for anything else (review of #1711).
     */
    private static final Path CASES = Path.of("../hospital-portal/src/app/shared/treatment-duration.cases.json");

    static Stream<Arguments> lasts() throws IOException {
        List<Arguments> out = new ArrayList<>();
        JsonMapper.builder().build().readTree(CASES.toFile()).get("lasts")
            .forEach(c -> out.add(Arguments.of(c.get(0).asString(), c.get(1).asInt())));
        return out.stream();
    }

    static Stream<String> none() throws IOException {
        List<String> out = new ArrayList<>();
        JsonMapper.builder().build().readTree(CASES.toFile()).get("none").forEach(c -> out.add(c.asString()));
        return out.stream();
    }

    @ParameterizedTest(name = "{0} lasts {1} days")
    @MethodSource("lasts")
    @DisplayName("a course's length counts days, weeks, months and years as the portal's UNIT_DAYS does")
    void courseDaysMatchesThePortal(String text, int days) {
        assertThat(TreatmentDurations.courseDays(text)).contains(days);
    }

    @ParameterizedTest
    @MethodSource("none")
    @DisplayName("anything but one length and when to take it gives no end: the medicine stays active")
    void noLength(String text) {
        assertThat(TreatmentDurations.courseDays(text)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"12 hours", "3", "en continu", "0 days", " ", "for 48 hours"})
    @DisplayName("hours, a bare count, wording without a count and zero give no end")
    void noCount(String text) {
        assertThat(TreatmentDurations.courseDays(text)).isEmpty();
    }

    @Test
    @DisplayName("the table holds every wording an earlier review found slipping through")
    void tableKeepsEveryEarlierRound() throws IOException {
        assertThat(none().toList()).contains("for 5 days quarterly", "for 7 days (stop if rash) then continue for life",
            "every 2 days for 10 days", "2 jours par semaine pendant 3 mois", "pendant 3 jours puis 7 jours",
            "for 7 days, stop if rash develops but continue indefinitely if tolerated",
            "for 7 days unless rash develops", "for 7 days if tolerated, then reassess",
            "3 days per week for 2 weeks", "every 48 hours for 2 days");
        assertThat(lasts().map(a -> a.get()[0]).toList())
            .contains("for 7 days", "7 jours", "pendant 7 jours puis arrêter", "for 7 days with meals", "7 days then stop", "7 days with meals then stop",
                "every 8 hours for 7 days", "toutes les 8 h pendant 7 jours", "twice daily for 7 days",
                "3 fois par jour pendant 7 jours",
                // #1711 Low: a times-a-day rhythm is a frequency, not compared with the course length.
                "twice daily for 1 day", "deux fois par jour pendant 1 jour");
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
        assertThat(TreatmentDurations.courseDays("for\u00a07\u00a0days")).contains(7);
        assertThat(TreatmentDurations.courseDays("every 8\u00a0hours for\u00a07\u00a0days")).contains(7);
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

    @ParameterizedTest(name = "{1} from {0} ends {2}")
    @org.junit.jupiter.params.provider.CsvSource({
        "2025-01-31, 1 month, 2025-02-28",
        "2024-01-31, 1 mes, 2024-02-29",
        "2025-12-31, for 2 months, 2026-02-28",
        "2024-02-29, 1 an, 2025-02-28",
        "2025-01-31, 10 jours, 2025-02-10",
        "2025-01-31, 2 semanas, 2025-02-14"
    })
    @DisplayName("review of #1711: a course's end date is on the calendar (a month from 31 January ends in February)")
    void courseEndIsOnTheCalendar(LocalDate start, String text, LocalDate end) {
        assertThat(TreatmentDurations.courseEnd(start, text)).contains(end);
    }

    @Test
    @DisplayName("review of #1711: courseEnd ends exactly the texts courseDays ends")
    void courseEndEndsWhatCourseDaysEnds() {
        LocalDate start = LocalDate.of(2025, 3, 1);
        for (String text : List.of("en continu", "3", "every 2 days for 7 days", "12 hours", "for 5 days quarterly")) {
            assertThat(TreatmentDurations.courseEnd(start, text)).as(text).isEqualTo(
                TreatmentDurations.courseDays(text).map(start::plusDays));
        }
        assertThat(TreatmentDurations.courseEnd(null, "5 days")).isEmpty();
    }
}
