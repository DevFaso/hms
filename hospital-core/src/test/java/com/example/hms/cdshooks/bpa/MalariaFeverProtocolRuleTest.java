package com.example.hms.cdshooks.bpa;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.BpaProtocol;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.repository.BpaProtocolRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MalariaFeverProtocolRuleTest {

    private final BpaProtocolRepository repo = mock(BpaProtocolRepository.class);
    private final MalariaFeverProtocolRule rule = new MalariaFeverProtocolRule(repo);

    private static Patient patient() {
        Patient p = Patient.builder().build();
        p.setId(UUID.randomUUID());
        return p;
    }

    private static PatientVitalSign vitals(double tempC, LocalDateTime when) {
        return PatientVitalSign.builder()
            .temperatureCelsius(tempC)
            .recordedAt(when)
            .build();
    }

    private static PatientProblem problem(String code, String display) {
        return PatientProblem.builder().problemCode(code).problemDisplay(display).build();
    }

    private static Prescription prescription(String name) {
        return Prescription.builder().medicationName(name).build();
    }

    private static BpaProtocol activeProtocol() {
        return BpaProtocol.builder()
            .protocolCode("MALARIA_FEVER")
            .name("Malaria — febrile patient workup")
            .summary("Order rapid diagnostic test...")
            .protocolUrl("https://example.org/who")
            .active(true)
            .build();
    }

    private static BpaRuleContext context(List<PatientVitalSign> vitals,
                                          List<PatientProblem> problems,
                                          List<Prescription> prescriptions) {
        return new BpaRuleContext(patient(), UUID.randomUUID(),
            vitals, problems, prescriptions);
    }

    @Test
    void firesWhenRecentFeverAndNoActiveTreatment() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER"))
            .thenReturn(Optional.of(activeProtocol()));

        BpaRuleContext ctx = context(
            List.of(vitals(39.2, LocalDateTime.now().minusHours(3))),
            List.of(),
            List.of()
        );

        List<CdsCard> cards = rule.evaluate(ctx);
        assertThat(cards).hasSize(1);
        CdsCard card = cards.get(0);
        assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.WARNING);
        assertThat(card.summary()).contains("Malaria");
        assertThat(card.detail()).contains("39.2");
        assertThat(card.links()).hasSize(1);
    }

    @Test
    void doesNotFireBelowFeverThreshold() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER"))
            .thenReturn(Optional.of(activeProtocol()));
        BpaRuleContext ctx = context(
            List.of(vitals(37.4, LocalDateTime.now().minusHours(1))),
            List.of(),
            List.of()
        );
        assertThat(rule.evaluate(ctx)).isEmpty();
    }

    /** WHO: malaria is suspected from a temperature of 37.5 °C (the rule read 38.5 °C and named WHO for it). */
    @Test
    void firesAtTheWhoFeverThresholdOf37_5() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER"))
            .thenReturn(Optional.of(activeProtocol()));
        BpaRuleContext ctx = context(
            List.of(vitals(37.5, LocalDateTime.now().minusHours(1))),
            List.of(),
            List.of()
        );
        assertThat(rule.evaluate(ctx)).hasSize(1);
    }

    @Test
    void doesNotFireWhenFeverIsOlderThan24h() {
        BpaRuleContext ctx = context(
            List.of(vitals(39.5, LocalDateTime.now().minusHours(30))),
            List.of(),
            List.of()
        );
        assertThat(rule.evaluate(ctx)).isEmpty();
    }

    @Test
    void doesNotFireWhenActiveMalariaProblemPresent() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER"))
            .thenReturn(Optional.of(activeProtocol()));

        BpaRuleContext ctx = context(
            List.of(vitals(39.0, LocalDateTime.now().minusHours(2))),
            List.of(problem("B54", "Unspecified malaria")),
            List.of()
        );
        assertThat(rule.evaluate(ctx)).isEmpty();
    }

    @Test
    void doesNotFireWhenActiveAntimalarialPrescriptionPresent() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER"))
            .thenReturn(Optional.of(activeProtocol()));

        BpaRuleContext ctx = context(
            List.of(vitals(39.0, LocalDateTime.now().minusHours(2))),
            List.of(),
            List.of(prescription("Artemether/Lumefantrine 80/480 mg"))
        );
        assertThat(rule.evaluate(ctx)).isEmpty();
    }

    private static Prescription antimalarial(PrescriptionStatus status, int daysAgo, String duration) {
        Prescription order = Prescription.builder().medicationName("Artemether/Lumefantrine 80/480 mg")
            .status(status).duration(duration).build();
        order.setCreatedAt(LocalDateTime.now().minusDays(daysAgo));
        return order;
    }

    @Test
    void anAntimalarialCourseIsTreatmentOnlyWhileItRuns() {
        // QA R117-J-10 (review): "dispensed" is for ever; the course is not.
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.DISPENSED, 1, "3 jours"))))
            .isTrue();
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.DISPENSED, 30, "3 jours"))))
            .isFalse();
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.DISPENSED, 30, null))))
            .isFalse();
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.DISPENSED, 2, null))))
            .isTrue();
    }

    @Test
    void anAntimalarialStillWaitingForItsMedicineCountsOnlyTheDayItWasWritten() {
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.SIGNED, 0, "3 jours"))))
            .isTrue();
        assertThat(rule.hasActiveAntimalarial(List.of(antimalarial(PrescriptionStatus.PENDING_STOCK, 2, "3 jours"))))
            .isFalse();
        // Marked out of stock an hour ago: the row changed, the order is still two days old.
        Prescription backordered = antimalarial(PrescriptionStatus.PENDING_STOCK, 2, "3 jours");
        backordered.setUpdatedAt(LocalDateTime.now().minusHours(1));
        assertThat(rule.hasActiveAntimalarial(List.of(backordered))).isFalse();
    }

    @Test
    void doesNotFireWhenProtocolRowIsAbsent() {
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER")).thenReturn(Optional.empty());
        BpaRuleContext ctx = context(
            List.of(vitals(39.5, LocalDateTime.now().minusHours(1))),
            List.of(),
            List.of()
        );
        assertThat(rule.evaluate(ctx)).isEmpty();
    }

    @Test
    void evaluateReturnsEmptyWhenContextIsNullOrPatientless() {
        assertThat(rule.evaluate(null)).isEmpty();
        BpaRuleContext empty = new BpaRuleContext(null, UUID.randomUUID(),
            List.of(), List.of(), List.of());
        assertThat(rule.evaluate(empty)).isEmpty();
    }

    private static Prescription waiting(PrescriptionStatus status, int signedDaysAgo, String duration) {
        Prescription order = antimalarial(status, signedDaysAgo, duration);
        order.setId(UUID.randomUUID());
        order.setSignedAt(LocalDateTime.now().minusDays(signedDaysAgo));
        return order;
    }

    private static java.util.Map<UUID, BpaRuleContext.OrderSupply> supply(Prescription order,
                                                                         LocalDateTime dispensed,
                                                                         LocalDateTime refillReleased) {
        return java.util.Map.of(order.getId(), new BpaRuleContext.OrderSupply(dispensed, refillReleased));
    }

    @Test
    void aSupplyHistoryThatWasNotReadIsOneWithNoHandOver() {
        // Waiting for its medicine, written three days ago, nothing handed over: no treatment, and no failure.
        Prescription old = waiting(PrescriptionStatus.PENDING_STOCK, 3, "3 jours");
        assertThat(MalariaFeverProtocolRule.isTreatmentNow(old, null)).isFalse();
        assertThat(MalariaFeverProtocolRule.isTreatmentNow(old, BpaRuleContext.OrderSupply.NONE)).isFalse();
        assertThat(rule.hasActiveAntimalarial(List.of(old), null)).isFalse();
        // Written today, it is fresh whatever was read.
        Prescription fresh = waiting(PrescriptionStatus.PENDING_STOCK, 0, "3 jours");
        assertThat(MalariaFeverProtocolRule.isTreatmentNow(fresh, null)).isTrue();
        // An order with no date on record counts as treatment, as before.
        Prescription undated = prescription("Coartem");
        undated.setStatus(PrescriptionStatus.PENDING_STOCK);
        assertThat(MalariaFeverProtocolRule.isTreatmentNow(undated, null)).isTrue();
        assertThat(rule.hasActiveAntimalarial(List.of(undated), null)).isTrue();
    }

    @Test
    void anOrderPartlySuppliedThenWaitingForStockFollowsItsCourseFromTheLastHandOver() {
        // Signed two days ago, part handed over yesterday, the rest out of stock: the patient is taking it.
        Prescription partly = waiting(PrescriptionStatus.PENDING_STOCK, 2, "3 jours");
        LocalDateTime yesterday = LocalDateTime.now().minusDays(1);
        assertThat(rule.hasActiveAntimalarial(List.of(partly), supply(partly, yesterday, null))).isTrue();
        // The same order with nothing ever handed over treats nobody after its first day.
        assertThat(rule.hasActiveAntimalarial(List.of(partly), java.util.Map.of())).isFalse();
        assertThat(rule.hasActiveAntimalarial(List.of(partly))).isFalse();

        // The supplied part was finished long ago: the three days ran from the hand-over, not for ever.
        Prescription old = waiting(PrescriptionStatus.PENDING_STOCK, 30, "3 jours");
        assertThat(rule.hasActiveAntimalarial(List.of(old), supply(old, LocalDateTime.now().minusDays(28), null)))
            .isFalse();
        // A marker on the row (updated an hour ago) does not restart a course that ended.
        old.setUpdatedAt(LocalDateTime.now().minusHours(1));
        assertThat(rule.hasActiveAntimalarial(List.of(old), supply(old, LocalDateTime.now().minusDays(28), null)))
            .isFalse();

        // No stated duration: seven days from the hand-over.
        Prescription unstated = waiting(PrescriptionStatus.PENDING_STOCK, 20, null);
        assertThat(rule.hasActiveAntimalarial(List.of(unstated),
            supply(unstated, LocalDateTime.now().minusDays(3), null))).isTrue();
        assertThat(rule.hasActiveAntimalarial(List.of(unstated),
            supply(unstated, LocalDateTime.now().minusDays(9), null))).isFalse();
    }

    @Test
    void aRefillReleasedOnAnOlderOrderCountsItsFirstDayFromTheRelease() {
        // Signed 40 days ago, its first fill long finished, a refill approved two hours ago: back to SIGNED with
        // its old signing date. The prescriber who has just released it is not asked again.
        Prescription refilled = waiting(PrescriptionStatus.SIGNED, 40, "3 jours");
        LocalDateTime firstFill = LocalDateTime.now().minusDays(39);
        assertThat(rule.hasActiveAntimalarial(List.of(refilled),
            supply(refilled, firstFill, LocalDateTime.now().minusHours(2)))).isTrue();
        // Released two days ago and still not collected: it treats nobody.
        assertThat(rule.hasActiveAntimalarial(List.of(refilled),
            supply(refilled, firstFill, LocalDateTime.now().minusDays(2)))).isFalse();
        // The whole rule: the advisory is held back through the context the engine builds.
        when(repo.findByProtocolCodeAndActiveTrue("MALARIA_FEVER")).thenReturn(Optional.of(activeProtocol()));
        List<PatientVitalSign> fever = List.of(vitals(38.6, LocalDateTime.now().minusHours(1)));
        BpaRuleContext released = new BpaRuleContext(patient(), UUID.randomUUID(), fever, List.of(),
            List.of(refilled), null, List.of(), supply(refilled, firstFill, LocalDateTime.now().minusHours(2)));
        BpaRuleContext notRead = new BpaRuleContext(patient(), UUID.randomUUID(), fever, List.of(),
            List.of(refilled), null, List.of());
        assertThat(rule.evaluate(released)).isEmpty();
        assertThat(rule.evaluate(notRead)).hasSize(1);
    }
}
