package com.example.hms.service.pharmacy;

import com.example.hms.cdshooks.CdsCriticalBlockException;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.cdshooks.rules.CdsRuleEngine;
import com.example.hms.enums.AllergyReviewDecision;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.Prescription;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.prescription.RenewalOrderContextDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PrescriptionService;
import com.example.hms.service.allergy.CurrentAllergyRecheck;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA R117 RT-K: approving a renewal ran none of the checks a prescription runs. What is found now is shown
 * first, and the approval passes only once the same findings are acknowledged.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("The prescribing checks of a renewal's approval (QA R117 RT-K)")
class RenewalSafetyChecksTest {

    private static final String REASON = "Bénéfice supérieur au risque, surveillance clinique prévue";

    @Mock private PrescriptionService prescriptions;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private DispenseRepository dispenseRepository;
    @Mock private CurrentAllergyRecheck allergyRecheck;
    @Mock private CdsRuleEngine cdsRuleEngine;
    @Mock private AuditEventLogService audit;

    @org.mockito.Spy private com.example.hms.cdshooks.CdsCardText text = com.example.hms.cdshooks.CdsCardText.ENGLISH;

    @InjectMocks private RenewalSafetyChecks checks;

    private final UUID requestId = UUID.randomUUID();

    private UUID approver;
    private UUID hospitalId;
    private Patient patient;
    private Prescription order;

    @BeforeEach
    void setUp() {
        approver = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        order = orderOf("Amoxicilline 500 mg", PrescriptionStatus.DISPENSED, LocalDateTime.now().minusDays(40));
        lenient().when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any())).thenReturn(holds());
        lenient().when(allergyRecheck.currentConflict(order)).thenReturn(Optional.empty());
        lenient().when(allergyRecheck.currentAllergies(order)).thenReturn(List.of());
        lenient().when(prescriptionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId))
            .thenReturn(List.of(order));
    }

    private Prescription orderOf(String name, PrescriptionStatus status, LocalDateTime writtenAt) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setPatient(patient);
        rx.setHospital(hospital);
        rx.setMedicationName(name);
        rx.setStatus(status);
        rx.setCreatedAt(writtenAt);
        return rx;
    }

    private static CdsCard card(CdsCard.Indicator indicator, String summary) {
        return new CdsCard(summary, "detail", indicator, new Source("test", null, null), null, null, null,
            UUID.randomUUID().toString());
    }

    private static PrescriptionService.SignatureHolds holds(CdsCard... cards) {
        return new PrescriptionService.SignatureHolds(List.of(cards), PrescriptionService.DoseReview.NOT_NEEDED);
    }

    private static CdsCard flagged(String summary, Boolean reviewRequired, Boolean reasonAtSignature) {
        return new CdsCard(summary, "detail", CdsCard.Indicator.WARNING, new Source("test", null, null), null, null,
            null, UUID.randomUUID().toString(), null, reviewRequired, reasonAtSignature);
    }

    private CdsCriticalBlockException refused(String token, String reason) {
        return catchThrowableOfType(() -> checks.requirePassed(requestId, order, approver, token, reason),
            CdsCriticalBlockException.class);
    }

    @Test
    @DisplayName("nothing found: the approval passes with no token, and nothing is audited")
    void nothingFoundPasses() {
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, null, null)).doesNotThrowAnyException();
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("a warning is shown first, with a token on each card; the approval passes with that token and is audited")
    void aFindingIsShownThenAcknowledged() {
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenAnswer(read -> holds(card(CdsCard.Indicator.WARNING, "Interaction : warfarine")));

        CdsCriticalBlockException first = refused(null, null);
        assertThat(first).isNotNull();
        assertThat(first.getField()).isEqualTo(RenewalSafetyChecks.FIELD);
        assertThat(first.getCards()).hasSize(1);
        String token = first.getCards().get(0).exceptionKey();
        assertThat(token).startsWith(RenewalSafetyChecks.KEY_PREFIX);

        // The engine gives each card a new random id on every read: the token is about what the card says.
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, null)).doesNotThrowAnyException();
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getResourceId()).isEqualTo(order.getId().toString());
        assertThat(event.getValue().getUserId()).isEqualTo(approver);
        assertThat(String.valueOf(event.getValue().getDetails())).doesNotContain("warfarine");
    }

    @Test
    @DisplayName("a token made for other findings, another order or another approver passes nothing: the cards are shown again")
    void aStaleTokenShowsTheCardsAgain() {
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.WARNING, "Interaction : warfarine")));
        String token = refused(null, null).getCards().get(0).exceptionKey();

        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.WARNING, "Interaction : warfarine"),
                card(CdsCard.Indicator.WARNING, "Doublon possible")));
        CdsCriticalBlockException again = refused(token, null);
        assertThat(again).isNotNull();
        assertThat(again.getCards()).hasSize(2);
        assertThat(again.getCards().get(0).exceptionKey()).isNotEqualTo(token);

        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.WARNING, "Interaction : warfarine")));
        assertThat(catchThrowableOfType(() -> checks.requirePassed(requestId, order, UUID.randomUUID(), token, null),
            CdsCriticalBlockException.class)).as("another approver").isNotNull();
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("a critical finding is approved only with a sufficient reason; the audit carries its digest, never its text")
    void aCriticalFindingNeedsAReason() {
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.CRITICAL, "Interaction majeure")));
        String token = refused(null, null).getCards().get(0).exceptionKey();

        CdsCriticalBlockException noReason = refused(token, "ok");
        assertThat(noReason).isNotNull();
        assertThat(noReason.getField()).isEqualTo(RenewalSafetyChecks.REASON_FIELD);

        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, "  " + REASON + " ")).doesNotThrowAnyException();
        assertThat(order.getOverrideReason()).as("the order's reason is the signed one: an approval never writes it").isNull();
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(String.valueOf(event.getValue().getDetails())).contains("\"criticalAlerts\":1")
            .contains("\"refillRequestId\":\"" + requestId + "\"").contains("\"reasonDigest\":\"")
            .doesNotContain("reasonLength").doesNotContain(REASON);
    }

    @Test
    @DisplayName("a hard stop is refused by the signature's own gate: its refusal comes back as it is, whatever is sent")
    void aHardStopIsNeverApproved() {
        CdsCard hardStop = new CdsCard("Dose au-dessus du maximum absolu", "detail", CdsCard.Indicator.CRITICAL,
            new Source("test", null, null), null, null, null, "fixed", Boolean.TRUE);
        CdsCriticalBlockException signaturesRefusal = new CdsCriticalBlockException("refusal of the signature", List.of(hardStop));
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any())).thenThrow(signaturesRefusal);

        assertThat(refused("renewal:anything", REASON)).isSameAs(signaturesRefusal);
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("review of #1814: a WARNING the signature holds for a reason is approved only with a reason, like a critical one")
    void aWarningHeldAtTheSignatureNeedsAReason() {
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(flagged("Paracétamol : plus de 4 g par 24 h", null, Boolean.TRUE)));
        String token = refused(null, null).getCards().get(0).exceptionKey();

        CdsCriticalBlockException noReason = refused(token, null);
        assertThat(noReason).isNotNull();
        assertThat(noReason.getField()).isEqualTo(RenewalSafetyChecks.REASON_FIELD);

        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, REASON)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Rex on #1814: a confirmation answers one renewal request; a later request of the same order, with the same findings, needs its own")
    void aConfirmationIsNotReusedForALaterRequest() {
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.WARNING, "Interaction : warfarine")));
        String first = refused(null, null).getCards().get(0).exceptionKey();
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, first, null)).doesNotThrowAnyException();

        UUID laterRequest = UUID.randomUUID();
        CdsCriticalBlockException again = catchThrowableOfType(
            () -> checks.requirePassed(laterRequest, order, approver, first, null), CdsCriticalBlockException.class);
        assertThat(again).as("the earlier confirmation passes nothing").isNotNull();
        assertThat(again.getField()).isEqualTo(RenewalSafetyChecks.FIELD);
        String second = again.getCards().get(0).exceptionKey();
        assertThat(second).isNotEqualTo(first);
        assertThatCode(() -> checks.requirePassed(laterRequest, order, approver, second, null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Rex on #1814: the signed override reason is untouched by an approval's reason, which the patient's ordonnance never prints")
    void theSignedReasonIsNeverWritten() {
        String signed = "Allergie connue, bénéfice jugé supérieur ; surveillance. ".repeat(18);
        assertThat(signed.length()).as("near the column's limit: an append would have cut it").isGreaterThan(1000);
        order.setOverrideReason(signed);
        order.setAllergiesReviewed(true);
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(holds(card(CdsCard.Indicator.CRITICAL, "Interaction majeure")));
        String token = refused(null, null).getCards().get(0).exceptionKey();

        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, REASON)).doesNotThrowAnyException();

        assertThat(order.getOverrideReason()).isEqualTo(signed);
        assertThat(PrescriptionAllergyNotice.overrideReason(order)).isEqualTo(signed.trim()).doesNotContain(REASON);
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    @DisplayName("review of #1814: a dose under review is approved only once the review is recorded by somebody else, then with a reason")
    void aDoseUnderReviewWaitsForItsReview() {
        CdsCard review = flagged("Dose pédiatrique à revoir", Boolean.TRUE, null);
        for (PrescriptionService.DoseReview open : List.of(PrescriptionService.DoseReview.OPEN,
                PrescriptionService.DoseReview.OPEN_URGENT_ADMITTED, PrescriptionService.DoseReview.RECORDED_BY_RELEASER)) {
            when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
                .thenReturn(new PrescriptionService.SignatureHolds(List.of(review), open));
            CdsCriticalBlockException refusal = refused("renewal:anything", REASON);
            assertThat(refusal).as(open.name()).isNotNull();
            assertThat(refusal.getCards()).as("no token: nothing sent back passes it")
                .extracting(CdsCard::exceptionKey).containsOnlyNulls();
        }

        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(new PrescriptionService.SignatureHolds(List.of(review), PrescriptionService.DoseReview.RECORDED));
        String token = refused(null, null).getCards().get(0).exceptionKey();
        assertThat(refused(token, null).getField()).isEqualTo(RenewalSafetyChecks.REASON_FIELD);
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, REASON)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("round 2 of #1814: the refusal writes the review requirement on the order and is not rolled back, so the reviewer is offered the review; once recorded, the renewal passes")
    void theRefusalLeavesTheReviewOpenToTheReviewer() {
        // Signed when no review was needed: the order carries no requirement, so nobody was offered the review.
        assertThat(order.isPediatricDoseReviewRequired()).isFalse();
        CdsCard review = flagged("Dose pédiatrique à revoir", Boolean.TRUE, null);
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(new PrescriptionService.SignatureHolds(List.of(review), PrescriptionService.DoseReview.OPEN));

        assertThat(refused(null, null))
            .as("the one refusal the approval's transaction commits through")
            .isInstanceOf(com.example.hms.exception.RenewalDoseReviewRequiredException.class);
        assertThat(order.isPediatricDoseReviewRequired()).isTrue();
        verify(prescriptionRepository).save(order);
        // Consequence, wanted: this is the state ControlledSubstanceGuard.requireDispensable holds a fill on
        // (ControlledSubstanceGateTest#dispenseRefusesAnOrderWhoseDoseReviewIsNotRecorded) until the review.
        assertThat(order.getPediatricDoseReviewedAt()).isNull();
        assertThat(order.getPediatricDoseUrgentExceptionAt()).isNull();

        // A pharmacist or another physician records it (PrescriptionService#recordPediatricDoseReview).
        com.example.hms.model.User reviewer = new com.example.hms.model.User();
        reviewer.setId(UUID.randomUUID());
        order.setPediatricDoseReviewedAt(LocalDateTime.now());
        order.setPediatricDoseReviewedBy(reviewer);
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any()))
            .thenReturn(new PrescriptionService.SignatureHolds(List.of(review), PrescriptionService.DoseReview.RECORDED));
        String token = refused(null, null).getCards().get(0).exceptionKey();
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, REASON)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("round 2 of #1814: an approver who recorded the review is told the way out, and that refusal writes nothing")
    void theReviewerWhoWouldAlsoApproveIsRefusedPlainly() {
        CdsCard review = flagged("Dose pédiatrique à revoir", Boolean.TRUE, null);
        when(prescriptions.holdsAtSignatureOfSavedOrder(eq(order), any())).thenReturn(
            new PrescriptionService.SignatureHolds(List.of(review), PrescriptionService.DoseReview.RECORDED_BY_RELEASER));

        CdsCriticalBlockException refusal = refused(null, null);
        assertThat(refusal).isNotInstanceOf(com.example.hms.exception.RenewalDoseReviewRequiredException.class);
        assertThat(refusal.getMessage()).isEqualTo(
            com.example.hms.utility.MessageUtil.resolveOrRaw(RenewalSafetyChecks.MSG_DOSE_REVIEW_OWN));
        verify(prescriptionRepository, never()).save(any());
    }

    @Test
    @DisplayName("the releaser the signature's gates are asked for is the approver")
    void theGatesAreAskedForTheApprover() {
        checks.requirePassed(requestId, order, approver, null, null);
        verify(prescriptions).holdsAtSignatureOfSavedOrder(order, approver);
    }

    private CurrentAllergyRecheck.Conflict conflict(String reviewToken) {
        PatientAllergy allergy = new PatientAllergy();
        allergy.setAllergenDisplay("Pénicilline");
        CurrentAllergyRecheck.Stop stop = new CurrentAllergyRecheck.Stop(
            card(CdsCard.Indicator.CRITICAL, "Allergie documentée : pénicilline"), allergy, "documented", "stop-token");
        return new CurrentAllergyRecheck.Conflict(stop, reviewToken);
    }

    @Test
    @DisplayName("an allergy recorded since, not reviewed on the order, refuses the approval: no token and no reason replaces the review")
    void anUnreviewedAllergyConflictRefusesTheApproval() {
        when(allergyRecheck.currentConflict(order)).thenReturn(Optional.of(conflict("review-now")));

        CdsCriticalBlockException refusal = refused("renewal:anything", REASON);
        assertThat(refusal).isNotNull();
        assertThat(refusal.getField()).isEqualTo(CurrentAllergyRecheck.HOLD_FIELD);
        assertThat(refusal.getReviewState()).isEqualTo("AWAITING_REVIEW");
        assertThat(refusal.getCards()).hasSize(1);

        // Review of #1814: an approver who cannot record that review (a nurse, a midwife) is told who can.
        when(prescriptions.mayReviewAllergyConflict(order, approver)).thenReturn(true);
        assertThat(refused("renewal:anything", REASON).getMessage()).as("the approver may review it themselves")
            .isNotEqualTo(refusal.getMessage());
        verify(prescriptions, org.mockito.Mockito.atLeastOnce()).mayReviewAllergyConflict(order, approver);

        // A review of an earlier state of the conflict answers nothing.
        order.setAllergyReviewDecision(AllergyReviewDecision.CONTINUE);
        order.setAllergyReviewToken("review-before");
        assertThat(refused("renewal:anything", REASON).getReviewState()).isEqualTo("AWAITING_REVIEW");
    }

    @Test
    @DisplayName("a conflict the prescriber reviewed as STOP refuses the approval; reviewed as CONTINUE, its card is among the findings to acknowledge")
    void theReviewOnTheOrderDecides() {
        when(allergyRecheck.currentConflict(order)).thenReturn(Optional.of(conflict("review-now")));
        order.setAllergyReviewToken("review-now");

        order.setAllergyReviewDecision(AllergyReviewDecision.STOP);
        assertThat(refused(null, null).getReviewState()).isEqualTo("STOP");

        order.setAllergyReviewDecision(AllergyReviewDecision.CONTINUE);
        CdsCriticalBlockException shown = refused(null, null);
        assertThat(shown.getField()).isEqualTo(RenewalSafetyChecks.FIELD);
        assertThat(shown.getCards()).extracting(CdsCard::summary).containsExactly("Allergie documentée : pénicilline");
        String token = shown.getCards().get(0).exceptionKey();
        assertThat(refused(token, null).getField()).as("the allergy card is critical").isEqualTo(RenewalSafetyChecks.REASON_FIELD);
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, token, REASON)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("another running order of the same medicine is counted and shown, however long ago it was written; one that is over, another medicine and the order itself are not")
    void otherRunningOrdersOfTheSameMedicine() {
        Prescription sameWeeksAgo = orderOf("AMOXICILLINE", PrescriptionStatus.SIGNED, LocalDateTime.now().minusDays(60));
        Prescription draft = orderOf("Amoxicilline 500 mg gélule", PrescriptionStatus.DRAFT, LocalDateTime.now().minusDays(1));
        Prescription cancelled = orderOf("Amoxicilline 500 mg", PrescriptionStatus.CANCELLED, LocalDateTime.now().minusDays(2));
        Prescription other = orderOf("Paracétamol 1 g", PrescriptionStatus.SIGNED, LocalDateTime.now().minusDays(2));
        Prescription longOver = orderOf("Amoxicilline 500 mg", PrescriptionStatus.DISPENSED, LocalDateTime.now().minusDays(200));
        longOver.setUpdatedAt(LocalDateTime.now().minusDays(200));
        longOver.setDuration("7 jours");
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId))
            .thenReturn(List.of(order, sameWeeksAgo, draft, cancelled, other, longOver));

        assertThat(checks.otherRunningOrders(order)).containsExactly(sameWeeksAgo, draft);

        CdsCriticalBlockException shown = refused(null, null);
        assertThat(shown).isNotNull();
        assertThat(shown.getCards()).hasSize(1);
        assertThat(shown.getCards().get(0).indicator()).isEqualTo(CdsCard.Indicator.WARNING);
        assertThatCode(() -> checks.requirePassed(requestId, order, approver, shown.getCards().get(0).exceptionKey(), null))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the order shown to the prescriber: as written, when it was signed, its last hand-over (never a fill only prepared) and the count of its namesakes")
    void theOrderContext() {
        order.setDosage("500 mg");
        order.setFrequency("3 fois par jour");
        order.setDuration("7 jours");
        order.setQuantity(new java.math.BigDecimal("21"));
        order.setQuantityUnit("gélules");
        order.setSignedAt(LocalDateTime.of(2026, 11, 2, 9, 30));
        Dispense prepared = new Dispense();
        prepared.setStatus(DispenseStatus.PENDING);
        prepared.setDispensedAt(LocalDateTime.of(2026, 12, 20, 8, 0));
        Dispense handedOver = new Dispense();
        handedOver.setStatus(DispenseStatus.COMPLETED);
        handedOver.setDispensedAt(LocalDateTime.of(2026, 11, 3, 10, 0));
        when(dispenseRepository.findByPrescription_IdInAndStatusNotOrderByDispensedAtDesc(
            List.of(order.getId()), DispenseStatus.CANCELLED)).thenReturn(List.of(prepared, handedOver));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId))
            .thenReturn(List.of(order, orderOf("Amoxicilline", PrescriptionStatus.SIGNED, LocalDateTime.now())));

        RenewalOrderContextDTO context = checks.contextOf(order);

        assertThat(context.getDosage()).isEqualTo("500 mg");
        assertThat(context.getFrequency()).isEqualTo("3 fois par jour");
        assertThat(context.getDuration()).isEqualTo("7 jours");
        assertThat(context.getQuantity()).isEqualByComparingTo("21");
        assertThat(context.getPrescribedAt()).isEqualTo(LocalDateTime.of(2026, 11, 2, 9, 30));
        assertThat(context.getLastDispensedAt()).isEqualTo(LocalDateTime.of(2026, 11, 3, 10, 0));
        assertThat(context.getOtherActiveOrders()).isEqualTo(1);
    }

    @Test
    @DisplayName("review of #1814: in one list a patient's orders are read once, however many of their requests it holds")
    void aListReadsAPatientsOrdersOnce() {
        Prescription second = orderOf("Amoxicilline", PrescriptionStatus.SIGNED, LocalDateTime.now());
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId))
            .thenReturn(List.of(order, second));
        java.util.Map<String, List<Prescription>> memo = new java.util.HashMap<>();

        assertThat(checks.contextOf(order, memo).getOtherActiveOrders()).isEqualTo(1);
        assertThat(checks.contextOf(second, memo).getOtherActiveOrders()).as("the first is dispensed: not running").isZero();
        verify(prescriptionRepository, org.mockito.Mockito.times(1)).findByPatient_IdAndHospital_Id(patient.getId(), hospitalId);
    }
}
