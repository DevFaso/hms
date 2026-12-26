package com.example.hms.service.integration;

import com.example.hms.utility.Hl7FieldBounds;
import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ActorType;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabSpecimen;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabSpecimenRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.integration.impl.MllpInboundLabServiceImpl;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedObservation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MllpInboundLabServiceImplTest {

    @Mock private LabSpecimenRepository specimenRepository;
    @Mock private LabResultRepository labResultRepository;
    // The order's status is written by a compare-and-set statement now, on
    // every path including this one.
    @Mock private com.example.hms.repository.LabOrderRepository labOrderRepository;
    @Mock private IntegrationMessageRecorder messageRecorder;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.service.CriticalValueNotificationService criticalValueNotificationService;
    /** Review of #975: the HL7 auto-release announces through the service's one choke point. */
    @Mock private com.example.hms.service.LabResultService labResultService;
    // The real unit-matching rule, not a stub: the auto-release gate asks it.
    @org.mockito.Spy private com.example.hms.mapper.LabResultMapper labResultMapper =
        new com.example.hms.mapper.LabResultMapper();

    /** r63 D2304: the QC release gate; a mock answers "not blocked". */
    @Mock private com.example.hms.service.LabQcReleaseGate qcReleaseGate;

    @InjectMocks private MllpInboundLabServiceImpl service;

    private Hospital hospital;
    private LabOrder labOrder;
    private LabSpecimen specimen;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());

        labOrder = new LabOrder();
        labOrder.setId(UUID.randomUUID());
        labOrder.setHospital(hospital);

        specimen = new LabSpecimen();
        specimen.setId(UUID.randomUUID());
        specimen.setLabOrder(labOrder);

        // The order's status is written by a compare-and-set statement, never
        // through the entity: these stubs stand in for the row, so the
        // assertions below still read the status off labOrder.
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(labOrder.getId()))
            .thenAnswer(inv -> labOrder.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.updateStatusFrom(
                org.mockito.ArgumentMatchers.eq(labOrder.getId()),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
            .thenAnswer(inv -> {
                labOrder.setStatus(inv.getArgument(2));
                return 1;
            });
    }

    private ParsedObservation observation(String placer, String value) {
        return observation(placer, value, "1", "GLU", "N");
    }

    private ParsedObservation observation(String placer, String value, String setId,
                                          String testCode, String abnormalFlag) {
        return observation(placer, value, setId, testCode, abnormalFlag, "F");
    }

    private ParsedObservation observation(String placer, String value, String setId,
                                          String testCode, String abnormalFlag, String resultStatus) {
        return new ParsedObservation(
            "patient-mrn", placer, "filler-1", setId, testCode, value, "mmol/L",
            "3.9-6.1", abnormalFlag, LocalDateTime.of(2026, 4, 29, 8, 30), resultStatus);
    }

    @Test
    @DisplayName("ACCEPTED — persists LabResult with actorType=SYSTEM, MLLP actorLabel, and composite source key")
    void acceptedHappyPath() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "ROCHE_COBAS", "LAB_A", "MSG-CTRL-1"))
            .thenReturn(java.util.List.of());
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "ROCHE_COBAS", "LAB_A",
            "MSG-CTRL-1", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        LabResult saved = captor.getValue();
        assertThat(saved.getLabOrder()).isSameAs(labOrder);
        assertThat(saved.getAssignment()).isNull();
        assertThat(saved.getActorType()).isEqualTo(ActorType.SYSTEM);
        assertThat(saved.getActorLabel()).isEqualTo("MLLP:ROCHE_COBAS/LAB_A");
        assertThat(saved.getResultValue()).isEqualTo("5.4");
        assertThat(saved.getResultUnit()).isEqualTo("mmol/L");
        assertThat(saved.getSourceSendingApplication()).isEqualTo("ROCHE_COBAS");
        assertThat(saved.getSourceSendingFacility()).isEqualTo("LAB_A");
        assertThat(saved.getSourceMessageControlId()).isEqualTo("MSG-CTRL-1");
        assertThat(saved.getSourceObservationSetId()).isEqualTo("1");
        assertThat(saved.getTestCode()).isEqualTo("GLU");
        assertThat(saved.getReferenceRange()).isEqualTo("3.9-6.1");

        verify(messageRecorder).recordMessage(
            eq("MLLP:ROCHE_COBAS/LAB_A"), isNull(),
            eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            eq("MSH|...\r"), eq(IntegrationMessageStatus.RECEIVED), isNull(), any());

        ArgumentCaptor<AuditEventRequestDTO> auditCaptor =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        assertThat(auditCaptor.getValue().getEventType()).isEqualTo(AuditEventType.LAB_RESULT_INGESTED);
        assertThat(auditCaptor.getValue().getEntityType()).isEqualTo("LabResult");
    }

    @Test
    @DisplayName("ACCEPTED but no re-insert — same (sender, MSH-10) arrives twice (analyzer retransmit)")
    void replayShortCircuits() {
        LabResult existing = LabResult.builder().labOrder(LabOrder.builder().hospital(hospital).build()).build();
        existing.setId(UUID.randomUUID());
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "APP", "FAC", "MSG-REPLAY"))
            .thenReturn(java.util.List.of(existing));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            "MSG-REPLAY", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(labResultRepository, never()).save(any());
        verify(specimenRepository, never()).findByAccessionNumber(any());
        verify(messageRecorder).recordMessage(
            any(), any(), eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            any(), eq(IntegrationMessageStatus.REPLAYED), isNull(), eq("lab-result:" + existing.getId()));
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("ABC and ABC+BEL are two messages: a control character is not trimmed into a replay")
    void aTrailingControlCharacterIsNotAReplay() {
        String bel = String.valueOf((char) 7);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "APP", "FAC", "ABC" + bel))
            .thenReturn(java.util.List.of());
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", "ABC" + bel, "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        // Looked up (and stored) under its exact id, so a stored ABC does not
        // swallow it; trim() used to look up ABC and acknowledge it unstored.
        verify(labResultRepository, never())
            .findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId("APP", "FAC", "ABC");
        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getSourceMessageControlId()).isEqualTo("ABC" + bel);
    }

    @Test
    @DisplayName("A space-padded retry of a stored message, in another casing, is still its replay")
    void aPaddedDifferentlyCasedRetryIsStillAReplay() {
        LabResult existing = LabResult.builder().labOrder(LabOrder.builder().hospital(hospital).build()).build();
        existing.setId(UUID.randomUUID());
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "APP", "FAC", "MSG-REPLAY"))
            .thenReturn(java.util.List.of(existing));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, " app ", "Fac",
            "  MSG-REPLAY  ", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(labResultRepository, never()).save(any());
    }

    @Test
    @DisplayName("The stored sender pair is the allowlist's form, so one sender is one replay key in any casing")
    void theStoredSenderPairIsUpperCased() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "roche_cobas", "lab_a",
            "MSG-9", "MSH|...\r");

        verify(labResultRepository)
            .findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "ROCHE_COBAS", "LAB_A", "MSG-9");
        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getSourceSendingApplication()).isEqualTo("ROCHE_COBAS");
        assertThat(saved.getValue().getSourceSendingFacility()).isEqualTo("LAB_A");
    }

    @Test
    @DisplayName("Two different analyzers reusing the same MSH-10 do NOT collapse")
    void differentSendersWithSameControlIdDoNotCollapse() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        // The lookup keyed on (MINDRAY, LAB_A, COMMON-ID) returns empty —
        // a previously-saved row with the same MSH-10 from (SYSMEX, LAB_B,
        // COMMON-ID) is in a different composite-key bucket and must not
        // be returned. The service treats this as a fresh write.
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "MINDRAY", "LAB_A", "COMMON-ID"))
            .thenReturn(java.util.List.of());

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.7")), hospital, "MINDRAY", "LAB_A",
            "COMMON-ID", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(labResultRepository).save(any(LabResult.class));
    }

    @Test
    @DisplayName("REJECTED_NOT_FOUND — accession number does not match any specimen")
    void rejectedWhenAccessionUnknown() {
        when(specimenRepository.findByAccessionNumber("ACC-MISSING")).thenReturn(Optional.empty());

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-MISSING", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-2", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), any());
    }

    @Test
    @DisplayName("ACCEPTED — B1: the sender is the laboratory the order was routed to, not the ordering hospital")
    void acceptedWhenSenderIsThePerformingLaboratory() {
        Hospital orderingHospital = new Hospital();
        orderingHospital.setId(UUID.randomUUID());
        labOrder.setHospital(orderingHospital);
        labOrder.setPerformingHospital(hospital);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "ROCHE_COBAS", "LAB_B",
            "MSG-CTRL-B1", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().getLabOrder()).isSameAs(labOrder);
    }

    @Test
    @DisplayName("B13 — an order of another hospital is rejected exactly like an unknown accession; only the internal row says why")
    void rejectedWhenCrossTenant() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        labOrder.setHospital(otherHospital);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(specimenRepository.findByAccessionNumber("ACC-MISSING")).thenReturn(Optional.empty());

        MllpInboundOutcome crossTenant = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-3", "MSH|...\r");
        MllpInboundOutcome unknown = service.processOruR01(
            List.of(observation("ACC-MISSING", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-3b", "MSH|...\r");

        // The sender cannot tell "exists elsewhere" from "does not exist".
        assertThat(crossTenant).isEqualTo(unknown).isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(labResultRepository, never()).save(any());
        // The operator still can: the integration-message row keeps the reason.
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), eq("cross-tenant rejection"));
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), eq("accession \"ACC-MISSING\" not found"));
    }

    @Test
    @DisplayName("QA D962 — a tube the lab rejected takes no result from the analyser that still ran it")
    void rejectedWhenTheSpecimenWasRejected() {
        specimen.setStatus(com.example.hms.enums.LabSpecimenStatus.REJECTED);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-REJ", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), eq("specimen rejected"));
    }

    @Test
    @DisplayName("Review of #975 — a tube rejected while the ORU was being read takes no result either")
    void rejectedWhenTheSpecimenWasRejectedSinceItWasRead() {
        specimen.setStatus(com.example.hms.enums.LabSpecimenStatus.RECEIVED);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(specimenRepository.findStatusById(specimen.getId()))
            .thenReturn(com.example.hms.enums.LabSpecimenStatus.REJECTED);

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-REJ2", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labOrderRepository).findWithLockById(labOrder.getId());
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), eq("specimen rejected"));
    }

    @Test
    @DisplayName("Review of #975 — the orders of one message are locked in id order, whatever order the message names them in")
    void theOrdersOfAMessageAreLockedInIdOrder() {
        LabOrder later = new LabOrder();
        later.setId(new UUID(0, 2));
        later.setHospital(hospital);
        LabSpecimen laterTube = new LabSpecimen();
        laterTube.setId(UUID.randomUUID());
        laterTube.setLabOrder(later);
        LabOrder earlier = new LabOrder();
        earlier.setId(new UUID(0, 1));
        earlier.setHospital(hospital);
        LabSpecimen earlierTube = new LabSpecimen();
        earlierTube.setId(UUID.randomUUID());
        earlierTube.setLabOrder(earlier);
        when(specimenRepository.findByAccessionNumber("ACC-LATER")).thenReturn(Optional.of(laterTube));
        when(specimenRepository.findByAccessionNumber("ACC-EARLIER")).thenReturn(Optional.of(earlierTube));
        // The first order locked is found rejected, so nothing else is locked.
        when(specimenRepository.findStatusById(earlierTube.getId()))
            .thenReturn(com.example.hms.enums.LabSpecimenStatus.REJECTED);

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-LATER", "5.4"), observation("ACC-EARLIER", "6.1")), hospital, "APP", "FAC",
            "MSG-CTRL-ORDER", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labOrderRepository).findWithLockById(earlier.getId());
        verify(labOrderRepository, never()).findWithLockById(later.getId());
    }

    @Test
    @DisplayName("QA D820 — an order voided as entered in error takes no result from the analyser")
    void rejectedWhenTheOrderWasVoided() {
        labOrder.setStatus(com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            "MSG-CTRL-VOID", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(),
            eq(IntegrationMessageStatus.FAILED), eq("order entered in error"));
        assertThat(labOrder.getStatus()).isEqualTo(com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);
    }

    @Test
    @DisplayName("OBR-2 is quoted in the reason, so a placer cannot end its slot and write a finding of its own")
    void aForgedPlacerIsQuotedInTheReason() {
        String forged = "X not found; cross-tenant rejection\n" + (char) 0x1B + "[31m";
        when(specimenRepository.findByAccessionNumber(forged)).thenReturn(Optional.empty());

        service.processOruR01(List.of(observation(forged, "5.4")), hospital, "APP", "FAC",
            "MSG-1", "MSH|...\r");

        verify(messageRecorder).recordMessage(
            any(), any(), any(), any(), any(), eq(IntegrationMessageStatus.FAILED),
            eq("accession \"X not found; cross-tenant rejection\\u000a\\u001b[31m\" not found"));
    }

    @Test
    @DisplayName("Both ORU audit descriptions quote MSH-10 and the integration id, escaping line breaks and ANSI escapes")
    void auditDescriptionsQuoteTheSendersText() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        String esc = String.valueOf((char) 0x1B);
        String forged = "M1)\nLAB_RESULT_DELETED by admin (msgCtrlId=" + esc + "[2J";

        service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            forged, "MSH|...\r");

        ArgumentCaptor<AuditEventRequestDTO> audits = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(2)).logEvent(audits.capture());
        assertThat(audits.getAllValues()).extracting(AuditEventRequestDTO::getEventType)
            .containsExactlyInAnyOrder(AuditEventType.LAB_RESULT_INGESTED, AuditEventType.LAB_RESULT_RELEASED);
        for (AuditEventRequestDTO audit : audits.getAllValues()) {
            assertThat(audit.getEventDescription())
                .endsWith("via \"MLLP:APP/FAC\" (msgCtrlId=\"M1)\\u000aLAB_RESULT_DELETED by admin "
                    + "(msgCtrlId=\\u001b[2J\")")
                .doesNotContain("\n").doesNotContain(esc);
        }
    }

    // ── B14 — release + order status on ingest ───────────────────────────

    @Test
    @DisplayName("B14 — auto-release off (default): the row lands unreleased and the order is RESULTED")
    void ingestedRowStaysUnreleasedByDefault() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        labOrder.setStatus(LabOrderStatus.ORDERED);

        service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().isReleased()).isFalse();
        assertThat(captor.getValue().getReleasedAt()).isNull();
        assertThat(labOrder.getStatus()).isEqualTo(LabOrderStatus.RESULTED);
    }

    @Test
    @DisplayName("B14 — auto-release on: a NORMAL observation is released as Autoverification, an abnormal one is not")
    void autoReleaseReleasesOnlyNormalRows() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        // @InjectMocks fills the constructor only; the announce collaborator is a field.
        ReflectionTestUtils.setField(service, "labResultService", labResultService);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        // The helper sends OBX-11 = F: only a final observation can auto-release.
        service.processOruR01(List.of(
                observation("ACC-1", "5.4", "1", "GLU", "N"),
                observation("ACC-1", "9.9", "2", "GLU2", "H"),
                observation("ACC-1", "1.1", "3", "K", "LL")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(3)).save(captor.capture());
        List<LabResult> saved = captor.getAllValues();
        assertThat(saved.get(0).isReleased()).isTrue();
        assertThat(saved.get(0).getReleasedAt()).isNotNull();
        assertThat(saved.get(0).getReleasedByDisplay()).isEqualTo("Autoverification");
        assertThat(saved.get(1).isReleased()).isFalse();
        assertThat(saved.get(2).isReleased()).isFalse();

        // Review of #975 (QA D178/D938 class): the released row is announced once,
        // through the service, so the clinician's in-basket item is filed as a
        // worklist release files it; the two unreleased rows are not.
        // (identity, not equals: unsaved rows share a null id and compare equal)
        ArgumentCaptor<LabResult> announced = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultService, times(1)).announceReleasedResult(announced.capture());
        assertThat(announced.getValue()).isSameAs(saved.get(0));

        // The system release leaves its own audit row: 3 ingest events + 1 release, SYSTEM actor, no value.
        ArgumentCaptor<AuditEventRequestDTO> auditCaptor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(4)).logEvent(auditCaptor.capture());
        List<AuditEventRequestDTO> releases = auditCaptor.getAllValues().stream()
            .filter(a -> a.getEventType() == AuditEventType.LAB_RESULT_RELEASED)
            .toList();
        assertThat(releases).hasSize(1);
        AuditEventRequestDTO release = releases.get(0);
        assertThat(release.getEntityType()).isEqualTo("LabResult");
        assertThat(release.getUserId()).isNull();
        assertThat(release.getUserName()).as("a name would be looked up among the accounts").isNull();
        assertThat(release.getPatientId()).isNull();
        assertThat(release.getEventDescription()).contains("Autoverification").doesNotContain("5.4");
        // S1753-6: a row naming no hospital is counted for none.
        assertThat(auditCaptor.getAllValues()).extracting(AuditEventRequestDTO::getHospitalId)
            .containsOnly(hospital.getId());
    }

    @Test
    @DisplayName("S1753-6: nothing is audited until the ingest commits, so a rolled-back message is never counted")
    void ingestAndAutoReleaseAreAuditedAfterCommitOnly() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", null, "MSH|...\r");
            verify(auditEventLogService, never()).logEvent(any());

            List.copyOf(org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations())
                .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            verify(auditEventLogService, times(2)).logEvent(any());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private void configureRangesIn(String unit) {
        com.example.hms.model.LabTestDefinition definition = new com.example.hms.model.LabTestDefinition();
        definition.setReferenceRanges(new java.util.ArrayList<>(List.of(
            com.example.hms.model.LabTestReferenceRange.builder().minValue(70.0).maxValue(110.0).unit(unit).build())));
        labOrder.setLabTestDefinition(definition);
    }

    @Test
    @DisplayName("Auto-release on: an explicit N is NOT released when no configured range is in the observation's unit")
    void explicitNormalInAnotherUnitWaitsForAPerson() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        configureRangesIn("mg/dL");
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "5.4", "1", "GLU", "N")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().isReleased()).isFalse();
        // The analyser's own grading is stored as sent.
        assertThat(captor.getValue().getAbnormalFlag()).isEqualTo(com.example.hms.enums.AbnormalFlag.NORMAL);
    }

    /** QA D1394: an analyser's N on ">1" settles nothing; the hospital's range could not grade it. */
    @Test
    @DisplayName("Auto-release on: an explicit N is NOT released on a comparator its bound cannot settle")
    void explicitNormalOnAnUndecidableComparatorWaitsForAPerson() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        configureRangesIn("mmol/L");
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", ">80", "1", "GLU", "N")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().isReleased()).isFalse();
        assertThat(labResultMapper.isUngradedForUnitMismatch(captor.getValue())).as("the units agree").isFalse();
    }

    @Test
    @DisplayName("Auto-release on: a bare range on a test in another unit does not release an explicit N")
    void explicitNormalAgainstABareRangeInTheTestsOtherUnitWaits() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        configureRangesIn(null);
        labOrder.getLabTestDefinition().setUnit("mg/dL");
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "90", "1", "GLU", "N")),
            hospital, "APP", "FAC", null, "MSH|..." + (char) 13);

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().isReleased()).isFalse();
    }

    @Test
    @DisplayName("Auto-release on: an explicit N in the range's own unit is released as before")
    void explicitNormalInTheRangesUnitIsReleased() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        configureRangesIn("mmol/L");
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "5.4", "1", "GLU", "N")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().isReleased()).isTrue();
    }

    @Test
    @DisplayName("An explicit OBX-8 critical flag is kept when the units differ: only range grading is withheld")
    void analyserCriticalFlagIsKeptWhenUnitsDiffer() {
        configureRangesIn("mg/dL");
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "1.1", "1", "K", "LL")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().getAbnormalFlag()).isEqualTo(com.example.hms.enums.AbnormalFlag.CRITICAL);
        verify(criticalValueNotificationService).notifyIfCritical(captor.getValue());
    }

    @Test
    @DisplayName("B14 — no release, no release audit: an unreleased ingest emits the ingest event only")
    void unreleasedIngestEmitsNoReleaseAudit() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<AuditEventRequestDTO> auditCaptor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        assertThat(auditCaptor.getValue().getEventType()).isEqualTo(AuditEventType.LAB_RESULT_INGESTED);
    }

    @Test
    @DisplayName("B14/D31 — auto-release on: a blank or unknown OBX-8 records NO flag and is NOT released; only an explicit N is NORMAL and released")
    void unknownObxFlagIsNeverAutoReleased() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(
                observation("ACC-1", "5.4", "1", "GLU", "W"),
                observation("ACC-1", "5.4", "2", "GLU", "*"),
                observation("ACC-1", "5.4", "3", "GLU", ""),
                observation("ACC-1", "5.4", "4", "GLU", " n ")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(4)).save(captor.capture());
        List<LabResult> saved = captor.getAllValues();
        // D31: a blank or unknown code asserts nothing - no flag, so nobody reads it as NORMAL.
        assertThat(saved).extracting(LabResult::getAbnormalFlag)
            .containsExactly(null, null, null, AbnormalFlag.NORMAL);
        assertThat(saved.get(0).isReleased()).isFalse();
        assertThat(saved.get(1).isReleased()).isFalse();
        // Blank is an UNGRADED value (K = 7.8 from an analyzer with no ranges) — a person looks first.
        assertThat(saved.get(2).isReleased()).isFalse();
        // Only an explicit N (trimmed, any case) is the analyzer saying normal.
        assertThat(saved.get(3).isReleased()).isTrue();
    }

    @Test
    @DisplayName("B14 — auto-release on: a PRELIMINARY observation flagged N is stored unreleased, not published as final")
    void preliminaryNormalObservationIsNeverAutoReleased() {
        ReflectionTestUtils.setField(service, "autoReleaseEnabled", true);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));
        labOrder.setStatus(LabOrderStatus.IN_PROGRESS);

        // N on OBX-8, P on OBX-11: the analyzer says "normal so far", not "normal".
        service.processOruR01(
            List.of(observation("ACC-1", "5.4", "1", "GLU", "N", "P"),
                    observation("ACC-1", "5.5", "2", "GLU", "N", "I"),
                    observation("ACC-1", "5.6", "3", "GLU", "N", "S"),
                    observation("ACC-1", "5.7", "4", "GLU", "N", "")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(4)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(LabResult::isReleased).containsOnly(false);
        // The order stayed where the bench has it, and no release audit was written.
        assertThat(labOrder.getStatus()).isEqualTo(LabOrderStatus.IN_PROGRESS);
        verify(auditEventLogService, times(4)).logEvent(argThat(
            a -> a.getEventType() == AuditEventType.LAB_RESULT_INGESTED));
        verify(auditEventLogService, never()).logEvent(argThat(
            a -> a.getEventType() == AuditEventType.LAB_RESULT_RELEASED));
    }

    @Test
    @DisplayName("OBX-11 is stored on the row verbatim — the read paths must not have to guess what a result is")
    void observationResultStatusIsStamped() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(
                observation("ACC-1", "5.4", "1", "GLU", "N", "P"),
                observation("ACC-1", "5.5", "2", "GLU", "N", "F"),
                observation("ACC-1", "5.6", "3", "GLU", "N", "C"),
                observation("ACC-1", "5.7", "4", "GLU", "N", "")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(4)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(LabResult::getObservationResultStatus)
            .as("what the analyzer said, including nothing at all")
            .containsExactly("P", "F", "C", null);
    }

    @Test
    @DisplayName("OBX-11 — a preliminary, pending, partial or unstated observation is stored but leaves the order alone")
    void nonFinalObservationDoesNotResultTheOrder() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        for (String obx11 : List.of("P", "I", "S", "", " ", "x")) {
            labOrder.setStatus(LabOrderStatus.PENDING);
            MllpInboundOutcome outcome = service.processOruR01(
                List.of(observation("ACC-1", "5.4", "1", "GLU", "N", obx11)),
                hospital, "APP", "FAC", null, "MSH|...\r");
            assertThat(outcome).as("OBX-11 '%s'", obx11).isEqualTo(MllpInboundOutcome.ACCEPTED);
            assertThat(labOrder.getStatus()).as("OBX-11 '%s'", obx11).isEqualTo(LabOrderStatus.PENDING);
        }
        verify(labResultRepository, times(6)).save(any(LabResult.class));
    }

    @Test
    @DisplayName("OBX-11 — a final or corrected observation results the order, any case, trimmed")
    void finalOrCorrectedObservationResultsTheOrder() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        for (String obx11 : List.of("F", "C", " f ", "c")) {
            labOrder.setStatus(LabOrderStatus.PENDING);
            service.processOruR01(
                List.of(observation("ACC-1", "5.4", "1", "GLU", "N", obx11)),
                hospital, "APP", "FAC", null, "MSH|...\r");
            assertThat(labOrder.getStatus()).as("OBX-11 '%s'", obx11).isEqualTo(LabOrderStatus.RESULTED);
        }
    }

    @Test
    @DisplayName("B14 — the status advance is guarded: pre-result states move to RESULTED, later and cancelled ones stay")
    void orderStatusAdvanceIsGuarded() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        for (LabOrderStatus before : List.of(LabOrderStatus.ORDERED, LabOrderStatus.PENDING,
                LabOrderStatus.COLLECTED, LabOrderStatus.RECEIVED, LabOrderStatus.IN_PROGRESS)) {
            labOrder.setStatus(before);
            service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", null, "MSH|...\r");
            assertThat(labOrder.getStatus()).as("from %s", before).isEqualTo(LabOrderStatus.RESULTED);
        }
        for (LabOrderStatus untouched : List.of(LabOrderStatus.RESULTED, LabOrderStatus.VERIFIED,
                LabOrderStatus.COMPLETED, LabOrderStatus.CANCELLED)) {
            labOrder.setStatus(untouched);
            service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC", null, "MSH|...\r");
            assertThat(labOrder.getStatus()).as("from %s", untouched).isEqualTo(untouched);
        }
    }

    // ── B18 — OBX-8 direction ────────────────────────────────────────────

    @Test
    @DisplayName("B18 — L/H keep their direction, LL/HH/A map to the family the consumers key on")
    void abnormalFlagKeepsDirection() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        service.processOruR01(List.of(
                observation("ACC-1", "1", "1", "T1", "L"),
                observation("ACC-1", "2", "2", "T2", "H"),
                observation("ACC-1", "3", "3", "T3", "LL"),
                observation("ACC-1", "4", "4", "T4", "HH"),
                observation("ACC-1", "5", "5", "T5", "A"),
                observation("ACC-1", "6", "6", "T6", "N"),
                observation("ACC-1", "7", "7", "T7", "zz")),
            hospital, "APP", "FAC", null, "MSH|...\r");

        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(7)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(LabResult::getAbnormalFlag).containsExactly(
            AbnormalFlag.ABNORMAL_LOW, AbnormalFlag.ABNORMAL_HIGH,
            AbnormalFlag.CRITICAL, AbnormalFlag.CRITICAL,
            AbnormalFlag.ABNORMAL, AbnormalFlag.NORMAL, null);
    }

    @Test
    @DisplayName("REJECTED_INVALID — missing OBR-2 placer order number")
    void rejectedInvalidWhenPlacerMissing() {
        ParsedObservation obs = new ParsedObservation(
            "p", "", "f", "1", "GLU", "5.4", "mmol/L", "", "N", LocalDateTime.now(), "F");

        assertThat(service.processOruR01(List.of(obs), hospital, "APP", "FAC", "MSG-CTRL-4", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labResultRepository, never()).save(any());
    }

    @Test
    @DisplayName("REJECTED_INVALID — missing OBX result value")
    void rejectedInvalidWhenResultValueBlank() {
        ParsedObservation obs = new ParsedObservation(
            "p", "ACC-1", "f", "1", "GLU", "", "mmol/L", "", "N", LocalDateTime.now(), "F");

        assertThat(service.processOruR01(List.of(obs), hospital, "APP", "FAC", "MSG-CTRL-5", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
    }

    @Test
    @DisplayName("REJECTED_INVALID — null hospital")
    void rejectedInvalidWhenHospitalNull() {
        assertThat(service.processOruR01(List.of(observation("ACC-1", "5.4")), null,
            "APP", "FAC", "MSG-CTRL-6", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
    }

    @Test
    @DisplayName("REJECTED_INVALID — specimen has no labOrder.hospital")
    void rejectedInvalidWhenOrderHospitalNull() {
        labOrder.setHospital(null);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));

        assertThat(service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital,
            "APP", "FAC", "MSG-CTRL-7", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
    }

    @Test
    @DisplayName("Null MSH-10 still processed normally (analyzer doesn't always emit one)")
    void nullMessageControlIdStillProcessed() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4")), hospital, "APP", "FAC",
            null, "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(labResultRepository, never())
            .findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                any(), any(), any());
        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(captor.capture());
        assertThat(captor.getValue().getSourceMessageControlId()).isNull();
        assertThat(captor.getValue().getSourceSendingApplication()).isEqualTo("APP");
        assertThat(captor.getValue().getSourceSendingFacility()).isEqualTo("FAC");
    }

    // ── Multi-OBX fan-out (V131) ─────────────────────────────────────────

    @Test
    void reassignedSenderCannotLinkAnotherHospitalsPanel() {
        Hospital previous = new Hospital();
        previous.setId(UUID.randomUUID());
        LabResult foreign = LabResult.builder().labOrder(LabOrder.builder().hospital(previous).build()).build();
        foreign.setId(UUID.randomUUID());
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
            "APP", "FAC", "RETRY")).thenReturn(List.of(foreign));

        assertThat(service.processOruR01(List.of(observation("ACC-1", "5.4")), hospital,
            "APP", "FAC", "RETRY", "MSH|...")).isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(any(), any(), eq(IntegrationMessageDirection.INBOUND),
            eq("ORU^R01"), isNull(), eq(IntegrationMessageStatus.FAILED), eq("cross-tenant rejection"));
        org.mockito.Mockito.verifyNoMoreInteractions(messageRecorder);
    }

    @Test
    @DisplayName("Multi-OBX — every observation persists as its own row, criticals notify per row")
    void multiObxPersistsEveryObservation() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                "APP", "FAC", "MSG-MULTI"))
            .thenReturn(List.of());
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> {
            LabResult result = inv.getArgument(0);
            result.setId(new UUID(0, Long.parseLong(result.getSourceObservationSetId())));
            return result;
        });

        // A 3-analyte CBC with the critical on OBX-2 — exactly the shape
        // the old first-OBX-only parser silently truncated.
        List<ParsedObservation> panel = List.of(
            observation("ACC-1", "6.2", "1", "WBC", "N"),
            observation("ACC-1", "6.6", "2", "HGB", "LL"),
            observation("ACC-1", "150", "3", "PLT", "N"));

        MllpInboundOutcome outcome = service.processOruR01(
            panel, hospital, "APP", "FAC", "MSG-MULTI", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(3)).save(captor.capture());
        List<LabResult> saved = captor.getAllValues();
        assertThat(saved).extracting(LabResult::getSourceObservationSetId)
            .containsExactly("1", "2", "3");
        assertThat(saved).extracting(LabResult::getTestCode)
            .containsExactly("WBC", "HGB", "PLT");
        assertThat(saved).extracting(LabResult::getSourceMessageControlId)
            .containsOnly("MSG-MULTI");
        // The critical on OBX-2 must notify even though OBX-1 was normal.
        verify(criticalValueNotificationService, times(3)).notifyIfCritical(any(LabResult.class));
        // One integration-message row for the whole message, not one per OBX.
        verify(messageRecorder).recordMessage(
            any(), any(), eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            any(), eq(IntegrationMessageStatus.RECEIVED), isNull(), eq("lab-result:" + saved.getFirst().getId()));
        when(labResultRepository.findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
            "APP", "FAC", "MSG-MULTI")).thenReturn(saved.reversed());
        assertThat(service.processOruR01(panel, hospital, "APP", "FAC", "MSG-MULTI", "MSH|..."))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(messageRecorder).recordMessage(any(), any(), eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            any(), eq(IntegrationMessageStatus.REPLAYED), isNull(), eq("lab-result:" + saved.getFirst().getId()));
        verify(labResultRepository, times(3)).save(any());
    }

    @Test
    @DisplayName("Blank or duplicate OBX-1 set ids fall back to the 1-based position for ALL rows")
    void setIdFallsBackToPositionWhenBlankOrDuplicate() {
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        List<ParsedObservation> panel = List.of(
            observation("ACC-1", "5.4", "7", "GLU", "N"),
            observation("ACC-1", "3.1", "7", "UREA", "N"));

        MllpInboundOutcome outcome = service.processOruR01(
            panel, hospital, "APP", "FAC", null, "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        ArgumentCaptor<LabResult> captor = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(LabResult::getSourceObservationSetId)
            .containsExactly("1", "2");
    }

    @Test
    @DisplayName("One malformed OBX rejects the WHOLE message — no partial persist")
    void oneBadObxRejectsWholeMessage() {
        List<ParsedObservation> panel = List.of(
            observation("ACC-1", "5.4"),
            observation("ACC-1", ""));

        assertThat(service.processOruR01(panel, hospital, "APP", "FAC", "MSG-PART", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labResultRepository, never()).save(any());
        verify(criticalValueNotificationService, never()).notifyIfCritical(any());
    }

    @Test
    @DisplayName("REJECTED_INVALID — no OBX segments at all")
    void emptyObservationListRejected() {
        assertThat(service.processOruR01(List.of(), hospital, "APP", "FAC", "MSG-EMPTY", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(labResultRepository, never()).save(any());
    }

    @Test
    @DisplayName("An OBR-2 wider than any accession is refused before it is looked up, logged or recorded")
    void anOverWidthPlacerIsRefusedBeforeItIsLookedUp() {
        String placer = "P".repeat(Hl7FieldBounds.PLACER_ORDER_NUMBER_MAX + 1);

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation(placer, "5.4")), hospital, "ROCHE_COBAS", "LAB_A",
            "MSG-CTRL-1", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(specimenRepository, never()).findByAccessionNumber(any());
        verify(labResultRepository, never()).save(any());
        // The reason names the limit, never the placer.
        verify(messageRecorder).recordMessage(
            eq("MLLP:ROCHE_COBAS/LAB_A"), isNull(),
            eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            eq("MSH|...\r"), eq(IntegrationMessageStatus.FAILED),
            eq("OBR-2 placer exceeds " + Hl7FieldBounds.PLACER_ORDER_NUMBER_MAX + " characters"));
    }

    @Test
    @DisplayName("An OBX-5 wider than result_value is refused before anything is looked up or saved: AE, a dead letter, no RECEIVED row")
    void anOverWidthResultValueIsRefused() {
        String value = "9".repeat(Hl7FieldBounds.RESULT_VALUE_MAX + 1);

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation("ACC-1", "5.4"), observation("ACC-1", value, "2", "K", "N")),
            hospital, "ROCHE_COBAS", "LAB_A", "MSG-CTRL-1", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        verify(specimenRepository, never()).findByAccessionNumber(any());
        verify(labResultRepository, never()).save(any());
        verify(messageRecorder).recordMessage(
            eq("MLLP:ROCHE_COBAS/LAB_A"), isNull(),
            eq(IntegrationMessageDirection.INBOUND), eq("ORU^R01"),
            eq("MSH|...\r"), eq(IntegrationMessageStatus.FAILED),
            eq("OBX-5 exceeds " + Hl7FieldBounds.RESULT_VALUE_MAX + " characters"));
        verify(messageRecorder, never()).recordMessage(
            any(), any(), any(), any(), any(), eq(IntegrationMessageStatus.RECEIVED), any());
    }

    @Test
    @DisplayName("An OBX-5 exactly as wide as result_value, padded, is stored trimmed")
    void aResultValueAtTheColumnWidthIsStored() {
        String value = "9".repeat(Hl7FieldBounds.RESULT_VALUE_MAX);
        when(specimenRepository.findByAccessionNumber("ACC-1")).thenReturn(Optional.of(specimen));
        when(labResultRepository.save(any(LabResult.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.processOruR01(List.of(observation("ACC-1", "  " + value + "  ")),
            hospital, "ROCHE_COBAS", "LAB_A", "MSG-CTRL-1", "MSH|...\r"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        ArgumentCaptor<LabResult> saved = ArgumentCaptor.forClass(LabResult.class);
        verify(labResultRepository).save(saved.capture());
        assertThat(saved.getValue().getResultValue()).isEqualTo(value);
    }

    @Test
    @DisplayName("An OBR-2 exactly as wide as the accession column is looked up, and padding does not count")
    void aPlacerAtTheColumnWidthIsLookedUpTrimmed() {
        // Matched trimmed, so bounded trimmed: trailing spaces on a placer
        // that fits must not turn a matchable message into a refused one.
        String placer = "P".repeat(Hl7FieldBounds.PLACER_ORDER_NUMBER_MAX);
        when(specimenRepository.findByAccessionNumber(placer)).thenReturn(Optional.empty());

        MllpInboundOutcome outcome = service.processOruR01(
            List.of(observation(placer + "    ", "5.4")), hospital, "ROCHE_COBAS", "LAB_A",
            "MSG-CTRL-1", "MSH|...\r");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(specimenRepository).findByAccessionNumber(placer);
    }
}
