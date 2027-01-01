package com.example.hms.service;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.QueueClaimExitActor;
import com.example.hms.enums.QueueClaimReleaseReason;
import com.example.hms.enums.ReadyCancelReason;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.service.pharmacy.PreparedFillVoider;
import com.example.hms.service.pharmacy.PrescriptionQueueClaimService;
import com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D757: a discharge ends the stay's ward orders, never a take-home one. */
@ExtendWith(MockitoExtension.class)
class StayOrderDiscontinuationTest {

    private static final LocalDateTime ADMITTED = LocalDateTime.of(2026, 10, 24, 10, 0);

    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private PreparedFillVoider preparedFills;
    @Mock private PrescriptionQueueClaimService queueClaims;
    @Mock private WithdrawnOrderPartnerHandler withdrawnOrders;
    @Mock private MessageSource messageSource;
    @Mock private EndedStayOrderGuard endedStayOrders;
    @Mock private com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository routingDecisions;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;

    @InjectMocks private StayOrderDiscontinuation service;

    private Admission stay;
    private Encounter stayEncounter;
    private final UUID actor = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Hospital hospital = Hospital.builder().build();
        hospital.setId(UUID.randomUUID());
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setPatient(patient);
        stay.setHospital(hospital);
        stay.setAdmissionDateTime(ADMITTED);
        stayEncounter = encounter(EncounterType.INPATIENT, stay.getId());
    }

    private static Encounter encounter(EncounterType type, UUID admissionId) {
        Encounter e = new Encounter();
        e.setId(UUID.randomUUID());
        e.setEncounterType(type);
        e.setAdmissionId(admissionId);
        e.setStatus(EncounterStatus.IN_PROGRESS);
        return e;
    }

    private static Prescription order(String name, Encounter on, PrescriptionStatus status, LocalDateTime written) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName(name);
        rx.setEncounter(on);
        rx.setStatus(status);
        rx.setCreatedAt(written);
        return rx;
    }

    @Test
    void d757_theWardOrdersOfTheStayAreDiscontinuedAtDischarge() {
        // The QA scenario: Paracétamol 1 g q6h and Ceftriaxone 1 g IV q24h,
        // signed on the stay, one already partly filled by the pharmacy.
        Prescription paracetamol = order("Paracétamol", stayEncounter, PrescriptionStatus.SIGNED, ADMITTED.plusHours(1));
        Prescription ceftriaxone = order("Ceftriaxone", stayEncounter, PrescriptionStatus.PARTIALLY_FILLED, ADMITTED.plusHours(1));
        // Paths re-verified: a take-home order, a fully dispensed order, an
        // order of an earlier outpatient visit and an order of another stay.
        Prescription takeHome = order("Amoxicilline", stayEncounter, PrescriptionStatus.SIGNED, ADMITTED.plusDays(2));
        takeHome.setTakeHome(true);
        Prescription dispensed = order("Métronidazole", stayEncounter, PrescriptionStatus.DISPENSED, ADMITTED.plusHours(2));
        Encounter visit = encounter(EncounterType.CONSULTATION, null);
        Prescription outpatient = order("Fer", visit, PrescriptionStatus.SIGNED, ADMITTED.minusDays(10));
        Prescription otherStay = order("Insuline", encounter(EncounterType.INPATIENT, UUID.randomUUID()),
            PrescriptionStatus.SIGNED, ADMITTED.plusHours(3));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(stay.getPatient().getId(), stay.getHospital().getId()))
            .thenReturn(List.of(paracetamol, ceftriaxone, takeHome, dispensed, outpatient, otherStay));
        when(messageSource.getMessage(eq("prescription.discontinuedAtDischarge"), isNull(), anyString(), any()))
            .thenReturn("Arrêtée à la sortie");

        List<Prescription> ended = service.discontinueStayOrders(stay, actor);

        assertThat(ended).containsExactly(paracetamol, ceftriaxone);
        assertThat(paracetamol.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(ceftriaxone.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(paracetamol.getWithdrawalReason()).isEqualTo("Arrêtée à la sortie");
        assertThat(takeHome.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        assertThat(dispensed.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        assertThat(outpatient.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        assertThat(otherStay.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        // As a prescriber's withdrawal: the prepared fill, the claim, the partners.
        verify(preparedFills).voidPreparedFill(ceftriaxone, ReadyCancelReason.PRESCRIPTION_WITHDRAWN);
        verify(queueClaims).releaseOnExit(paracetamol, QueueClaimReleaseReason.WITHDRAWN, actor, QueueClaimExitActor.OTHER);
        verify(withdrawnOrders).withdrawPartnerOffers(paracetamol);
        verify(preparedFills, never()).voidPreparedFill(eq(takeHome), any());
        verify(prescriptionRepository).saveAll(List.of(paracetamol, ceftriaxone));
    }

    @Test
    void d757_theEmergencyOrdersCarriedOntoTheWardEndWithTheStayToo() {
        // The emergency visit closed with the admission (D712), its orders
        // carried on to the ward MAR (D702): they end with the stay as well.
        Encounter ed = encounter(EncounterType.EMERGENCY, null);
        ed.setStatus(EncounterStatus.COMPLETED);
        ed.setCheckoutTimestamp(ADMITTED);
        Prescription edOrder = order("Ceftriaxone", ed, PrescriptionStatus.SIGNED, ADMITTED.minusHours(2));
        // An emergency visit checked out days before the stay keeps its take-home course.
        Encounter oldEd = encounter(EncounterType.EMERGENCY, null);
        oldEd.setStatus(EncounterStatus.COMPLETED);
        oldEd.setCheckoutTimestamp(ADMITTED.minusDays(3));
        Prescription oldEdOrder = order("Ibuprofène", oldEd, PrescriptionStatus.SIGNED, ADMITTED.minusDays(3));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(any(), any()))
            .thenReturn(List.of(edOrder, oldEdOrder));
        when(messageSource.getMessage(anyString(), isNull(), anyString(), any())).thenReturn("x");

        assertThat(service.discontinueStayOrders(stay, actor)).containsExactly(edOrder);
        assertThat(oldEdOrder.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
    }

    /**
     * #953 review, round 3: a partner refused the order (PARTNER_REJECTED, its
     * decision REJECTED): it is back in the in-house work queue with no offer
     * left that could ever end it. The discharge skipped it, so it stayed
     * there with every action refused. An order a partner still holds ends
     * too, its offer withdrawn and the partner told, as a prescriber's
     * withdrawal. A partner-dispensed one is finished and left alone.
     */
    @Test
    void d792_partnerStatusOrdersOfTheStayAreDiscontinuedAtDischargeToo() {
        Prescription refused = order("Morphine", stayEncounter, PrescriptionStatus.PARTNER_REJECTED, ADMITTED.plusHours(1));
        Prescription offered = order("Ceftriaxone", stayEncounter, PrescriptionStatus.SENT_TO_PARTNER, ADMITTED.plusHours(1));
        Prescription accepted = order("Paracétamol", stayEncounter, PrescriptionStatus.PARTNER_ACCEPTED, ADMITTED.plusHours(1));
        Prescription partnerDispensed = order("Fer", stayEncounter, PrescriptionStatus.PARTNER_DISPENSED, ADMITTED.plusHours(1));
        Prescription refusedTakeHome = order("Amoxicilline", stayEncounter, PrescriptionStatus.PARTNER_REJECTED, ADMITTED.plusHours(2));
        refusedTakeHome.setTakeHome(true);
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(any(), any()))
            .thenReturn(List.of(refused, offered, accepted, partnerDispensed, refusedTakeHome));
        when(messageSource.getMessage(anyString(), isNull(), anyString(), any())).thenReturn("Arrêtée à la sortie");
        // Refused by the partner, then back-ordered in house: nothing is owed on a stopped order.
        com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                .status(com.example.hms.enums.RoutingDecisionStatus.PENDING).build();
        when(routingDecisions.findByPrescriptionIdOrderByDecidedAtDesc(refused.getId())).thenReturn(List.of(backOrder));

        List<Prescription> ended = service.discontinueStayOrders(stay, actor);

        assertThat(ended).containsExactly(refused, offered, accepted);
        assertThat(backOrder.getStatus()).isEqualTo(com.example.hms.enums.RoutingDecisionStatus.CANCELLED);
        verify(routingDecisions).save(backOrder);
        assertThat(refused.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(refused.getWithdrawalReason()).isEqualTo("Arrêtée à la sortie");
        assertThat(offered.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(accepted.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(partnerDispensed.getStatus()).isEqualTo(PrescriptionStatus.PARTNER_DISPENSED);
        assertThat(refusedTakeHome.getStatus()).isEqualTo(PrescriptionStatus.PARTNER_REJECTED);
        verify(withdrawnOrders).withdrawPartnerOffers(offered);
        verify(withdrawnOrders).withdrawPartnerOffers(accepted);
        verify(queueClaims).releaseOnExit(refused, QueueClaimReleaseReason.WITHDRAWN, actor, QueueClaimExitActor.OTHER);
        verify(prescriptionRepository).saveAll(List.of(refused, offered, accepted));
    }

    /** Review of #1955 (QA r129 A-01): an unsigned order stopped with its stay leaves no "to sign" task behind. */
    @Test
    void anUnsignedOrderEndedWithTheStayLosesItsSigningTask() {
        UnsignedPrescriptionFollowUp followUp = org.mockito.Mockito.mock(UnsignedPrescriptionFollowUp.class);
        service.setUnsignedFollowUp(followUp);
        Prescription unsigned = order("Paracétamol", stayEncounter, PrescriptionStatus.PENDING_SIGNATURE,
            ADMITTED.plusHours(1));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(stay.getPatient().getId(), stay.getHospital().getId()))
            .thenReturn(List.of(unsigned));
        when(messageSource.getMessage(eq("prescription.discontinuedAtDischarge"), isNull(), anyString(), any()))
            .thenReturn("Arrêtée à la sortie");

        assertThat(service.discontinueStayOrders(stay, actor)).containsExactly(unsigned);

        assertThat(unsigned.getId()).isNotNull();
        verify(followUp).settled(unsigned.getId());
    }

    @Test
    void anIncompleteStayEndsNothing() {
        stay.setPatient(null);
        assertThat(service.discontinueStayOrders(stay, actor)).isEmpty();
        verify(prescriptionRepository, never()).findByPatient_IdAndHospital_Id(any(), any());
    }

    // ── QA D792 (#953 review, round 2): an ended-stay order ends once its hold goes ──

    private Prescription heldOrder(PrescriptionStatus status) {
        Prescription rx = order("Morphine", stayEncounter, status, ADMITTED.plusHours(1));
        rx.setHospital(stay.getHospital());
        rx.setPatient(stay.getPatient());
        return rx;
    }

    @Test
    void d792_anEndedStayOrderWithNoHoldLeftIsDiscontinuedWithItsBackOrderAndAnAuditRow() {
        Prescription rx = heldOrder(PrescriptionStatus.PENDING_STOCK);
        when(endedStayOrders.endedWithAStay(rx)).thenReturn(true);
        when(messageSource.getMessage(eq("prescription.discontinuedAtDischarge"), isNull(), anyString(), any()))
            .thenReturn("Arrêtée à la sortie");
        com.example.hms.model.pharmacy.PrescriptionRoutingDecision backOrder =
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                .routingType(com.example.hms.enums.RoutingType.BACKORDER)
                .status(com.example.hms.enums.RoutingDecisionStatus.PENDING).build();
        com.example.hms.model.pharmacy.PrescriptionRoutingDecision printed =
            com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                .routingType(com.example.hms.enums.RoutingType.PRINT)
                .status(com.example.hms.enums.RoutingDecisionStatus.COMPLETED).build();
        when(routingDecisions.findByPrescriptionIdOrderByDecidedAtDesc(rx.getId())).thenReturn(List.of(backOrder, printed));

        assertThat(service.discontinueIfStayEnded(rx, actor, "prepared fill cancelled")).isTrue();

        assertThat(rx.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        assertThat(rx.getWithdrawalReason()).isEqualTo("Arrêtée à la sortie");
        assertThat(backOrder.getStatus()).isEqualTo(com.example.hms.enums.RoutingDecisionStatus.CANCELLED);
        assertThat(printed.getStatus()).isEqualTo(com.example.hms.enums.RoutingDecisionStatus.COMPLETED);
        verify(withdrawnOrders).withdrawPartnerOffers(rx);
        verify(queueClaims).releaseOnExit(rx, QueueClaimReleaseReason.WITHDRAWN, actor, QueueClaimExitActor.OTHER);
        verify(prescriptionRepository).save(rx);
        // It never voids a fill itself: a fill still waiting is a hold.
        verify(preparedFills, never()).voidPreparedFill(any(), any());
        verify(auditEventLogService).logEvent(org.mockito.ArgumentMatchers.argThat(e ->
            e.getEventType() == com.example.hms.enums.AuditEventType.PRESCRIPTION_DISCONTINUED
                && rx.getId().toString().equals(e.getResourceId())
                && actor.equals(e.getUserId())
                && String.valueOf(e.getDetails()).contains("PENDING_STOCK")
                && !String.valueOf(e.getEventDescription()).contains("Morphine")
                && !String.valueOf(e.getDetails()).contains("Morphine")));
    }

    @Test
    void d792_anOrderRefusedByItsPartnerAfterTheStayEndedIsDiscontinuedToo() {
        Prescription rx = heldOrder(PrescriptionStatus.SENT_TO_PARTNER);
        when(endedStayOrders.endedWithAStay(rx)).thenReturn(true);
        when(messageSource.getMessage(anyString(), isNull(), anyString(), any())).thenReturn("x");

        assertThat(service.discontinueIfStayEnded(rx, null, "Partner timeout")).isTrue();
        assertThat(rx.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
    }

    @Test
    void d792_aFillStillWaitingAtTheCounterKeepsTheOrderAsItIs() {
        Prescription rx = heldOrder(PrescriptionStatus.SIGNED);
        when(endedStayOrders.endedWithAStay(rx)).thenReturn(true);
        when(dispenseRepository.existsByPrescription_IdAndStatus(rx.getId(), com.example.hms.enums.DispenseStatus.PENDING))
            .thenReturn(true);

        assertThat(service.discontinueIfStayEnded(rx, actor, "Partner no-show")).isFalse();

        assertThat(rx.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        verify(prescriptionRepository, never()).save(any());
        verify(withdrawnOrders, never()).withdrawPartnerOffers(any());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void d792_pathsReverified_aLiveStayOrderOrAFinishedOneIsLeftAlone() {
        Prescription live = heldOrder(PrescriptionStatus.SIGNED);
        when(endedStayOrders.endedWithAStay(live)).thenReturn(false);
        Prescription dispensed = heldOrder(PrescriptionStatus.DISPENSED);
        Prescription partnerDispensed = heldOrder(PrescriptionStatus.PARTNER_DISPENSED);

        assertThat(service.discontinueIfStayEnded(live, actor, "t")).isFalse();
        assertThat(service.discontinueIfStayEnded(dispensed, actor, "t")).isFalse();
        assertThat(service.discontinueIfStayEnded(partnerDispensed, actor, "t")).isFalse();
        assertThat(service.discontinueIfStayEnded(null, actor, "t")).isFalse();

        assertThat(live.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        assertThat(dispensed.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
        verify(endedStayOrders, never()).endedWithAStay(dispensed);
        verify(prescriptionRepository, never()).save(any());
    }

    /**
     * QA D1393: a cancelled stay ends the orders filed on its own encounter, with
     * the cancel's reason. Paths re-verified: a take-home order, a dispensed
     * one, an outpatient one, another stay's, and an emergency order the
     * discharge rule would carry over (the stay never happened, so it stays the
     * department's).
     */
    @Test
    void d1393_aCancelledStayEndsOnlyTheOrdersFiledOnItsOwnEncounter() {
        when(messageSource.getMessage(eq("prescription.discontinuedStayCancelled"), any(), any(), any()))
            .thenReturn("cancelled stay");
        Prescription signed = order("Paracétamol", stayEncounter, PrescriptionStatus.SIGNED, ADMITTED.plusHours(1));
        Prescription partly = order("Ceftriaxone", stayEncounter, PrescriptionStatus.PARTIALLY_FILLED, ADMITTED.plusHours(1));
        Prescription takeHome = order("Amoxicilline", stayEncounter, PrescriptionStatus.SIGNED, ADMITTED.plusHours(2));
        takeHome.setTakeHome(true);
        Prescription dispensed = order("Métronidazole", stayEncounter, PrescriptionStatus.DISPENSED, ADMITTED.plusHours(2));
        Prescription outpatient = order("Fer", encounter(EncounterType.CONSULTATION, null), PrescriptionStatus.SIGNED, ADMITTED.plusHours(3));
        Prescription otherStay = order("Insuline", encounter(EncounterType.INPATIENT, UUID.randomUUID()),
            PrescriptionStatus.SIGNED, ADMITTED.plusHours(3));
        Prescription emergency = order("Morphine", encounter(EncounterType.EMERGENCY, null), PrescriptionStatus.SIGNED, ADMITTED.minusHours(1));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(stay.getPatient().getId(), stay.getHospital().getId()))
            .thenReturn(List.of(signed, partly, takeHome, dispensed, outpatient, otherStay, emergency));

        List<Prescription> ended = service.discontinueOrdersOfCancelledStay(stay, actor);

        org.assertj.core.api.Assertions.assertThat(ended).containsExactly(signed, partly);
        org.assertj.core.api.Assertions.assertThat(signed.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
        org.assertj.core.api.Assertions.assertThat(signed.getWithdrawalReason()).isEqualTo("cancelled stay");
        org.mockito.Mockito.verify(preparedFills).voidPreparedFill(signed, com.example.hms.enums.ReadyCancelReason.PRESCRIPTION_WITHDRAWN);
        org.mockito.Mockito.verify(withdrawnOrders).withdrawPartnerOffers(partly);
        org.assertj.core.api.Assertions.assertThat(List.of(takeHome, outpatient, otherStay, emergency))
            .allSatisfy(rx -> org.assertj.core.api.Assertions.assertThat(rx.getStatus()).isEqualTo(PrescriptionStatus.SIGNED));
        org.assertj.core.api.Assertions.assertThat(dispensed.getStatus()).isEqualTo(PrescriptionStatus.DISPENSED);
    }
}
