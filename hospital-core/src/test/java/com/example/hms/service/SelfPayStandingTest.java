package com.example.hms.service;

import com.example.hms.model.PatientInsurance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** QA R97-01: a patient who pays for their own care is not an insurance problem; a coverage in force still is one. */
class SelfPayStandingTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 12);

    private static PatientInsurance coverage(LocalDate from, LocalDate to, boolean primary) {
        PatientInsurance insurance = new PatientInsurance();
        insurance.setEffectiveDate(from);
        insurance.setExpirationDate(to);
        insurance.setPrimary(primary);
        return insurance;
    }

    @Test
    @DisplayName("no coverage on file: a problem until the patient declares they pay for their own care")
    void anUninsuredPatientIsAProblemUntilDeclared() {
        assertThat(SelfPayStanding.issueOf(List.of(), false, DAY)).isEqualTo(SelfPayStanding.MISSING_INSURANCE);
        assertThat(SelfPayStanding.issueOf(null, false, DAY)).isEqualTo(SelfPayStanding.MISSING_INSURANCE);
        assertThat(SelfPayStanding.issueOf(List.of(), true, DAY)).isNull();
        assertThat(SelfPayStanding.selfPay(List.of(), true, DAY)).isTrue();
        assertThat(SelfPayStanding.selfPay(List.of(), false, DAY)).isFalse();
    }

    @Test
    @DisplayName("a lapsed coverage: a problem until the patient declares they now pay themselves")
    void aLapsedCoverageIsAProblemUntilDeclared() {
        List<PatientInsurance> lapsed = List.of(coverage(DAY.minusYears(1), DAY.minusDays(1), true));

        assertThat(SelfPayStanding.issueOf(lapsed, false, DAY)).isEqualTo(SelfPayStanding.EXPIRED_INSURANCE);
        assertThat(SelfPayStanding.issueOf(lapsed, true, DAY)).isNull();
    }

    @Test
    @DisplayName("a coverage in force wins over a declaration: it is billed, and its own problems are still listed")
    void aCoverageInForceWinsOverTheDeclaration() {
        List<PatientInsurance> one = List.of(coverage(DAY.minusMonths(1), DAY.plusMonths(1), true));
        List<PatientInsurance> two = List.of(coverage(DAY.minusMonths(1), null, false),
            coverage(DAY.minusMonths(2), null, false));

        assertThat(SelfPayStanding.selfPay(one, true, DAY)).isFalse();
        assertThat(SelfPayStanding.issueOf(one, true, DAY)).isNull();
        assertThat(SelfPayStanding.issueOf(two, false, DAY)).isEqualTo(SelfPayStanding.NO_PRIMARY);
        assertThat(SelfPayStanding.issueOf(two, true, DAY)).isEqualTo(SelfPayStanding.NO_PRIMARY);
    }

    @Test
    @DisplayName("a coverage recorded after the declaration replaces it: when it lapses the patient is an expired insurance")
    void aCoverageRecordedAfterTheDeclarationReplacesIt() {
        java.time.LocalDateTime declaredAt = DAY.minusMonths(11).atTime(9, 0);
        PatientInsurance later = coverage(DAY.minusMonths(9), DAY.minusDays(1), true);
        later.setCreatedAt(declaredAt.plusMonths(2));
        PatientInsurance earlier = coverage(DAY.minusYears(3), DAY.minusYears(2), true);
        earlier.setCreatedAt(declaredAt.minusYears(2));

        assertThat(SelfPayStanding.stands(declaredAt, List.of(earlier))).isTrue();
        assertThat(SelfPayStanding.stands(declaredAt, List.of())).isTrue();
        assertThat(SelfPayStanding.stands(null, List.of())).isFalse();
        assertThat(SelfPayStanding.stands(declaredAt, List.of(earlier, later))).isFalse();
        // A renewal edits the old row: its later write replaces the declaration too.
        PatientInsurance renewed = coverage(DAY.minusYears(3), DAY.minusDays(1), true);
        renewed.setCreatedAt(declaredAt.minusYears(2));
        renewed.setUpdatedAt(declaredAt.plusMonths(1));
        assertThat(SelfPayStanding.stands(declaredAt, List.of(renewed))).isFalse();
        assertThat(SelfPayStanding.issueOf(List.of(earlier, later),
            SelfPayStanding.stands(declaredAt, List.of(earlier, later)), DAY)).isEqualTo(SelfPayStanding.EXPIRED_INSURANCE);
    }
}
