package com.example.hms.service;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.enums.SignatureStatus;
import com.example.hms.enums.SignatureType;
import com.example.hms.model.Consultation;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.encounter.EncounterNote;
import com.example.hms.model.signature.DigitalSignature;
import com.example.hms.model.Encounter;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.ClinicalInboxItemDTO;
import com.example.hms.payload.dto.clinical.DoctorResultQueueItemDTO;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.repository.DigitalSignatureRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import org.mockito.Spy;
import org.springframework.context.MessageSource;
import com.example.hms.i18n.TestMessageSources;
import java.util.Locale;
import org.springframework.context.i18n.LocaleContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("java:S100")
class ResultReviewServiceImplTest {

    @Mock private StaffRepository staffRepository;
    @Mock private LabOrderRepository labOrderRepository;
    @Mock private LabResultRepository labResultRepository;
    @Mock private ChatMessageRepository chatMessageRepository;
    @Mock private ConsultationRepository consultationRepository;
    @Mock private RefillRequestRepository refillRequestRepository;
    @Mock private DigitalSignatureRepository digitalSignatureRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private com.example.hms.repository.EncounterNoteRepository encounterNoteRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private com.example.hms.repository.NotificationRepository notificationRepository;

    @Spy private MessageSource messageSource = TestMessageSources.bundles();
    /** QA D1286: real, over the real bundles, so a keyed item is rendered for the reader. */
    @Spy private com.example.hms.service.i18n.NotificationLocalizer notificationLocalizer =
            new com.example.hms.service.i18n.NotificationLocalizer(TestMessageSources.bundles());
    /** QA D178: the queue grades a result the way the lab-results screen does. */
    @Mock private com.example.hms.mapper.LabResultMapper labResultMapper;

    @InjectMocks
    private ResultReviewServiceImpl service;

    /**
     * The hospital MeController resolved for the caller. It is an argument now,
     * not something the service looks up, so the queue and the patient snapshot
     * on the same page cannot disagree about it.
     */
    private static final UUID ACTING_HOSPITAL_ID = UUID.randomUUID();

    // Inbox labels follow the request locale; pin English so the literal
    // assertions below are independent of the JVM default.
    @BeforeEach
    void pinLocale() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    // ========== Helpers ==========

    private Staff stubStaff(UUID staffId) {
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        return staff;
    }

    private void givenStaffFor(UUID userId, Staff staff) {
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.of(staff));
    }

    private void givenNoStaffFor(UUID userId) {
        when(staffRepository.findFirstByUserIdOrderByCreatedAtAsc(userId))
                .thenReturn(Optional.empty());
    }

    // ========== getResultReviewQueue() ==========

    @Test
    void reopenedOrdersKeepTheirReleasedResultsInTheQueue() {
        // A late or corrected result re-opens a COMPLETED order to RESULTED.
        // Keying the queue on COMPLETED alone made every result of that order
        // — including ones released days earlier — vanish from the doctor's
        // queue until the new one was released.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        givenStaffFor(userId, staff);

        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Awa Traore"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Awa");
        lenient().when(patient.getLastName()).thenReturn("Traore");

        List<DoctorResultQueueItemDTO> seen = new java.util.ArrayList<>();
        for (LabOrderStatus status : List.of(LabOrderStatus.RESULTED, LabOrderStatus.VERIFIED)) {
            UUID orderId = UUID.randomUUID();
            LabOrder order = mock(LabOrder.class);
            when(order.getId()).thenReturn(orderId);
            when(order.getStatus()).thenReturn(status);
            when(order.getPatient()).thenReturn(patient);

            LabResult released = mock(LabResult.class);
            lenient().when(released.getId()).thenReturn(UUID.randomUUID());
            lenient().when(released.isReleased()).thenReturn(true);

            when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
            stubResults(orderId, released);

            List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);
            assertEquals(1, queue.size(), "queue for order status " + status);
            seen.addAll(queue);
        }
        assertEquals(2, seen.size());
    }

    @Test
    void ordersStillWithTheLabStayOutOfTheQueue() {
        // The other side of the same rule: nothing has come back yet, so the
        // order is the laboratory's, not the doctor's.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        givenStaffFor(userId, staff);

        LabOrder collected = mock(LabOrder.class);
        when(collected.getStatus()).thenReturn(LabOrderStatus.COLLECTED);
        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(collected));

        assertEquals(0, service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID).size());
    }

    @Test
    void unreleasedResultsStayOutOfTheQueue() {
        // A result entered on an order that had already completed (a
        // correction, a late analyte) is not on the chart until the lab
        // releases it; the queue must not hand the doctor an unreleased number.
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = mock(Staff.class);
        when(staff.getId()).thenReturn(staffId);
        givenStaffFor(userId, staff);

        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Awa Traore"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Awa");
        lenient().when(patient.getLastName()).thenReturn("Traore");
        UUID orderId = UUID.randomUUID();
        LabOrder order = mock(LabOrder.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);

        LabResult released = mock(LabResult.class);
        lenient().when(released.getId()).thenReturn(UUID.randomUUID());
        lenient().when(released.isReleased()).thenReturn(true);
        LabResult pending = mock(LabResult.class);
        lenient().when(pending.getId()).thenReturn(UUID.randomUUID());
        lenient().when(pending.isReleased()).thenReturn(false);

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(orderId, released, pending);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(1, queue.size());
        assertEquals(released.getId(), queue.get(0).getId());
    }

    @Test
    void getResultReviewQueue_noStaff_shouldReturnEmptyList() {
        UUID userId = UUID.randomUUID();
        givenNoStaffFor(userId);

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    // -- No hospital scope: the review queue refuses rather than unions tenants --

    /**
     * The queue is one clinician's order history. Read with no hospital scope
     * it used to return every hospital's orders for that staff id — a
     * clinician has ONE Staff row platform-wide, and nothing binds the ordering
     * staff to the order's hospital, so the rows span every hospital they are
     * (or once were) assigned to, with every patient name and released value on
     * them, and no acting hospital for a disclosure to be recorded against.
     */
    @Test
    void reviewQueueWithNoHospitalScopeRefusesInsteadOfReadingEveryTenant() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        LabOrder foreign = mock(LabOrder.class);
        lenient().when(foreign.getId()).thenReturn(UUID.randomUUID());
        lenient().when(foreign.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        lenient().when(foreign.getPatient()).thenReturn(mock(Patient.class));
        // Both finders, and the scoped one stubbed on isNull() — which is the
        // argument the service would actually pass with the guard reverted.
        // Stubbing it on some other hospital id, as an earlier draft did, left
        // the reverted call unstubbed and returning [], so the test could only
        // ever falsify the missing throw and the "would see the leak" claim was
        // untrue. It is true now: revert the guard and this foreign order is
        // read and mapped.
        lenient().when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(eq(staffId), isNull()))
                .thenReturn(List.of(foreign));

        // The key, not the resolved message: getMessage() is already resolved,
        // so only getMessageKey() pins that the refusal is indistinguishable
        // from a staff id this service will not resolve, and that it stays a
        // resolvable key rather than prose.
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> service.getResultReviewQueue(userId, null))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class)
                .extracting(thrown ->
                        ((com.example.hms.exception.ResourceNotFoundException) thrown).getMessageKey())
                .isEqualTo("staff.notfound");

        verify(labOrderRepository, never()).findByOrderingStaff_IdAndHospital_Id(any(), any());
        verify(labResultRepository, never()).findWithOrderIdByLabOrderIds(any());
    }

    /**
     * The scoped read is the only read: the acting hospital's orders come back,
     * and the platform-wide finder is not touched.
     */
    @Test
    void reviewQueueWithAnActingHospitalReadsOnlyThatHospitalsOrders() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Awa Traore"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Awa");
        lenient().when(patient.getLastName()).thenReturn("Traore");

        LabOrder order = mock(LabOrder.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);

        LabResult released = mock(LabResult.class);
        UUID resultId = UUID.randomUUID();
        when(released.getId()).thenReturn(resultId);
        when(released.isReleased()).thenReturn(true);

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID))
                .thenReturn(List.of(order));
        stubResults(orderId, released);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(1, queue.size());
        assertEquals(resultId, queue.get(0).getId());
    }

    @Test
    void getResultReviewQueue_withCompletedOrders_shouldMapResults() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        UUID patientId = UUID.randomUUID();
        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(patientId);
        lenient().when(patient.getFullName()).thenReturn("Alice Wong"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Alice");
        lenient().when(patient.getLastName()).thenReturn("Wong");

        LabTestDefinition testDef = mock(LabTestDefinition.class);
        when(testDef.getName()).thenReturn("CBC");

        UUID orderId = UUID.randomUUID();
        LabOrder order = mock(LabOrder.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);
        when(order.getLabTestDefinition()).thenReturn(testDef);
        when(order.getClinicalIndication()).thenReturn("Routine screening");

        UUID resultId = UUID.randomUUID();
        LabResult labResult = mock(LabResult.class);
        lenient().when(labResult.isReleased()).thenReturn(true);
        when(labResult.getId()).thenReturn(resultId);
        when(labResult.getResultValue()).thenReturn("12.5 g/dL");
        // B18: a directional row still lands in the portal's ABNORMAL bucket.
        when(labResult.getAbnormalFlag()).thenReturn(AbnormalFlag.ABNORMAL_HIGH);
        when(labResult.getResultDate()).thenReturn(LocalDateTime.now().minusHours(2));

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(orderId, labResult);

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(1, result.size());
        DoctorResultQueueItemDTO item = result.get(0);
        assertEquals("Alice Wong", item.getPatientName());
        assertEquals(patientId, item.getPatientId());
        assertEquals("CBC", item.getTestName());
        assertEquals("12.5 g/dL", item.getResultValue());
        assertEquals("ABNORMAL", item.getAbnormalFlag());
        assertEquals(com.example.hms.enums.AbnormalDirection.HIGH, item.getAbnormalDirection());
        assertEquals("Routine screening", item.getOrderingContext());
    }

    @Test
    void getResultReviewQueue_acknowledgedResult_shouldFlagAsNormal() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Bob Smith"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Bob");
        lenient().when(patient.getLastName()).thenReturn("Smith");

        LabOrder order = mock(LabOrder.class);
        UUID orderId = UUID.randomUUID();
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);
        when(order.getLabTestDefinition()).thenReturn(null);

        LabResult labResult = mock(LabResult.class);

        lenient().when(labResult.isReleased()).thenReturn(true);
        when(labResult.getId()).thenReturn(UUID.randomUUID());
        when(labResult.getResultValue()).thenReturn("Normal");
        when(labResult.getResultDate()).thenReturn(LocalDateTime.now());
        lenient().when(labResult.isAcknowledged()).thenReturn(true);
        when(labResultMapper.severityFlagOf(labResult)).thenReturn("NORMAL");

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(orderId, labResult);

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals("NORMAL", result.get(0).getAbnormalFlag());
        // QA D648: the doctor dashboard tile names a deleted test as every lab screen does.
        assertEquals("Deleted test", result.get(0).getTestName());
    }

    @Test
    void getResultReviewQueue_skipsNonCompletedOrders() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        LabOrder pendingOrder = mock(LabOrder.class);
        when(pendingOrder.getStatus()).thenReturn(LabOrderStatus.PENDING);

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(pendingOrder));

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertTrue(result.isEmpty());
    }

    @Test
    void getResultReviewQueue_skipsOrdersWithNullPatient() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        LabOrder order = mock(LabOrder.class);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(null);

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertTrue(result.isEmpty());
    }

    @Test
    void getResultReviewQueue_sortsByAbnormalityDescThenDateDesc() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Jane Doe"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Jane");
        lenient().when(patient.getLastName()).thenReturn("Doe");

        UUID orderId = UUID.randomUUID();
        LabOrder order = mock(LabOrder.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);
        when(order.getLabTestDefinition()).thenReturn(null);

        // Two results: one NORMAL, one ABNORMAL
        LabResult normalResult = mock(LabResult.class);
        lenient().when(normalResult.isReleased()).thenReturn(true);
        when(normalResult.getId()).thenReturn(UUID.randomUUID());
        when(normalResult.getResultValue()).thenReturn("Normal");
        when(normalResult.getAbnormalFlag()).thenReturn(AbnormalFlag.NORMAL);
        when(normalResult.getResultDate()).thenReturn(LocalDateTime.now());

        LabResult abnormalResult = mock(LabResult.class);

        lenient().when(abnormalResult.isReleased()).thenReturn(true);
        when(abnormalResult.getId()).thenReturn(UUID.randomUUID());
        when(abnormalResult.getResultValue()).thenReturn("Critical");
        when(abnormalResult.getAbnormalFlag()).thenReturn(AbnormalFlag.ABNORMAL);
        when(abnormalResult.getResultDate()).thenReturn(LocalDateTime.now().minusHours(1));

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(orderId, normalResult, abnormalResult);

        List<DoctorResultQueueItemDTO> result = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(2, result.size());
        assertEquals("ABNORMAL", result.get(0).getAbnormalFlag(), "Abnormal should sort first");
        assertEquals("NORMAL", result.get(1).getAbnormalFlag());
    }

    // ========== getInboxItems() ==========

    @Test
    void getInboxItems_withUnreadPharmacyEvents_shouldAddOnePharmacyEventItemEach() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Staff staff = stubStaff(staffId);
        User account = mock(User.class);
        when(account.getUsername()).thenReturn("dr.awa");
        when(staff.getUser()).thenReturn(account);
        givenStaffFor(userId, staff);

        com.example.hms.model.Notification fill = com.example.hms.model.Notification.builder()
                .id(UUID.randomUUID())
                .message("Pharmacie : Amoxicilline (Aminata Diallo) a été entièrement délivré.")
                .type("PHARMACY_EVENT")
                .createdAt(LocalDateTime.now())
                .read(false)
                .recipientUsername("dr.awa")
                .build();
        when(notificationRepository.findByRecipientUsernameAndTypeAndReadFalseOrderByCreatedAtDesc(
                "dr.awa", "PHARMACY_EVENT")).thenReturn(List.of(fill));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = result.stream()
                .filter(i -> "PHARMACY_EVENT".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(item);
        assertEquals(fill.getId(), item.getId());
        assertEquals("Pharmacy", item.getSource());
        assertEquals(fill.getMessage(), item.getSubject());
        assertEquals("REVIEW", item.getActionType());
        assertEquals("NORMAL", item.getUrgency());
    }

    /** QA D1286: a keyed notification is read in the reader's language, not its stored French copy. */
    @Test
    void getInboxItems_keyedPharmacyEventIsRenderedInTheReadersLanguage() {
        UUID userId = UUID.randomUUID();
        Staff staff = stubStaff(UUID.randomUUID());
        User account = mock(User.class);
        when(account.getUsername()).thenReturn("dr.awa");
        when(staff.getUser()).thenReturn(account);
        givenStaffFor(userId, staff);
        com.example.hms.model.Notification keyed = com.example.hms.model.Notification.builder()
                .id(UUID.randomUUID())
                .message("Score NEWS2 7 (ÉLEVÉ) pour Drissa Konaté")
                .messageKey("news2.escalation.high")
                .messageArgs(List.of(7, "Drissa Konaté", 15))
                .type("PHARMACY_EVENT")
                .createdAt(LocalDateTime.now())
                .recipientUsername("dr.awa")
                .build();
        when(notificationRepository.findByRecipientUsernameAndTypeAndReadFalseOrderByCreatedAtDesc(
                "dr.awa", "PHARMACY_EVENT")).thenReturn(List.of(keyed));

        ClinicalInboxItemDTO item = service.getInboxItems(userId).stream()
                .filter(i -> "PHARMACY_EVENT".equals(i.getCategory())).findFirst().orElseThrow();

        org.assertj.core.api.Assertions.assertThat(item.getSubject()).startsWith("NEWS2 score 7")
                .doesNotContain("ÉLEVÉ");
    }

    @Test
    void getInboxItems_noStaff_shouldReturnEmptyList() {
        UUID userId = UUID.randomUUID();
        givenNoStaffFor(userId);

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertNotNull(result);
        assertTrue(result.isEmpty());
    }

    @Test
    void getInboxItems_withUnreadMessages_shouldAddMessageItem() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(3L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertFalse(result.isEmpty());
        ClinicalInboxItemDTO messageItem = result.stream()
                .filter(i -> "MESSAGE".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(messageItem);
        assertEquals("3 unread messages", messageItem.getSubject());
        assertEquals("REPLY", messageItem.getActionType());
    }

    @Test
    void getInboxItems_withSingleUnreadMessage_shouldUseSingularLabel() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(1L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO messageItem = result.stream()
                .filter(i -> "MESSAGE".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(messageItem);
        assertEquals("1 unread message", messageItem.getSubject());
    }

    @Test
    void getInboxItems_withPendingConsults_shouldAddConsultItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Alice Wong"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Alice");
        lenient().when(patient.getLastName()).thenReturn("Wong");

        Staff requestingDoc = mock(Staff.class);
        when(requestingDoc.getFullName()).thenReturn("Dr. Smith");

        Consultation consult = mock(Consultation.class);
        when(consult.getId()).thenReturn(UUID.randomUUID());
        when(consult.getPatient()).thenReturn(patient);
        when(consult.getRequestingProvider()).thenReturn(requestingDoc);
        when(consult.getReasonForConsult()).thenReturn("Cardiac evaluation");
        when(consult.getUrgency()).thenReturn(ConsultationUrgency.URGENT);
        when(consult.getRequestedAt()).thenReturn(LocalDateTime.now().minusHours(1));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO consultItem = result.stream()
                .filter(i -> "CONSULT_REQUEST".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(consultItem);
        assertEquals("Alice Wong", consultItem.getPatientName());
        assertEquals("Dr. Smith", consultItem.getSource());
        assertEquals("Cardiac evaluation", consultItem.getSubject());
        assertEquals("HIGH", consultItem.getUrgency());
        assertEquals("ACCEPT", consultItem.getActionType());
    }

    @Test
    void getInboxItems_withPendingSignatures_shouldAddDocumentItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        DigitalSignature sig = mock(DigitalSignature.class);
        when(sig.getId()).thenReturn(UUID.randomUUID());
        when(sig.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(List.of(sig));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO sigItem = result.stream()
                .filter(i -> "DOCUMENT_TO_SIGN".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(sigItem);
        assertEquals("SIGN", sigItem.getActionType());
    }

    @Test
    void getInboxItems_withActiveEncounters_shouldAddTaskItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Bob Lee"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Bob");
        lenient().when(patient.getLastName()).thenReturn("Lee");

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(patient);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO taskItem = result.stream()
                .filter(i -> "TASK".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(taskItem);
        assertEquals("Bob Lee", taskItem.getPatientName());
        assertEquals("OPEN_CHART", taskItem.getActionType());
    }

    /**
     * The refill queue was reachable by URL but nothing ever put it in front of the
     * prescriber — these cover the inbox row that closes that gap.
     */
    private RefillRequest stubRefill(String medicationName, Patient patient) {
        Prescription prescription = mock(Prescription.class);
        lenient().when(prescription.getMedicationName()).thenReturn(medicationName);

        RefillRequest refill = mock(RefillRequest.class);
        lenient().when(refill.getId()).thenReturn(UUID.randomUUID());
        lenient().when(refill.getPrescription()).thenReturn(prescription);
        lenient().when(refill.getPatient()).thenReturn(patient);
        lenient().when(refill.getCreatedAt()).thenReturn(LocalDateTime.now());
        return refill;
    }

    @Test
    void getInboxItems_withPendingRefills_shouldAddRefillItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        UUID patientId = UUID.randomUUID();
        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(patientId);
        lenient().when(patient.getFullName()).thenReturn("Carla Diaz"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Carla");
        lenient().when(patient.getLastName()).thenReturn("Diaz");

        // Built before the when(...) call: stubbing a mock inside an unfinished
        // stubbing is what Mockito rejects as UnfinishedStubbingException.
        RefillRequest refill = stubRefill("Metformin 500mg", patient);
        when(refillRequestRepository
                .findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(eq(staffId), any(), eq(RefillStatus.REQUESTED)))
                .thenReturn(List.of(refill));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO refillItem = result.stream()
                .filter(i -> "REFILL_REQUEST".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(refillItem);
        assertEquals("Carla Diaz", refillItem.getPatientName());
        assertEquals(patientId, refillItem.getPatientId());
        assertEquals("REVIEW", refillItem.getActionType());
        assertTrue(refillItem.getSubject().contains("Metformin 500mg"));
    }

    @Test
    void getInboxItems_refillWithoutPrescriptionName_shouldStillListIt() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        RefillRequest refill = stubRefill(null, null);
        when(refillRequestRepository
                .findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(eq(staffId), any(), eq(RefillStatus.REQUESTED)))
                .thenReturn(List.of(refill));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO refillItem = result.stream()
                .filter(i -> "REFILL_REQUEST".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(refillItem);
        assertEquals("Refill requested – Medication", refillItem.getSubject());
        assertNull(refillItem.getPatientName());
    }

    @Test
    void getInboxItems_noPendingRefills_shouldNotAddRefillItem() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(refillRequestRepository
                .findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(eq(staffId), any(), eq(RefillStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertTrue(result.stream().noneMatch(i -> "REFILL_REQUEST".equals(i.getCategory())));
    }

    @Test
    void getInboxItems_refillQueryFails_shouldStillReturnOtherItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(3L);
        when(refillRequestRepository
                .findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(eq(staffId), any(), eq(RefillStatus.REQUESTED)))
                .thenThrow(new RuntimeException("db down"));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertTrue(result.stream().anyMatch(i -> "MESSAGE".equals(i.getCategory())));
        assertTrue(result.stream().noneMatch(i -> "REFILL_REQUEST".equals(i.getCategory())));
    }

    @Test
    void getInboxItems_chatQueryFails_shouldStillReturnOtherItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId))
                .thenThrow(new RuntimeException("DB error"));
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertNotNull(result);
    }

    @Test
    void getInboxItems_zeroUnreadMessages_shouldNotAddMessageItem() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertTrue(result.stream().noneMatch(i -> "MESSAGE".equals(i.getCategory())));
    }

    @Test
    void getInboxItems_consultWithStatUrgency_shouldMapToCritical() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Consultation consult = mock(Consultation.class);
        when(consult.getId()).thenReturn(UUID.randomUUID());
        when(consult.getPatient()).thenReturn(null);
        when(consult.getRequestingProvider()).thenReturn(null);
        when(consult.getReasonForConsult()).thenReturn(null);
        when(consult.getUrgency()).thenReturn(ConsultationUrgency.STAT);
        when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO consultItem = result.stream()
                .filter(i -> "CONSULT_REQUEST".equals(i.getCategory()))
                .findFirst()
                .orElse(null);
        assertNotNull(consultItem);
        assertEquals("CRITICAL", consultItem.getUrgency());
    }

    // ========== Additional coverage for branches ==========

    @Test
    void getInboxItems_consultWithEmergencyUrgency_shouldMapToCritical() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Consultation consult = mock(Consultation.class);
        when(consult.getId()).thenReturn(UUID.randomUUID());
        when(consult.getPatient()).thenReturn(null);
        when(consult.getRequestingProvider()).thenReturn(null);
        when(consult.getReasonForConsult()).thenReturn(null);
        when(consult.getUrgency()).thenReturn(ConsultationUrgency.EMERGENCY);
        when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = result.stream()
                .filter(i -> "CONSULT_REQUEST".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(item);
        assertEquals("CRITICAL", item.getUrgency());
        // null requestingProvider → "Unknown"
        assertEquals("Unknown", item.getSource());
        // null reason → "Consultation Request"
        assertEquals("Consultation Request", item.getSubject());
    }

    @Test
    void getInboxItems_consultWithRoutineUrgency_shouldMapToNormal() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("R P"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("R");
        lenient().when(patient.getLastName()).thenReturn("P");

        Staff reqDoc = mock(Staff.class);
        when(reqDoc.getFullName()).thenReturn("Dr. Routine");

        Consultation consult = mock(Consultation.class);
        when(consult.getId()).thenReturn(UUID.randomUUID());
        when(consult.getPatient()).thenReturn(patient);
        when(consult.getRequestingProvider()).thenReturn(reqDoc);
        // Reason longer than 80 chars to test truncation
        String longReason = "A".repeat(100);
        when(consult.getReasonForConsult()).thenReturn(longReason);
        when(consult.getUrgency()).thenReturn(ConsultationUrgency.ROUTINE);
        when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = result.stream()
                .filter(i -> "CONSULT_REQUEST".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(item);
        assertEquals("NORMAL", item.getUrgency());
        // truncated subject
        assertTrue(item.getSubject().endsWith("..."));
        assertEquals(83, item.getSubject().length());
    }

    @Test
    void getInboxItems_consultWithNullUrgency_shouldDefaultToNormal() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Consultation consult = mock(Consultation.class);
        when(consult.getId()).thenReturn(UUID.randomUUID());
        when(consult.getPatient()).thenReturn(null);
        when(consult.getRequestingProvider()).thenReturn(null);
        when(consult.getReasonForConsult()).thenReturn("Short");
        when(consult.getUrgency()).thenReturn(null);
        when(consult.getRequestedAt()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(List.of(consult));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = result.stream()
                .filter(i -> "CONSULT_REQUEST".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(item);
        assertEquals("NORMAL", item.getUrgency());
        assertEquals("Short", item.getSubject());
    }

    @Test
    void getInboxItems_consultQueryFails_shouldStillReturnOtherItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenThrow(new RuntimeException("DB error"));
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertNotNull(result);
    }

    @Test
    void getInboxItems_signatureQueryFails_shouldStillReturnOtherItems() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenThrow(new RuntimeException("DB error"));
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(Collections.emptyList());

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertNotNull(result);
    }

    @Test
    void getInboxItems_encounterWithNullPatient_shouldHandleGracefully() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Encounter enc = mock(Encounter.class);
        when(enc.getId()).thenReturn(UUID.randomUUID());
        when(enc.getPatient()).thenReturn(null);
        when(enc.getEncounterDate()).thenReturn(LocalDateTime.now());

        when(chatMessageRepository.countByRecipient_IdAndReadFalse(userId)).thenReturn(0L);
        when(consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(eq(staffId), any(), eq(ConsultationStatus.REQUESTED)))
                .thenReturn(Collections.emptyList());
        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(Collections.emptyList());
        when(encounterRepository.findByStaff_IdAndStatus(eq(staffId), any(), eq(EncounterStatus.IN_PROGRESS)))
                .thenReturn(List.of(enc));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO task = result.stream()
                .filter(i -> "TASK".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(task);
        // patientName should be null when patient is null
        assertEquals(null, task.getPatientName());
    }

    @Test
    void getResultReviewQueue_resultWithNullResultedAt_shouldSortLast() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("T P"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("T");
        lenient().when(patient.getLastName()).thenReturn("P");

        UUID orderId = UUID.randomUUID();
        LabOrder order = mock(LabOrder.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(patient);
        when(order.getLabTestDefinition()).thenReturn(null);
        when(order.getClinicalIndication()).thenReturn(null);

        LabResult result1 = mock(LabResult.class);

        lenient().when(result1.isReleased()).thenReturn(true);
        when(result1.getId()).thenReturn(UUID.randomUUID());
        when(result1.getResultValue()).thenReturn("5");
        when(result1.getResultDate()).thenReturn(null);

        LabResult result2 = mock(LabResult.class);

        lenient().when(result2.isReleased()).thenReturn(true);
        when(result2.getId()).thenReturn(UUID.randomUUID());
        when(result2.getResultValue()).thenReturn("10");
        when(result2.getResultDate()).thenReturn(LocalDateTime.now());

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(orderId, result1, result2);

        List<DoctorResultQueueItemDTO> results = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(2, results.size());
        // result with date should come first, null date last
        assertNotNull(results.get(0).getResultedAt());
    }

    @Test
    void getInboxItems_withPharmacyClarifications_shouldAddHighUrgencyItem() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(prescriptionRepository.countByStaff_IdAndStatus(eq(staffId), any(), eq(PrescriptionStatus.PENDING_CLARIFICATION)))
                .thenReturn(2L);

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO pharmItem = result.stream()
                .filter(i -> "PHARMACY_CLARIFICATION".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(pharmItem);
        assertEquals("HIGH", pharmItem.getUrgency());
        assertEquals("2 prescriptions need clarification", pharmItem.getSubject());
        assertEquals("REVIEW", pharmItem.getActionType());
        assertEquals("Pharmacy", pharmItem.getSource());
    }

    @Test
    void getInboxItems_withSinglePharmacyClarification_shouldUseSingularLabel() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(prescriptionRepository.countByStaff_IdAndStatus(eq(staffId), any(), eq(PrescriptionStatus.PENDING_CLARIFICATION)))
                .thenReturn(1L);

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO pharmItem = result.stream()
                .filter(i -> "PHARMACY_CLARIFICATION".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(pharmItem);
        assertEquals("1 prescription needs clarification", pharmItem.getSubject());
    }

    // ========== Branch coverage: formatSignatureType, unacknowledged null flag, pharmacy ==========

    @Test
    void getResultReviewQueue_unacknowledgedNullFlag_shouldDefaultToAbnormal() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        LabOrder order = mock(LabOrder.class);
        Patient p = mock(Patient.class);
        lenient().when(p.getFullName()).thenReturn("Test Pat"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Test");
        lenient().when(p.getLastName()).thenReturn("Pat");
        when(p.getId()).thenReturn(UUID.randomUUID());
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(p);
        when(order.getId()).thenReturn(UUID.randomUUID());
        LabTestDefinition def = mock(LabTestDefinition.class);
        when(def.getName()).thenReturn("CBC");
        when(order.getLabTestDefinition()).thenReturn(def);

        LabResult result = mock(LabResult.class);

        lenient().when(result.isReleased()).thenReturn(true);
        when(result.getId()).thenReturn(UUID.randomUUID());
        lenient().when(result.getAbnormalFlag()).thenReturn(null);
        lenient().when(result.isAcknowledged()).thenReturn(false);
        when(result.getResultValue()).thenReturn("5.0");
        when(result.getResultDate()).thenReturn(LocalDateTime.now());
        // QA D178: a 5.0 glucose inside its range reads NORMAL, as on the
        // lab-results screen, not "Anormal" because nobody acknowledged it.
        when(labResultMapper.severityFlagOf(result)).thenReturn("NORMAL");

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(order.getId(), result);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(1, queue.size());
        assertEquals("NORMAL", queue.get(0).getAbnormalFlag());
    }

    @Test
    void getResultReviewQueue_qaD178_anUngradedResultIsNotGradedAbnormal() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        LabOrder order = mock(LabOrder.class);
        Patient p = mock(Patient.class);
        lenient().when(p.getFullName()).thenReturn("Test Pat"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Test");
        lenient().when(p.getLastName()).thenReturn("Pat");
        when(p.getId()).thenReturn(UUID.randomUUID());
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(p);
        when(order.getId()).thenReturn(UUID.randomUUID());

        LabResult result = mock(LabResult.class);
        lenient().when(result.isReleased()).thenReturn(true);
        when(result.getId()).thenReturn(UUID.randomUUID());
        when(result.getAbnormalFlag()).thenReturn(null);
        when(result.getResultValue()).thenReturn("14.2");
        when(result.getResultDate()).thenReturn(LocalDateTime.now());
        when(labResultMapper.severityFlagOf(result)).thenReturn("UNSPECIFIED");

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(order.getId(), result);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals("UNSPECIFIED", queue.get(0).getAbnormalFlag());
    }

    @Test
    void getInboxItems_zeroPharmacyClarifications_shouldNotAddItem() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(prescriptionRepository.countByStaff_IdAndStatus(eq(staffId), any(), eq(PrescriptionStatus.PENDING_CLARIFICATION)))
                .thenReturn(0L);

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertTrue(result.stream().noneMatch(i -> "PHARMACY_CLARIFICATION".equals(i.getCategory())));
    }

    @Test
    void getInboxItems_pharmacyQueryFails_shouldContinue() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        when(prescriptionRepository.countByStaff_IdAndStatus(eq(staffId), any(), any()))
                .thenThrow(new RuntimeException("pharmacy error"));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        assertNotNull(result);
    }

    @Test
    void getInboxItems_signatureWithDischargeSummary_shouldFormatLabel() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        DigitalSignature sig = mock(DigitalSignature.class);
        when(sig.getId()).thenReturn(UUID.randomUUID());
        when(sig.getReportType()).thenReturn(SignatureType.DISCHARGE_SUMMARY);
        when(sig.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(List.of(sig));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO signItem = result.stream()
                .filter(i -> "DOCUMENT_TO_SIGN".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(signItem);
        assertTrue(signItem.getSubject().contains("Discharge Summary"));
    }

    @Test
    void getInboxItems_signatureWithLabResult_shouldFormatLabel() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        DigitalSignature sig = mock(DigitalSignature.class);
        when(sig.getId()).thenReturn(UUID.randomUUID());
        when(sig.getReportType()).thenReturn(SignatureType.LAB_RESULT);
        when(sig.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(List.of(sig));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO signItem = result.stream()
                .filter(i -> "DOCUMENT_TO_SIGN".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(signItem);
        assertTrue(signItem.getSubject().contains("Lab Result"));
    }

    @Test
    void getInboxItems_signatureWithImagingReport_shouldFormatLabel() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        DigitalSignature sig = mock(DigitalSignature.class);
        when(sig.getId()).thenReturn(UUID.randomUUID());
        when(sig.getReportType()).thenReturn(SignatureType.IMAGING_REPORT);
        when(sig.getCreatedAt()).thenReturn(LocalDateTime.now());

        when(digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(eq(staffId), any(), eq(SignatureStatus.PENDING)))
                .thenReturn(List.of(sig));

        List<ClinicalInboxItemDTO> result = service.getInboxItems(userId);

        ClinicalInboxItemDTO signItem = result.stream()
                .filter(i -> "DOCUMENT_TO_SIGN".equals(i.getCategory()))
                .findFirst().orElse(null);
        assertNotNull(signItem);
        assertTrue(signItem.getSubject().contains("Imaging Report"));
    }

    @Test
    void getResultReviewQueue_criticalResult_shouldSortFirst() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));

        Patient p = mock(Patient.class);
        lenient().when(p.getFullName()).thenReturn("Sort Test"); // QA D1036: the whole name
        lenient().when(p.getFirstName()).thenReturn("Sort");
        lenient().when(p.getLastName()).thenReturn("Test");
        lenient().when(p.getId()).thenReturn(UUID.randomUUID());

        LabOrder order = mock(LabOrder.class);
        when(order.getStatus()).thenReturn(LabOrderStatus.COMPLETED);
        when(order.getPatient()).thenReturn(p);
        when(order.getId()).thenReturn(UUID.randomUUID());

        LabResult critical = mock(LabResult.class);

        lenient().when(critical.isReleased()).thenReturn(true);
        when(critical.getId()).thenReturn(UUID.randomUUID());
        when(critical.getAbnormalFlag()).thenReturn(AbnormalFlag.CRITICAL);
        lenient().when(critical.getResultDate()).thenReturn(LocalDateTime.now().minusHours(1));

        LabResult normal = mock(LabResult.class);

        lenient().when(normal.isReleased()).thenReturn(true);
        when(normal.getId()).thenReturn(UUID.randomUUID());
        when(normal.getAbnormalFlag()).thenReturn(AbnormalFlag.NORMAL);
        lenient().when(normal.getResultDate()).thenReturn(LocalDateTime.now());

        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(List.of(order));
        stubResults(order.getId(), normal, critical);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(2, queue.size());
        assertEquals("CRITICAL", queue.get(0).getAbnormalFlag());
        assertEquals("NORMAL", queue.get(1).getAbnormalFlag());
    }

    // ========== QA D6001 (r94): bulk reads and the critical tile's count ==========

    private LabOrder reviewableOrder(Patient patient) {
        LabOrder order = mock(LabOrder.class);
        lenient().when(order.getId()).thenReturn(UUID.randomUUID());
        lenient().when(order.getStatus()).thenReturn(LabOrderStatus.RESULTED);
        lenient().when(order.getPatient()).thenReturn(patient);
        return order;
    }

    private LabResult releasedRow(AbnormalFlag flag, boolean paged) {
        LabResult row = mock(LabResult.class);
        lenient().when(row.getId()).thenReturn(UUID.randomUUID());
        lenient().when(row.isReleased()).thenReturn(true);
        lenient().when(row.getAbnormalFlag()).thenReturn(flag);
        lenient().when(row.getResultDate()).thenReturn(LocalDateTime.now());
        lenient().when(row.getCriticalNotifiedAt()).thenReturn(paged ? LocalDateTime.now().minusMinutes(5) : null);
        return row;
    }

    @Test
    void theQueueReadsEveryOrdersResultsInOneQuery_D6001() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        List<LabOrder> orders = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            LabOrder order = reviewableOrder(patient);
            orders.add(order);
            stubResults(order.getId(), releasedRow(AbnormalFlag.NORMAL, false));
        }
        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, ACTING_HOSPITAL_ID)).thenReturn(orders);

        List<DoctorResultQueueItemDTO> queue = service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID);

        assertEquals(5, queue.size());
        verify(labResultRepository, org.mockito.Mockito.times(1)).findWithOrderIdByLabOrderIds(any());
        verify(labResultRepository, never()).findByLabOrder_Id(any());
    }

    /**
     * The tile reads only the orders that still hold an unacknowledged result, in one bulk read, and counts by the
     * panel's rule: graded CRITICAL, or paged as critical with the read-back still owed (graded ABNORMAL here).
     */
    @Test
    void theCriticalCountReadsOnlyOrdersAwaitingAcknowledgementAndKeepsPagedRows_D6001() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        LabOrder critical = reviewableOrder(patient);
        LabOrder paged = reviewableOrder(patient);
        LabOrder abnormal = reviewableOrder(patient);
        stubResults(critical.getId(), releasedRow(AbnormalFlag.CRITICAL, false));
        stubResults(paged.getId(), releasedRow(AbnormalFlag.ABNORMAL, true));
        stubResults(abnormal.getId(), releasedRow(AbnormalFlag.ABNORMAL, false));
        List<UUID> ids = List.of(critical.getId(), paged.getId(), abnormal.getId());
        when(labResultRepository.findOrderIdsAwaitingAcknowledgement(eq(staffId), eq(ACTING_HOSPITAL_ID), any()))
            .thenReturn(ids);
        when(labOrderRepository.findAllById(ids)).thenReturn(List.of(critical, paged, abnormal));

        assertEquals(2, service.countCriticalAwaitingReview(userId, ACTING_HOSPITAL_ID));
        verify(labResultRepository, org.mockito.Mockito.times(1)).findWithOrderIdByLabOrderIds(any());
        verify(labOrderRepository, never()).findByOrderingStaff_IdAndHospital_Id(any(), any());
    }

    /**
     * Review of #1788: the clinician has a role here and no staff record (theirs is at another hospital). The orders
     * they placed here before are still theirs to review; both reads are kept to this hospital.
     */
    @Test
    void theResultsOfEarlierOrdersHereAreShownWithoutAStaffRecordHere() {
        UUID userId = UUID.randomUUID();
        UUID recordElsewhere = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(recordElsewhere));
        when(staffRepository.findByUserIdAndHospitalId(userId, ACTING_HOSPITAL_ID)).thenReturn(Optional.empty());
        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        LabOrder order = reviewableOrder(patient);
        stubResults(order.getId(), releasedRow(AbnormalFlag.CRITICAL, false));
        List<UUID> ids = List.of(order.getId());
        when(labOrderRepository.findByOrderingStaff_IdAndHospital_Id(recordElsewhere, ACTING_HOSPITAL_ID))
            .thenReturn(List.of(order));
        when(labResultRepository.findOrderIdsAwaitingAcknowledgement(eq(recordElsewhere), eq(ACTING_HOSPITAL_ID), any()))
            .thenReturn(ids);
        when(labOrderRepository.findAllById(ids)).thenReturn(List.of(order));
        com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(userId, ACTING_HOSPITAL_ID);
        try {
            assertEquals(1, service.getResultReviewQueue(userId, ACTING_HOSPITAL_ID).size());
            assertEquals(1, service.countCriticalAwaitingReview(userId, ACTING_HOSPITAL_ID));
        } finally {
            com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        }
    }

    @Test
    void theCriticalCountIsZeroWithoutAnOrderAwaitingAcknowledgement_D6001() {
        UUID userId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(staffId));
        when(labResultRepository.findOrderIdsAwaitingAcknowledgement(eq(staffId), eq(ACTING_HOSPITAL_ID), any()))
            .thenReturn(List.of());

        assertEquals(0, service.countCriticalAwaitingReview(userId, ACTING_HOSPITAL_ID));
        assertEquals(0, service.countCriticalAwaitingReview(userId, null));
        verify(labResultRepository, never()).findWithOrderIdByLabOrderIds(any());
    }

    // ========== getInboxItems(): note co-sign queue (P3 #20) ==========

    private Staff stubStaffAtHospital(UUID staffId, UUID hospitalId) {
        Staff staff = stubStaff(staffId);
        Hospital hospital = mock(Hospital.class);
        lenient().when(hospital.getId()).thenReturn(hospitalId);
        lenient().when(staff.getHospital()).thenReturn(hospital);
        return staff;
    }

    private EncounterNote stubPendingCosignNote(UUID authorUserId, String authorName) {
        EncounterNote note = mock(EncounterNote.class);
        lenient().when(note.getId()).thenReturn(UUID.randomUUID());
        lenient().when(note.getSignedAt()).thenReturn(LocalDateTime.now().minusHours(2));
        lenient().when(note.getAuthorName()).thenReturn(authorName);
        if (authorUserId != null) {
            User author = mock(User.class);
            lenient().when(author.getId()).thenReturn(authorUserId);
            lenient().when(note.getAuthor()).thenReturn(author);
        }
        return note;
    }

    @Test
    void getInboxItems_pendingCosignNotes_shouldAddDocumentItems() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenStaffFor(userId, stubStaffAtHospital(UUID.randomUUID(), hospitalId));

        EncounterNote note = stubPendingCosignNote(UUID.randomUUID(), "Resident A");
        Patient patient = mock(Patient.class);
        lenient().when(patient.getId()).thenReturn(UUID.randomUUID());
        lenient().when(patient.getFullName()).thenReturn("Awa Kaboré"); // QA D1036: the whole name
        lenient().when(patient.getFirstName()).thenReturn("Awa");
        lenient().when(patient.getLastName()).thenReturn("Kaboré");
        lenient().when(note.getPatient()).thenReturn(patient);
        when(encounterNoteRepository
            .findByHospital_IdAndRequiresCosignTrueAndCosignedAtIsNullAndSignedAtIsNotNullOrderBySignedAtAsc(hospitalId))
            .thenReturn(List.of(note));

        List<ClinicalInboxItemDTO> items = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = items.stream()
            .filter(i -> "Encounter note awaiting co-signature".equals(i.getSubject()))
            .findFirst()
            .orElseThrow();
        assertEquals("DOCUMENT_TO_SIGN", item.getCategory());
        assertEquals("Resident A", item.getSource());
        assertEquals("Awa Kaboré", item.getPatientName());
        assertEquals("SIGN", item.getActionType());
    }

    @Test
    void getInboxItems_ownPendingCosignNote_shouldBeExcluded() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenStaffFor(userId, stubStaffAtHospital(UUID.randomUUID(), hospitalId));

        // The viewer authored this note — self-cosign is refused by the
        // ceremony, so the queue must not dangle it in front of them.
        EncounterNote ownNote = stubPendingCosignNote(userId, "Me");
        when(encounterNoteRepository
            .findByHospital_IdAndRequiresCosignTrueAndCosignedAtIsNullAndSignedAtIsNotNullOrderBySignedAtAsc(hospitalId))
            .thenReturn(List.of(ownNote));

        List<ClinicalInboxItemDTO> items = service.getInboxItems(userId);

        assertTrue(items.stream()
            .noneMatch(i -> "Encounter note awaiting co-signature".equals(i.getSubject())));
    }

    @Test
    void getInboxItems_cosignNoteWithNullAuthorAndPatient_shouldHandleGracefully() {
        UUID userId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        givenStaffFor(userId, stubStaffAtHospital(UUID.randomUUID(), hospitalId));

        EncounterNote bareNote = stubPendingCosignNote(null, null);
        when(encounterNoteRepository
            .findByHospital_IdAndRequiresCosignTrueAndCosignedAtIsNullAndSignedAtIsNotNullOrderBySignedAtAsc(hospitalId))
            .thenReturn(List.of(bareNote));

        List<ClinicalInboxItemDTO> items = service.getInboxItems(userId);

        ClinicalInboxItemDTO item = items.stream()
            .filter(i -> "Encounter note awaiting co-signature".equals(i.getSubject()))
            .findFirst()
            .orElseThrow();
        assertEquals("Encounter note", item.getSource());
        assertNull(item.getPatientName());
    }

    @Test
    void getInboxItems_staffWithoutHospital_shouldSkipCosignQueue() {
        UUID userId = UUID.randomUUID();
        givenStaffFor(userId, stubStaff(UUID.randomUUID())); // no hospital

        List<ClinicalInboxItemDTO> items = service.getInboxItems(userId);

        assertTrue(items.stream()
            .noneMatch(i -> "Encounter note awaiting co-signature".equals(i.getSubject())));
        org.mockito.Mockito.verifyNoInteractions(encounterNoteRepository);
    }

    /** The results each stubbed order holds, served by the queue's one bulk read. */
    private final java.util.Map<UUID, List<LabResult>> stubbedResults = new java.util.HashMap<>();

    /**
     * The order's results, as the queue reads them: ONE bulk query for every order
     * (findWithOrderIdByLabOrderIds), each row paired with its order's id.
     */
    private void stubResults(UUID orderId, LabResult... rows) {
        stubbedResults.put(orderId, List.of(rows));
        lenient().doAnswer(call -> {
            java.util.Collection<UUID> ids = call.getArgument(0);
            List<Object[]> pairs = new java.util.ArrayList<>();
            for (UUID id : ids) {
                for (LabResult row : stubbedResults.getOrDefault(id, List.of())) {
                    pairs.add(new Object[]{id, row});
                }
            }
            return pairs;
        }).when(labResultRepository).findWithOrderIdByLabOrderIds(any());
    }
}
