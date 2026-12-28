package com.example.hms.service.impl;

import com.example.hms.enums.ReferralSpecialty;
import com.example.hms.enums.ReferralStatus;
import com.example.hms.enums.ReferralType;
import com.example.hms.enums.ReferralUrgency;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.GeneralReferralRequestDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.GeneralReferralRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import java.util.Set;
import static org.mockito.ArgumentMatchers.eq;

@ExtendWith(MockitoExtension.class)
class GeneralReferralServiceImplTest {

    @Mock
    private GeneralReferralRepository referralRepository;
    @Mock
    private com.example.hms.repository.AppointmentRepository appointmentRepository;
    @Mock
    private PatientRepository patientRepository;
    @Mock
    private HospitalRepository hospitalRepository;
    @Mock
    private StaffRepository staffRepository;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private com.example.hms.utility.RoleValidator roleValidator;
    @Mock
    private com.example.hms.service.ReferralEventRecorder eventRecorder;
    @Mock
    private com.example.hms.repository.ReferralEventRepository eventRepository;

    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    /** QA D263: the referred patient is registered at the sending hospital unless a test says otherwise. */
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;

    @Mock private org.springframework.beans.factory.ObjectProvider<com.example.hms.service.AuditEventLogService> auditServiceProvider;
    @Mock private com.example.hms.service.AuditEventLogService auditEventLogService;

    /** QA D1060: the slot rules, stubbed to their 30-minute fallback (SlotPolicyStubs). */
    @org.mockito.Mock
    private com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;

    @InjectMocks
    private GeneralReferralServiceImpl generalReferralService;

    @org.junit.jupiter.api.BeforeEach
    void registeredAndPhysicianByDefault() {
        com.example.hms.testsupport.SlotPolicyStubs.defaultLength(slotPolicy);
        org.mockito.Mockito.lenient().when(registrationRepository.existsByPatientIdAndHospitalId(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // QA D273: a named receiver is a physician unless a test says otherwise.
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // Review of #1739: the receiver is read fresh under the staff lock, active and at the hospital addressed.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
    }

    @Test
    void createReferral_populatesEntitiesAndCalculatesPriorityScore() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID referringProviderId = UUID.randomUUID();
        UUID receivingProviderId = UUID.randomUUID();
        UUID departmentId = UUID.randomUUID();
        UUID referralId = UUID.randomUUID();
        UUID receivingHospitalId = UUID.randomUUID();
        UUID sourceDepartmentId = UUID.randomUUID();

        GeneralReferralRequestDTO request = new GeneralReferralRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setReferringProviderId(referringProviderId);
        request.setReceivingProviderId(receivingProviderId);
        request.setTargetSpecialty(ReferralSpecialty.CARDIOLOGY);
        request.setTargetDepartmentId(departmentId);
        request.setTargetFacilityName("Cardiology Institute");
        request.setReferralType(ReferralType.CONSULTATION);
        request.setUrgency(ReferralUrgency.EMERGENCY);
        request.setReferralReason("Chest pain evaluation");
        request.setClinicalIndication("Abnormal stress test");
        request.setClinicalSummary("Patient with unstable angina");
        request.setCurrentMedications(List.of(Map.of("name", "Aspirin")));
        request.setDiagnoses(List.of(Map.of("code", "I20.0")));
        request.setClinicalQuestion("Is cath indicated?");
        request.setAnticipatedTreatment("Cardiac cath");
        request.setInsuranceAuthNumber("AUTH-123");
        request.setMetadata(Map.of("source", "ED"));
        request.setReceivingHospitalId(receivingHospitalId);
        request.setSourceDepartmentId(sourceDepartmentId);

        Patient patient = buildPatient(patientId, "Alice", "Smith");
        Hospital hospital = buildHospital(hospitalId, "Metro Hospital");
        Hospital receivingHospital = buildHospital(receivingHospitalId, "Cardiology Institute Hospital");
        Staff referringProvider = staffAt(referringProviderId, "Dr. Referrer", hospital, CALLER_ID);
        Staff receivingProvider = staffAt(receivingProviderId, "Dr. Receiver", receivingHospital, UUID.randomUUID());
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
        Department department = buildDepartment(departmentId, "Cardiology");
        department.setHospital(receivingHospital);
        Department sourceDept = buildDepartment(sourceDepartmentId, "Emergency");
        sourceDept.setHospital(hospital);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.findClinicalById(receivingHospitalId)).thenReturn(Optional.of(receivingHospital));
        when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(departmentRepository.findById(sourceDepartmentId)).thenReturn(Optional.of(sourceDept));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(invocation -> {
            GeneralReferral referral = invocation.getArgument(0);
            referral.setId(referralId);
            referral.setCreatedAt(LocalDateTime.now());
            referral.setUpdatedAt(LocalDateTime.now());
            return referral;
        });

        GeneralReferralResponseDTO response = generalReferralService.createReferral(request);

        assertNotNull(response);
        assertEquals(referralId, response.getId());
        assertEquals(ReferralStatus.DRAFT, response.getStatus());
        assertEquals(Integer.valueOf(100), response.getPriorityScore());
        assertEquals("Alice Smith", response.getPatientName());
        assertEquals("Dr. Referrer", response.getReferringProviderName());
        assertEquals("Dr. Receiver", response.getReceivingProviderName());
        assertEquals("Cardiology", response.getTargetDepartmentName());
        assertThat(response.getCurrentMedications()).containsExactly(Map.of("name", "Aspirin"));
        assertEquals(receivingHospitalId, response.getReceivingHospitalId());
        assertEquals("Cardiology Institute Hospital", response.getReceivingHospitalName());
        assertEquals(sourceDepartmentId, response.getSourceDepartmentId());
        assertEquals("Emergency", response.getSourceDepartmentName());

        ArgumentCaptor<GeneralReferral> captor = ArgumentCaptor.forClass(GeneralReferral.class);
        verify(referralRepository).save(captor.capture());
        GeneralReferral saved = captor.getValue();
        assertEquals(ReferralUrgency.EMERGENCY, saved.getUrgency());
        assertEquals("Chest pain evaluation", saved.getReferralReason());
        assertEquals("Cardiac cath", saved.getAnticipatedTreatment());
        assertEquals("AUTH-123", saved.getInsuranceAuthNumber());
        assertNotNull(saved.getReceivingHospital());
        assertEquals(receivingHospitalId, saved.getReceivingHospital().getId());
        assertNotNull(saved.getSourceDepartment());
        assertEquals(sourceDepartmentId, saved.getSourceDepartment().getId());
    }

    @Test
    void createReferral_usesUnscopedPatientLookup() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID referringProviderId = UUID.randomUUID();
        UUID referralId = UUID.randomUUID();

        GeneralReferralRequestDTO request = new GeneralReferralRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setReferringProviderId(referringProviderId);
        request.setReferralType(ReferralType.CONSULTATION);
        request.setUrgency(ReferralUrgency.ROUTINE);
        request.setReferralReason("Cross-hospital referral");

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(buildPatient(patientId, "Cross", "Hospital")));
        Hospital sending = buildHospital(hospitalId, "Hospital A");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(staffAt(referringProviderId, "Dr. Cross", sending, CALLER_ID)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(invocation -> {
            GeneralReferral ref = invocation.getArgument(0);
            ref.setId(referralId);
            ref.setCreatedAt(LocalDateTime.now());
            ref.setUpdatedAt(LocalDateTime.now());
            return ref;
        });

        GeneralReferralResponseDTO response = generalReferralService.createReferral(request);

        assertNotNull(response);
        verify(patientRepository).findByIdUnscoped(patientId);
        verify(patientRepository, never()).findById(patientId);
    }

    @Test
    void createReferral_withoutOptionalHospitalAndDepartment_leavesFieldsNull() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        UUID referringProviderId = UUID.randomUUID();
        UUID referralId = UUID.randomUUID();

        GeneralReferralRequestDTO request = new GeneralReferralRequestDTO();
        request.setPatientId(patientId);
        request.setHospitalId(hospitalId);
        request.setReferringProviderId(referringProviderId);
        request.setReferralType(ReferralType.CONSULTATION);
        request.setUrgency(ReferralUrgency.ROUTINE);
        request.setReferralReason("Follow-up care");
        // receivingHospitalId and sourceDepartmentId deliberately omitted

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(buildPatient(patientId, "Bob", "Jones")));
        Hospital sending = buildHospital(hospitalId, "Main Hospital");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(staffAt(referringProviderId, "Dr. Provider", sending, CALLER_ID)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(invocation -> {
            GeneralReferral ref = invocation.getArgument(0);
            ref.setId(referralId);
            ref.setCreatedAt(LocalDateTime.now());
            ref.setUpdatedAt(LocalDateTime.now());
            return ref;
        });

        GeneralReferralResponseDTO response = generalReferralService.createReferral(request);

        assertNotNull(response);
        assertThat(response.getReceivingHospitalId()).isNull();
        assertThat(response.getReceivingHospitalName()).isNull();
        assertThat(response.getSourceDepartmentId()).isNull();
        assertThat(response.getSourceDepartmentName()).isNull();

        ArgumentCaptor<GeneralReferral> captor = ArgumentCaptor.forClass(GeneralReferral.class);
        verify(referralRepository).save(captor.capture());
        GeneralReferral saved = captor.getValue();
        assertThat(saved.getReceivingHospital()).isNull();
        assertThat(saved.getSourceDepartment()).isNull();
    }

    /** QA D309 (D260): a step is audited as an update of the referral, with its patient, never "Unknown". */
    @Test
    void submitReferral_isAuditedAsAnUpdateKeyedOnThePatient_D309() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);
        when(auditServiceProvider.getIfAvailable()).thenReturn(auditEventLogService);
        signedInAsReferrer(referral);

        generalReferralService.submitReferral(referralId);


        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> captor =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(captor.capture());
        com.example.hms.payload.dto.AuditEventRequestDTO event = captor.getValue();
        assertEquals(com.example.hms.enums.AuditEventType.DATA_UPDATE, event.getEventType());
        assertEquals(referral.getPatient().getId(), event.getPatientId());
        assertEquals("REFERRAL", event.getEntityType());
        assertEquals(referralId.toString(), event.getResourceId());
        assertNotNull(event.getResourceName());
        assertTrue(event.getEventDescription().contains("SUBMIT"));
        assertTrue(event.getEventDescription().contains("DRAFT -> SUBMITTED"));
    }

    /** QA D332: the referring side completing gets a refusal it can read. */
    @Test
    void completeReferral_byTheReferringSide_isRefusedWithAReadableMessage_D332() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setReceivingHospital(buildHospital(UUID.randomUUID(), "Receiving Hospital"));
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(referral.getHospital().getId());

        assertThrows(com.example.hms.exception.ClientSafeAccessDeniedException.class, () ->
            generalReferralService.completeReferral(referralId, "done", null));
        verify(referralRepository, never()).save(any());
    }

    @Test
    void submitReferral_transitionsReferralToSubmittedAndSetsTimestamps() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setUrgency(ReferralUrgency.URGENT);
        signedInAsReferrer(referral);

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.submitReferral(referralId);

        assertEquals(ReferralStatus.SUBMITTED, response.getStatus());
        assertNotNull(referral.getSubmittedAt());
        assertNotNull(referral.getSlaDueAt());
        verify(referralRepository).save(referral);
    }

    // QA D90: a doctor of the sending hospital cannot acknowledge a referral addressed to another hospital.
    @Test
    void acknowledgeReferral_bySendingHospitalOfAnExternalReferral_isRefused() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        Hospital receiving = buildHospital(UUID.randomUUID(), "Receiving Hospital");
        referral.setReceivingHospital(receiving);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(referral.getHospital().getId());

        assertThrows(org.springframework.security.access.AccessDeniedException.class, () ->
            generalReferralService.acknowledgeReferral(referralId, "Ready", UUID.randomUUID()));
        verify(referralRepository, never()).save(any());
    }

    // QA D90: the named receiver must work at the receiving hospital.
    @Test
    void acknowledgeReferral_namingAReceiverFromAnotherHospital_isRefused() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        Hospital receiving = buildHospital(UUID.randomUUID(), "Receiving Hospital");
        referral.setReceivingHospital(receiving);
        referral.setStatus(ReferralStatus.SUBMITTED);
        referral.setSubmittedAt(java.time.LocalDateTime.now());
        UUID providerId = UUID.randomUUID();
        Staff foreign = buildStaff(providerId, "Dr. Elsewhere");
        foreign.setHospital(referral.getHospital());
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(receiving.getId());
        when(staffRepository.findById(providerId)).thenReturn(Optional.of(foreign));

        assertThrows(ResourceNotFoundException.class, () ->
            generalReferralService.acknowledgeReferral(referralId, "Ready", providerId));
        verify(referralRepository, never()).save(any());
    }

    @Test
    void acknowledgeReferral_withUnknownReceivingProvider_throws() {
        UUID referralId = UUID.randomUUID();
        UUID receivingProviderId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () ->
            generalReferralService.acknowledgeReferral(referralId, "Ready", receivingProviderId));
        verifyNoInteractions(departmentRepository);
    }

    @Test
    void completeReferral_updatesCompletionMetadata() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.completeReferral(referralId, "Specialist concluded care", "Follow up with PCP");

        assertEquals(ReferralStatus.COMPLETED, response.getStatus());
        assertEquals("Specialist concluded care", response.getCompletionSummary());
        assertEquals("Follow up with PCP", response.getFollowUpRecommendations());
        assertNotNull(referral.getCompletedAt());
        verify(referralRepository).save(referral);
    }

    @Test
    void scheduleReferral_setsScheduledStatusAndAppointmentFields() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(5);

        com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO request =
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime)
                .location("Clinic 7 — Room 12")
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.scheduleReferral(referralId, request);

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertEquals(appointmentTime, referral.getScheduledAppointmentAt());
        assertEquals("Clinic 7 — Room 12", referral.getAppointmentLocation());
        verify(referralRepository).save(referral);
    }

    @Test
    void scheduleReferral_unknownReferral_throwsNotFound() {
        UUID referralId = UUID.randomUUID();
        com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO request =
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(LocalDateTime.now().plusDays(1))
                .location("X")
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
            () -> generalReferralService.scheduleReferral(referralId, request));
        verify(referralRepository, never()).save(any(GeneralReferral.class));
    }

    @Test
    void startReferral_transitionsToInProgressAndStampsStartedAt() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.SCHEDULED);

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.startReferral(referralId);

        assertEquals(ReferralStatus.IN_PROGRESS, response.getStatus());
        assertNotNull(referral.getStartedAt());
        assertNotNull(response.getStartedAt());
        verify(referralRepository).save(referral);
    }

    @Test
    void rejectReferral_setsRejectedStatusAndStoresReason() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.SUBMITTED);
        com.example.hms.payload.dto.referral.RejectReferralRequestDTO request =
            com.example.hms.payload.dto.referral.RejectReferralRequestDTO.builder()
                .reason("Out of scope for our service")
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.rejectReferral(referralId, request);

        assertEquals(ReferralStatus.REJECTED, response.getStatus());
        assertEquals("Out of scope for our service", referral.getCancellationReason());
        verify(referralRepository).save(referral);
    }

    /** QA D1098: a blank reason passed the required request parameter. */
    @Test
    void cancelReferral_refusesABlankReason_D1098() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        signedInAsReferrer(referral);
        ReferralStatus before = referral.getStatus();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> generalReferralService.cancelReferral(referralId, "  "));

        assertEquals("order.lifecycle.cancelReasonRequired", refused.getMessageKey());
        assertEquals(before, referral.getStatus());
    }

    @Test
    void cancelReferral_marksReferralCancelledAndPersistsReason() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        signedInAsReferrer(referral);

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        generalReferralService.cancelReferral(referralId, "Patient opted for another facility");

        assertEquals(ReferralStatus.CANCELLED, referral.getStatus());
        assertEquals("Patient opted for another facility", referral.getCancellationReason());
        verify(referralRepository).save(referral);
    }

    @Test
    void getReferralsByPatient_returnsDTOsWithMappedNames() {
        UUID patientId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        referral.getPatient().setId(patientId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(referralRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> responses = generalReferralService.getReferralsByPatient(patientId);

        assertEquals(1, responses.size());
        assertEquals(patientId, responses.get(0).getPatientId());
        assertEquals(ReferralStatus.ACKNOWLEDGED, responses.get(0).getStatus());
        verify(referralRepository).findByPatientIdOrderByCreatedAtDesc(patientId);
    }

    @Test
    void getReferralsByReferringProvider_returnsDescendingList() {
        UUID providerId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        referral.getReferringProvider().setId(providerId);

        when(referralRepository.findByReferringProviderIdOrderByCreatedAtDesc(providerId)).thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> responses = generalReferralService.getReferralsByReferringProvider(providerId);

        assertEquals(1, responses.size());
        assertEquals(providerId, responses.get(0).getReferringProviderId());
        verify(referralRepository).findByReferringProviderIdOrderByCreatedAtDesc(providerId);
    }

    @Test
    void getReferralsByReceivingProvider_returnsMappedList() {
        UUID providerId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        Staff receivingProvider = buildStaff(providerId, "Dr. Receiving");
        referral.setReceivingProvider(receivingProvider);

        when(referralRepository.findByReceivingProviderIdOrderByCreatedAtDesc(providerId)).thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> responses = generalReferralService.getReferralsByReceivingProvider(providerId);

        assertEquals(1, responses.size());
        assertEquals(providerId, responses.get(0).getReceivingProviderId());
        assertEquals("Dr. Receiving", responses.get(0).getReceivingProviderName());
        verify(referralRepository).findByReceivingProviderIdOrderByCreatedAtDesc(providerId);
    }

    @Test
    void getReferralsByHospital_withStatusFilterUsesProperRepository() {
        UUID hospitalId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        referral.setHospital(buildHospital(hospitalId, "Metro Hospital"));
        referral.setStatus(ReferralStatus.SUBMITTED);

        when(referralRepository.findByHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED))
            .thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> responses = generalReferralService.getReferralsByHospital(hospitalId, "submitted");

        assertEquals(1, responses.size());
        assertEquals(ReferralStatus.SUBMITTED, responses.get(0).getStatus());
        verify(referralRepository).findByHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED);
    }

    @Test
    void getOverdueReferrals_delegatesToRepositoryAndMapsResults() {
        GeneralReferral overdue = buildReferral(UUID.randomUUID());
        overdue.submit();
        overdue.setSlaDueAt(LocalDateTime.now().minusDays(1));

        when(referralRepository.findOverdueReferrals(any(LocalDateTime.class))).thenReturn(List.of(overdue));

        List<GeneralReferralResponseDTO> responses = generalReferralService.getOverdueReferrals();

        assertEquals(1, responses.size());
        assertEquals(overdue.getId(), responses.get(0).getId());
        assertEquals(Boolean.TRUE, responses.get(0).getIsOverdue());
    }

    private Patient buildPatient(UUID id, String firstName, String lastName) {
        Patient patient = new Patient();
        patient.setId(id);
        patient.setFirstName(firstName);
        patient.setLastName(lastName);
        patient.setEmail(firstName.toLowerCase() + "." + lastName.toLowerCase() + "@example.com");
        patient.setPhoneNumberPrimary("555-1234");
        patient.setDateOfBirth(LocalDate.of(1990, 1, 1));
        return patient;
    }

    private Hospital buildHospital(UUID id, String name) {
        Hospital hospital = new Hospital();
        hospital.setId(id);
        hospital.setName(name);
        hospital.setCode("HOSP-" + id.toString().substring(0, 8));
        hospital.setPhoneNumber("555-0000");
        return hospital;
    }

    private static final UUID CALLER_ID = UUID.randomUUID();

    private Staff staffAt(UUID id, String name, Hospital hospital, UUID userId) {
        Staff staff = buildStaff(id, name);
        staff.setHospital(hospital);
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(userId);
        staff.setUser(user);
        return staff;
    }

    /** QA D205 fixture: a referral request from {@code hospitalId} by the referrer {@code referrerId}. */
    private GeneralReferralRequestDTO d205Request(UUID hospitalId, UUID referrerId) {
        GeneralReferralRequestDTO request = new GeneralReferralRequestDTO();
        request.setPatientId(UUID.randomUUID());
        request.setHospitalId(hospitalId);
        request.setReferringProviderId(referrerId);
        request.setReferralType(ReferralType.CONSULTATION);
        request.setUrgency(ReferralUrgency.ROUTINE);
        request.setReferralReason("QA D205");
        return request;
    }

    /** QA D319: a nurse naming herself as the referring clinician is refused. */
    @Test
    void createReferral_refusesANurseAsTheReferrer_D319() {
        UUID hospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "A");
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        when(patientRepository.findByIdUnscoped(request.getPatientId())).thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(me)).thenReturn(Optional.of(staffAt(me, "Nurse Me", sending, CALLER_ID)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
        when(roleValidator.isDoctor(CALLER_ID, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(referralRepository, never()).save(any());
    }

    @Test
    void createReferral_refusesAReferrerWhoIsNotTheCaller_D205() {
        UUID hospitalId = UUID.randomUUID();
        UUID doctorB = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "A");
        GeneralReferralRequestDTO request = d205Request(hospitalId, doctorB);
        when(patientRepository.findByIdUnscoped(request.getPatientId())).thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(doctorB)).thenReturn(Optional.of(staffAt(doctorB, "Dr B", sending, UUID.randomUUID())));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(referralRepository, never()).save(any());
    }

    @Test
    void createReferral_refusesTheCallerStaffedAtAnotherHospital_D205() {
        UUID hospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        when(patientRepository.findByIdUnscoped(request.getPatientId())).thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(buildHospital(hospitalId, "A")));
        when(staffRepository.findById(me)).thenReturn(Optional.of(staffAt(me, "Me", buildHospital(UUID.randomUUID(), "B"), CALLER_ID)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
    }

    @Test
    void createReferral_refusesAReceiverOutsideTheReceivingHospital_D205() {
        UUID hospitalId = UUID.randomUUID();
        UUID receivingHospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "A");
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        request.setReceivingHospitalId(receivingHospitalId);
        request.setReceivingProviderId(me);
        when(patientRepository.findByIdUnscoped(request.getPatientId())).thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(hospitalRepository.findClinicalById(receivingHospitalId)).thenReturn(Optional.of(buildHospital(receivingHospitalId, "B")));
        when(staffRepository.findById(me)).thenReturn(Optional.of(staffAt(me, "Me", sending, CALLER_ID)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class);
        verify(referralRepository, never()).save(any());
    }

    @Test
    void createReferral_refusesASendingHospitalOtherThanTheActingScope_D205() {
        GeneralReferralRequestDTO request = d205Request(UUID.randomUUID(), UUID.randomUUID());
        when(patientRepository.findByIdUnscoped(request.getPatientId())).thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    private Staff buildStaff(UUID id, String name) {
        Staff staff = new Staff();
        staff.setId(id);
        staff.setName(name);
        return staff;
    }

    private Department buildDepartment(UUID id, String name) {
        Department department = new Department();
        department.setId(id);
        department.setName(name);
        return department;
    }

    /** QA D412: only the referring clinician submits; sign the test in as them. */
    private void signedInAsReferrer(GeneralReferral referral) {
        com.example.hms.model.User referrerUser = new com.example.hms.model.User();
        referrerUser.setId(CALLER_ID);
        referral.getReferringProvider().setUser(referrerUser);
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
    }

    private GeneralReferral buildReferral(UUID referralId) {
        GeneralReferral referral = new GeneralReferral();
        referral.setId(referralId);
        referral.setPatient(buildPatient(UUID.randomUUID(), "John", "Doe"));
        referral.setHospital(buildHospital(UUID.randomUUID(), "Central Hospital"));
        referral.setReferringProvider(buildStaff(UUID.randomUUID(), "Dr. Referrer"));
        referral.setTargetSpecialty(ReferralSpecialty.CARDIOLOGY);
        referral.setReferralType(ReferralType.CONSULTATION);
        referral.setStatus(ReferralStatus.DRAFT);
        referral.setUrgency(ReferralUrgency.PRIORITY);
        referral.setReferralReason("Follow-up care");
        return referral;
    }

    @Test
    void toResponse_mapsReceivingHospitalAndSourceDepartment() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        UUID receivingHospId = UUID.randomUUID();
        UUID sourceDeptId = UUID.randomUUID();
        referral.setReceivingHospital(buildHospital(receivingHospId, "Destination Hospital"));
        referral.setSourceDepartment(buildDepartment(sourceDeptId, "ICU"));
        referral.setCreatedAt(LocalDateTime.now());
        referral.setUpdatedAt(LocalDateTime.now());

        when(referralRepository.findByPatientIdOrderByCreatedAtDesc(referral.getPatient().getId()))
            .thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> results =
            generalReferralService.getReferralsByPatient(referral.getPatient().getId());

        assertEquals(1, results.size());
        GeneralReferralResponseDTO dto = results.get(0);
        assertEquals(receivingHospId, dto.getReceivingHospitalId());
        assertEquals("Destination Hospital", dto.getReceivingHospitalName());
        assertEquals(sourceDeptId, dto.getSourceDepartmentId());
        assertEquals("ICU", dto.getSourceDepartmentName());
    }

    /**
     * QA D889: /referrals printed r.patientMrn under the patient's name and the
     * response had no such field, so the line was blank. It carries the MRN at
     * the referring hospital, else at the receiving one, never another's.
     */
    @Test
    void d889_theResponseCarriesThePatientsMrnAtTheReferringHospital() {
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        Hospital receiving = buildHospital(UUID.randomUUID(), "Destination Hospital");
        referral.setReceivingHospital(receiving);
        Patient patient = referral.getPatient();
        Hospital third = buildHospital(UUID.randomUUID(), "Third Hospital");
        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(
            registration(patient, third, "MRN-THIRD"),
            registration(patient, referral.getHospital(), "MRN-A-0042"))));
        when(referralRepository.findByPatientIdOrderByCreatedAtDesc(patient.getId())).thenReturn(List.of(referral));

        GeneralReferralResponseDTO dto = generalReferralService.getReferralsByPatient(patient.getId()).get(0);

        assertEquals("MRN-A-0042", dto.getPatientMrn());

        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(registration(patient, receiving, "MRN-B-7"))));
        assertEquals("MRN-B-7", generalReferralService.getReferralsByPatient(patient.getId()).get(0).getPatientMrn());

        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(registration(patient, third, "MRN-THIRD"))));
        assertThat(generalReferralService.getReferralsByPatient(patient.getId()).get(0).getPatientMrn()).isNull();
    }

    /**
     * #965 review: the receiving hospital's list of incoming referrals showed
     * the referring hospital's MRN under the patient's name although the
     * patient has an MRN at the receiving hospital, the one acting.
     */
    @Test
    void d889_anIncomingReferralShowsTheMrnAtTheReadersHospital() {
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        referral.setStatus(ReferralStatus.SUBMITTED);
        referral.setSubmittedAt(LocalDateTime.now());
        Hospital receiving = buildHospital(UUID.randomUUID(), "Destination Hospital");
        referral.setReceivingHospital(receiving);
        Patient patient = referral.getPatient();
        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(
            registration(patient, referral.getHospital(), "MRN-A-0042"),
            registration(patient, receiving, "MRN-B-7"))));
        when(roleValidator.requireActiveHospitalId()).thenReturn(receiving.getId());
        when(roleValidator.getCurrentHospitalId()).thenReturn(receiving.getId());
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(receiving.getId())).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(receiving.getId()))
            .thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> incoming = generalReferralService.getReferralsByHospital(receiving.getId(), null);

        assertThat(incoming).hasSize(1);
        assertEquals("MRN-B-7", incoming.get(0).getPatientMrn());

        // Path re-verified: no MRN at the reader's hospital → the referring one's.
        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(
            registration(patient, referral.getHospital(), "MRN-A-0042"))));
        assertEquals("MRN-A-0042",
            generalReferralService.getReferralsByHospital(receiving.getId(), null).get(0).getPatientMrn());

        // The sending side reads its own MRN, not the receiving one's.
        UUID sendingId = referral.getHospital().getId();
        when(roleValidator.requireActiveHospitalId()).thenReturn(sendingId);
        when(roleValidator.getCurrentHospitalId()).thenReturn(sendingId);
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(sendingId)).thenReturn(List.of(referral));
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(sendingId)).thenReturn(List.of());
        patient.setHospitalRegistrations(new java.util.HashSet<>(List.of(
            registration(patient, referral.getHospital(), "MRN-A-0042"),
            registration(patient, receiving, "MRN-B-7"))));
        assertEquals("MRN-A-0042",
            generalReferralService.getReferralsByHospital(sendingId, null).get(0).getPatientMrn());
    }

    private static com.example.hms.model.PatientHospitalRegistration registration(Patient patient, Hospital hospital,
                                                                                 String mrn) {
        com.example.hms.model.PatientHospitalRegistration reg = new com.example.hms.model.PatientHospitalRegistration();
        reg.setId(UUID.randomUUID());
        reg.setPatient(patient);
        reg.setHospital(hospital);
        reg.setMrn(mrn);
        return reg;
    }

    // ── Tenant isolation tests ──

    @Test
    void getReferralsByPatient_scopedToHospital() {
        UUID patientId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        // E9 #59b — the scope is the policy's readable set.
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(activeHospId))).thenReturn(Set.of(activeHospId));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(activeHospId)))
            .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = generalReferralService.getReferralsByPatient(patientId);
        assertThat(result).isEmpty();
        verify(referralRepository).findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(activeHospId));
    }

    @Test
    void getReferralsByPatient_receivingHospitalListAgreesWithByIdRead_D623() {
        // QA D623/D652: as DOCTOR_B, GET /referrals/patient/{A3} listed hospital
        // A's DRAFT, and GET /referrals/{id} on it returned 404. Same rule now.
        UUID patientId = UUID.randomUUID();
        UUID hospA = UUID.randomUUID();
        UUID hospB = UUID.randomUUID();
        GeneralReferral draft = buildReferral(UUID.randomUUID());
        draft.getPatient().setId(patientId);
        draft.setHospital(buildHospital(hospA, "R9 Hopital A2"));
        draft.setReceivingHospital(buildHospital(hospB, "R9 Hopital B"));
        GeneralReferral sent = buildReferral(UUID.randomUUID());
        sent.getPatient().setId(patientId);
        sent.setHospital(buildHospital(hospA, "R9 Hopital A2"));
        sent.setReceivingHospital(buildHospital(hospB, "R9 Hopital B"));
        sent.setStatus(ReferralStatus.SUBMITTED);
        sent.setSubmittedAt(LocalDateTime.now());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospB);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospB))).thenReturn(Set.of(hospA, hospB));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(hospA, hospB)))
            .thenReturn(List.of(draft, sent));
        when(referralRepository.findById(draft.getId())).thenReturn(Optional.of(draft));

        List<GeneralReferralResponseDTO> listed = generalReferralService.getReferralsByPatient(patientId);

        assertThat(listed).extracting(GeneralReferralResponseDTO::getId).containsExactly(sent.getId());
        UUID draftId = draft.getId();
        assertThrows(ResourceNotFoundException.class, () -> generalReferralService.getReferral(draftId));
    }

    @Test
    void getReferral_thirdHospitalSentReferralTheListShowsOpensById_butNoWrite_D652() {
        // A sent referral from A to C, listed at B on the treatment relationship,
        // must open by id at B; reading across is still not acting across.
        UUID patientId = UUID.randomUUID();
        UUID hospA = UUID.randomUUID();
        UUID hospB = UUID.randomUUID();
        GeneralReferral sent = buildReferral(UUID.randomUUID());
        sent.getPatient().setId(patientId);
        sent.setHospital(buildHospital(hospA, "R9 Hopital A2"));
        sent.setReceivingHospital(buildHospital(UUID.randomUUID(), "R9 Hopital C"));
        sent.setStatus(ReferralStatus.SUBMITTED);
        sent.setSubmittedAt(LocalDateTime.now());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospB);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospB))).thenReturn(Set.of(hospA, hospB));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(hospA, hospB)))
            .thenReturn(List.of(sent));
        when(referralRepository.findById(sent.getId())).thenReturn(Optional.of(sent));

        assertThat(generalReferralService.getReferralsByPatient(patientId))
            .extracting(GeneralReferralResponseDTO::getId).containsExactly(sent.getId());
        assertThat(generalReferralService.getReferral(sent.getId()).getId()).isEqualTo(sent.getId());
        UUID sentId = sent.getId();
        assertThrows(ResourceNotFoundException.class, () -> generalReferralService.cancelReferral(sentId, "x"));
    }

    @Test
    void getReferralsByPatient_sendingHospitalStillListsItsOwnDraft() {
        UUID patientId = UUID.randomUUID();
        UUID hospA = UUID.randomUUID();
        GeneralReferral draft = buildReferral(UUID.randomUUID());
        draft.getPatient().setId(patientId);
        draft.setHospital(buildHospital(hospA, "R9 Hopital A2"));

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospA);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospA))).thenReturn(Set.of(hospA));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(hospA)))
            .thenReturn(List.of(draft));

        assertThat(generalReferralService.getReferralsByPatient(patientId))
            .extracting(GeneralReferralResponseDTO::getId).containsExactly(draft.getId());
    }

    @Test
    void getReferralsByReferringProvider_scopedToHospital() {
        UUID providerId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByReferringProviderIdAndHospitalIdOrderByCreatedAtDesc(providerId, activeHospId))
            .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = generalReferralService.getReferralsByReferringProvider(providerId);
        assertThat(result).isEmpty();
        verify(referralRepository).findByReferringProviderIdAndHospitalIdOrderByCreatedAtDesc(providerId, activeHospId);
    }

    @Test
    void getReferralsByReceivingProvider_scopedToHospital() {
        UUID providerId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByReceivingProviderIdAndHospitalIdOrderByCreatedAtDesc(providerId, activeHospId))
            .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = generalReferralService.getReferralsByReceivingProvider(providerId);
        assertThat(result).isEmpty();
        verify(referralRepository).findByReceivingProviderIdAndHospitalIdOrderByCreatedAtDesc(providerId, activeHospId);
    }

    @Test
    void getReferralsByHospital_scopedOverridesHospitalParam() {
        UUID paramHospitalId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(activeHospId))
            .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = generalReferralService.getReferralsByHospital(paramHospitalId, null);
        assertThat(result).isEmpty();
        verify(referralRepository).findByHospitalIdOrderByCreatedAtDesc(activeHospId);
    }

    @Test
    void getReferralsByHospital_scopedWithStatus() {
        UUID activeHospId = UUID.randomUUID();        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByHospitalIdAndStatusOrderByCreatedAtDesc(activeHospId, ReferralStatus.SUBMITTED))
            .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = generalReferralService.getReferralsByHospital(UUID.randomUUID(), "submitted");
        assertThat(result).isEmpty();
        verify(referralRepository).findByHospitalIdAndStatusOrderByCreatedAtDesc(activeHospId, ReferralStatus.SUBMITTED);
    }

    @Test
    void getReferralsByHospital_includesIncomingReferrals() {
        UUID hospitalId = UUID.randomUUID();
        UUID incomingReferralId = UUID.randomUUID();

        GeneralReferral incoming = buildReferral(incomingReferralId);
        incoming.setStatus(ReferralStatus.SUBMITTED);
        incoming.setReceivingHospital(buildHospital(hospitalId, "My Hospital"));

        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of(incoming));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(hospitalId, null);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getId()).isEqualTo(incomingReferralId);
        verify(referralRepository).findByReceivingHospitalIdOrderByCreatedAtDesc(hospitalId);
    }

    @Test
    void getReferralsByHospital_deduplicatesReferralPresentInBothOutgoingAndIncoming() {
        UUID hospitalId = UUID.randomUUID();
        UUID sharedReferralId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(sharedReferralId);
        referral.setStatus(ReferralStatus.SUBMITTED);
        referral.setCreatedAt(LocalDateTime.now());

        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of(referral));
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(hospitalId, null);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getId()).isEqualTo(sharedReferralId);
    }

    @Test
    void getReferralsByHospital_scopedIncludesIncomingViaReceivingHospitalQuery() {
        UUID activeHospId = UUID.randomUUID();
        UUID incomingReferralId = UUID.randomUUID();

        GeneralReferral incoming = buildReferral(incomingReferralId);
        incoming.setStatus(ReferralStatus.SUBMITTED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(activeHospId)).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(activeHospId)).thenReturn(List.of(incoming));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(UUID.randomUUID(), null);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getId()).isEqualTo(incomingReferralId);
        verify(referralRepository).findByReceivingHospitalIdOrderByCreatedAtDesc(activeHospId);
    }

    @Test
    void getReferralsByHospital_excludesDraftIncomingReferrals() {
        UUID hospitalId = UUID.randomUUID();
        UUID draftIncomingId = UUID.randomUUID();

        GeneralReferral draftIncoming = buildReferral(draftIncomingId);
        // status defaults to DRAFT — should be filtered from incoming

        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of(draftIncoming));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(hospitalId, null);

        assertThat(results).isEmpty();
    }

    // ── getReferralsByHospital incoming + status ─────────────────────────

    @Test
    void getReferralsByHospital_statusFilter_includesIncomingReferrals() {
        UUID hospitalId = UUID.randomUUID();
        UUID incomingId = UUID.randomUUID();

        GeneralReferral incoming = buildReferral(incomingId);
        incoming.setStatus(ReferralStatus.SUBMITTED);

        when(referralRepository.findByHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED))
            .thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED))
            .thenReturn(List.of(incoming));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(hospitalId, "submitted");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getId()).isEqualTo(incomingId);
        verify(referralRepository).findByReceivingHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED);
    }

    @Test
    void getReferralsByHospital_scopedStatusFilter_includesIncomingReferrals() {
        UUID activeHospId = UUID.randomUUID();
        UUID incomingId = UUID.randomUUID();

        GeneralReferral incoming = buildReferral(incomingId);
        incoming.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByHospitalIdAndStatusOrderByCreatedAtDesc(activeHospId, ReferralStatus.ACKNOWLEDGED))
            .thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdAndStatusOrderByCreatedAtDesc(activeHospId, ReferralStatus.ACKNOWLEDGED))
            .thenReturn(List.of(incoming));

        List<GeneralReferralResponseDTO> results = generalReferralService.getReferralsByHospital(UUID.randomUUID(), "acknowledged");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getId()).isEqualTo(incomingId);
        verify(referralRepository).findByReceivingHospitalIdAndStatusOrderByCreatedAtDesc(activeHospId, ReferralStatus.ACKNOWLEDGED);
    }

    // ── getAllReferrals ───────────────────────────────────────────────────

    @Test
    void getAllReferrals_unscopedNoStatus_delegatesToFindAll() {
        GeneralReferral referral = buildReferral(UUID.randomUUID());

        when(referralRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> results = generalReferralService.getAllReferrals(null);

        assertThat(results).hasSize(1);
        verify(referralRepository).findAllByOrderByCreatedAtDesc();
    }

    @Test
    void getAllReferrals_unscopedWithStatus_delegatesToFindByStatus() {
        GeneralReferral referral = buildReferral(UUID.randomUUID());
        referral.setStatus(ReferralStatus.SUBMITTED);

        when(referralRepository.findByStatusOrderByCreatedAtDesc(ReferralStatus.SUBMITTED))
            .thenReturn(List.of(referral));

        List<GeneralReferralResponseDTO> results = generalReferralService.getAllReferrals("submitted");

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getStatus()).isEqualTo(ReferralStatus.SUBMITTED);
        verify(referralRepository).findByStatusOrderByCreatedAtDesc(ReferralStatus.SUBMITTED);
    }

    @Test
    void getAllReferrals_scoped_delegatesToGetReferralsByHospital() {
        UUID activeHospId = UUID.randomUUID();

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(activeHospId)).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(activeHospId)).thenReturn(List.of());

        List<GeneralReferralResponseDTO> results = generalReferralService.getAllReferrals(null);

        assertThat(results).isEmpty();
        verify(referralRepository).findByHospitalIdOrderByCreatedAtDesc(activeHospId);
    }

    // ── getOverdueReferrals scoped ───────────────────────────────────────

    @Test
    void getOverdueReferrals_scopedDelegatesToHospitalRepository() {
        UUID activeHospId = UUID.randomUUID();
        GeneralReferral overdue = buildReferral(UUID.randomUUID());
        overdue.submit();
        overdue.setSlaDueAt(LocalDateTime.now().minusDays(1));

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findOverdueReferralsByHospital(any(UUID.class), any(LocalDateTime.class)))
            .thenReturn(List.of(overdue));

        List<GeneralReferralResponseDTO> results = generalReferralService.getOverdueReferrals();

        assertThat(results).hasSize(1);
        assertThat(results.get(0).getIsOverdue()).isTrue();
        verify(referralRepository).findOverdueReferralsByHospital(any(UUID.class), any(LocalDateTime.class));
    }

    // ── findReferral access-control conditions ───────────────────────────

    @Test
    void findReferral_scopedUserIsSendingHospital_allowsAccess() {
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(buildHospital(activeHospId, "Sending Hospital"));
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        // completeReferral calls findReferral internally
        GeneralReferralResponseDTO result = generalReferralService.completeReferral(referralId, "Done", null);

        assertNotNull(result);
        assertEquals(referralId, result.getId());
    }

    @Test
    void findReferral_scopedUserIsReceivingHospital_allowsAccess() {
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();
        UUID otherHospId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(buildHospital(otherHospId, "Sending Hospital"));
        referral.setReceivingHospital(buildHospital(activeHospId, "Receiving Hospital"));
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO result = generalReferralService.completeReferral(referralId, "Done", null);

        assertNotNull(result);
    }

    @Test
    void findReferral_scopedUserIsNeitherHospital_throwsNotFound() {
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();
        UUID sendingHospId = UUID.randomUUID();
        UUID receivingHospId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(buildHospital(sendingHospId, "Sending Hospital"));
        referral.setReceivingHospital(buildHospital(receivingHospId, "Receiving Hospital"));

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        assertThrows(ResourceNotFoundException.class,
            () -> generalReferralService.completeReferral(referralId, "Done", null));
    }

    @Test
    void findReferral_scopedHospitalNullButReceivingMatches_allowsAccess() {
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(null);  // hospital is null — isSendingHospital evaluates to false safely
        referral.setReceivingHospital(buildHospital(activeHospId, "Receiving Hospital"));
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO result = generalReferralService.completeReferral(referralId, "Done", null);

        assertNotNull(result);
    }

    @Test
    void findReferral_scopedBothHospitalsNullThrowsNotFound() {
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();

        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(null);
        referral.setReceivingHospital(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        assertThrows(ResourceNotFoundException.class,
            () -> generalReferralService.completeReferral(referralId, "Done", null));
    }

    @Test
    void getReferralEventsReturnsChronologicalTimeline() {
        // Cover the new getReferralEvents path + the toEventResponse mapper:
        // findReferral validates scope first, then the repository is queried in
        // chronological order, and each row is mapped to a DTO with all fields.
        UUID referralId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setHospital(buildHospital(activeHospId, "Active Hospital"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        com.example.hms.model.ReferralEvent submit = com.example.hms.model.ReferralEvent.builder()
            .id(UUID.randomUUID())
            .referralId(referralId)
            .eventType(com.example.hms.enums.ReferralEventType.SUBMIT)
            .fromStatus(ReferralStatus.DRAFT)
            .toStatus(ReferralStatus.SUBMITTED)
            .actorUsername("dr.amy@hms.test")
            .actorLabel("USER")
            .note(null)
            .recordedAt(LocalDateTime.of(2026, 5, 1, 10, 0))
            .build();
        com.example.hms.model.ReferralEvent expire = com.example.hms.model.ReferralEvent.builder()
            .id(UUID.randomUUID())
            .referralId(referralId)
            .eventType(com.example.hms.enums.ReferralEventType.EXPIRE)
            .fromStatus(ReferralStatus.SUBMITTED)
            .toStatus(ReferralStatus.EXPIRED)
            .actorUsername(null)
            .actorLabel("SYSTEM:scheduler")
            .note("auto-expired")
            .recordedAt(LocalDateTime.of(2026, 5, 1, 11, 0))
            .build();
        when(eventRepository.findByReferralIdOrderByRecordedAtAsc(referralId))
            .thenReturn(java.util.List.of(submit, expire));

        java.util.List<com.example.hms.payload.dto.referral.ReferralEventResponseDTO> result =
            generalReferralService.getReferralEvents(referralId);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getEventType())
            .isEqualTo(com.example.hms.enums.ReferralEventType.SUBMIT);
        assertThat(result.get(0).getActorLabel()).isEqualTo("USER");
        assertThat(result.get(0).getActorUsername()).isEqualTo("dr.amy@hms.test");
        assertThat(result.get(0).getFromStatus()).isEqualTo(ReferralStatus.DRAFT);
        assertThat(result.get(0).getToStatus()).isEqualTo(ReferralStatus.SUBMITTED);
        assertThat(result.get(1).getEventType())
            .isEqualTo(com.example.hms.enums.ReferralEventType.EXPIRE);
        assertThat(result.get(1).getActorLabel()).isEqualTo("SYSTEM:scheduler");
        assertThat(result.get(1).getActorUsername()).isNull();
        assertThat(result.get(1).getNote()).isEqualTo("auto-expired");
        assertThat(result.get(1).getRecordedAt()).isEqualTo(LocalDateTime.of(2026, 5, 1, 11, 0));
    }

    @Test
    void getReferralEventsThrowsWhenReferralOutOfScope() {
        // The events list must not leak — findReferral runs first, so a missing
        // referral never even hits the events repository.
        UUID referralId = UUID.randomUUID();
        when(referralRepository.findById(referralId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
            () -> generalReferralService.getReferralEvents(referralId));

        // Critically: the events repo must NOT be hit when the parent is missing.
        verify(eventRepository, never()).findByReferralIdOrderByRecordedAtAsc(any(UUID.class));
    }

    // ── Referral -> Appointment linkage (P2 #12) ──────────────────────────
    // Scheduling stored scheduledAppointmentAt plus a free-text location and
    // created no Appointment row, so a "booked" referral was invisible to the
    // receiving provider's calendar, reception check-in, the V112 reminder
    // sweep and utilisation reporting. The referral said booked; the schedule
    // disagreed.

    @Test
    void scheduleReferral_createsAndLinksAnAppointmentWhenTheTargetIsKnown() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        com.example.hms.model.UserRoleHospitalAssignment assignment =
            com.example.hms.model.UserRoleHospitalAssignment.builder().build();
        assignment.setId(UUID.randomUUID());
        com.example.hms.model.Staff provider = com.example.hms.model.Staff.builder()
            .assignment(assignment)
            .build();
        provider.setId(UUID.randomUUID());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());

        referral.setReceivingProvider(provider);
        referral.setTargetDepartment(department);

        // #948 review: the referral time is the hospital's wall clock and is
        // booked as such. 10:00 must become a 10:00 appointment, not the UTC
        // time of day (the portal briefly sent UTC, booking 10:00 New York at
        // 14:00 on the calendar, the check-in list and the reminders).
        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(5)
            .withHour(10).withMinute(0).withSecond(0).withNano(0);
        com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO request =
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime)
                .location("Clinic 7")
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);
        when(appointmentRepository.save(any(com.example.hms.model.Appointment.class)))
            .thenAnswer(invocation -> {
                com.example.hms.model.Appointment saved = invocation.getArgument(0);
                saved.setId(UUID.randomUUID());
                return saved;
            });

        GeneralReferralResponseDTO response =
            generalReferralService.scheduleReferral(referralId, request);

        org.mockito.ArgumentCaptor<com.example.hms.model.Appointment> captor =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.Appointment.class);
        verify(appointmentRepository).save(captor.capture());
        com.example.hms.model.Appointment created = captor.getValue();

        assertEquals(appointmentTime.toLocalDate(), created.getAppointmentDate());
        assertEquals(java.time.LocalTime.of(10, 0), created.getStartTime());
        assertEquals(java.time.LocalTime.of(10, 0).plusMinutes(30), created.getEndTime());
        assertEquals(com.example.hms.enums.AppointmentStatus.SCHEDULED, created.getStatus());
        assertEquals(provider, created.getStaff());
        assertEquals(department, created.getDepartment());
        assertNotNull(response.getAppointmentId());
        assertEquals(created.getId(), referral.getAppointment().getId());
    }

    /** QA D1013 (sibling): a provider already booked then is not double-booked; the referral still schedules. */
    @Test
    void scheduleReferral_aProviderAlreadyBookedThenGetsNoSecondAppointment_D1013() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        com.example.hms.model.UserRoleHospitalAssignment assignment =
            com.example.hms.model.UserRoleHospitalAssignment.builder().build();
        assignment.setId(UUID.randomUUID());
        com.example.hms.model.Staff provider = com.example.hms.model.Staff.builder().assignment(assignment).build();
        provider.setId(UUID.randomUUID());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());
        referral.setReceivingProvider(provider);
        referral.setTargetDepartment(department);
        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(5)
            .withHour(10).withMinute(0).withSecond(0).withNano(0);
        com.example.hms.model.Appointment existing = com.example.hms.model.Appointment.builder()
            .staff(provider).appointmentDate(appointmentTime.toLocalDate())
            .startTime(java.time.LocalTime.of(10, 15)).endTime(java.time.LocalTime.of(10, 45))
            .status(com.example.hms.enums.AppointmentStatus.SCHEDULED).build();
        existing.setId(UUID.randomUUID());
        when(appointmentRepository.findByStaff_IdAndAppointmentDate(provider.getId(), appointmentTime.toLocalDate()))
            .thenReturn(List.of(existing));
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.scheduleReferral(referralId,
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime).location("Clinic 7").build());

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertNull(response.getAppointmentId());
        verify(appointmentRepository, never()).save(any(com.example.hms.model.Appointment.class));
    }

    @Test
    void scheduleReferral_inactiveDepartmentDoesNotCreateAnAppointment() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        com.example.hms.model.UserRoleHospitalAssignment assignment =
            com.example.hms.model.UserRoleHospitalAssignment.builder().build();
        assignment.setId(UUID.randomUUID());
        com.example.hms.model.Staff provider = com.example.hms.model.Staff.builder().assignment(assignment).build();
        provider.setId(UUID.randomUUID());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());
        department.setActive(false);
        referral.setReceivingProvider(provider);
        referral.setTargetDepartment(department);
        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(5)
            .withHour(10).withMinute(0).withSecond(0).withNano(0);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.scheduleReferral(referralId,
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime).location("Clinic 7").build());

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertNull(response.getAppointmentId());
        verify(appointmentRepository, never()).save(any(com.example.hms.model.Appointment.class));
    }

    /** Approved leave blocks every new booking: the referral still schedules, with no appointment inside it. */
    @Test
    void scheduleReferral_aProviderOnApprovedLeaveThenGetsNoAppointment() {
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        com.example.hms.model.UserRoleHospitalAssignment assignment =
            com.example.hms.model.UserRoleHospitalAssignment.builder().build();
        assignment.setId(UUID.randomUUID());
        com.example.hms.model.Staff provider = com.example.hms.model.Staff.builder().assignment(assignment).build();
        provider.setId(UUID.randomUUID());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());
        referral.setReceivingProvider(provider);
        referral.setTargetDepartment(department);
        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(5)
            .withHour(10).withMinute(0).withSecond(0).withNano(0);
        // The leave is read at the hospital the visit would be at, over the visit's own time.
        when(slotPolicy.onApprovedLeave(org.mockito.ArgumentMatchers.eq(provider.getId()),
            org.mockito.ArgumentMatchers.eq(referral.getHospital().getId()),
            org.mockito.ArgumentMatchers.eq(appointmentTime), any())).thenReturn(true);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response = generalReferralService.scheduleReferral(referralId,
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime).location("Clinic 7").build());

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertNull(response.getAppointmentId());
        verify(appointmentRepository, never()).save(any(com.example.hms.model.Appointment.class));
    }

    @Test
    void scheduleReferral_withoutAReceivingProviderStillSchedules() {
        // The commonest referral there is: out to an external facility, no known
        // provider or department. Appointment requires staff, department AND
        // assignment, all NOT NULL — so refusing to schedule here would break
        // the majority case to serve the minority one.
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        referral.setReceivingProvider(null);
        referral.setTargetDepartment(null);

        LocalDateTime appointmentTime = LocalDateTime.now().plusDays(3);
        com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO request =
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(appointmentTime)
                .location("St Mary's, external")
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);

        GeneralReferralResponseDTO response =
            generalReferralService.scheduleReferral(referralId, request);

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertEquals("St Mary's, external", referral.getAppointmentLocation());
        assertNull(response.getAppointmentId());
        verify(appointmentRepository, never())
            .save(any(com.example.hms.model.Appointment.class));
    }

    @Test
    void scheduleReferral_appointmentFailureDoesNotBlockTheReferral() {
        // The referral is the clinical record; the appointment is a convenience
        // built on top of it. Losing the convenience must not lose the record.
        UUID referralId = UUID.randomUUID();
        GeneralReferral referral = buildReferral(referralId);
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);

        com.example.hms.model.UserRoleHospitalAssignment assignment =
            com.example.hms.model.UserRoleHospitalAssignment.builder().build();
        assignment.setId(UUID.randomUUID());
        com.example.hms.model.Staff provider = com.example.hms.model.Staff.builder()
            .assignment(assignment)
            .build();
        provider.setId(UUID.randomUUID());
        com.example.hms.model.Department department = new com.example.hms.model.Department();
        department.setId(UUID.randomUUID());
        referral.setReceivingProvider(provider);
        referral.setTargetDepartment(department);

        com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO request =
            com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO.builder()
                .appointmentTime(LocalDateTime.now().plusDays(2))
                .build();

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(referral)).thenReturn(referral);
        when(appointmentRepository.save(any(com.example.hms.model.Appointment.class)))
            .thenThrow(new RuntimeException("slot conflict"));

        GeneralReferralResponseDTO response =
            generalReferralService.scheduleReferral(referralId, request);

        assertEquals(ReferralStatus.SCHEDULED, response.getStatus());
        assertNull(response.getAppointmentId());
    }

    // ── QA D263: a referral is for a patient the sending hospital registered ──

    @Test
    void createReferral_forAPatientRegisteredOnlyElsewhere_isNotFound_D263() {
        UUID hospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "B");
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        when(patientRepository.findByIdUnscoped(request.getPatientId()))
            .thenReturn(Optional.of(buildPatient(request.getPatientId(), "Awa", "Ouedraogo")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        // The patient is registered at hospital A only.
        when(registrationRepository.existsByPatientIdAndHospitalId(request.getPatientId(), hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(referralRepository, never()).save(any());
    }

    // ── QA D273: the receiving provider of a referral is a physician ──

    @Test
    void createReferral_refusesANurseAsTheReceivingProvider_D273() {
        UUID hospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        UUID nurseStaffId = UUID.randomUUID();
        UUID nurseUserId = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "A");
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        request.setReceivingProviderId(nurseStaffId);
        when(patientRepository.findByIdUnscoped(request.getPatientId()))
            .thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(me)).thenReturn(Optional.of(staffAt(me, "Me", sending, CALLER_ID)));
        when(staffRepository.findById(nurseStaffId)).thenReturn(Optional.of(staffAt(nurseStaffId, "Nurse", sending, nurseUserId)));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);
        when(roleValidator.isDoctor(nurseUserId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class)
            .hasMessageContaining("generalReferral.receivingProvider.physician.required");
        verify(referralRepository, never()).save(any());
    }

    @Test
    void createReferral_refusesATargetDepartmentOfAnotherHospital() {
        UUID hospitalId = UUID.randomUUID();
        UUID me = UUID.randomUUID();
        UUID departmentId = UUID.randomUUID();
        Hospital sending = buildHospital(hospitalId, "A");
        GeneralReferralRequestDTO request = d205Request(hospitalId, me);
        request.setTargetDepartmentId(departmentId);
        Department elsewhere = buildDepartment(departmentId, "Pediatrie");
        elsewhere.setHospital(buildHospital(UUID.randomUUID(), "C"));
        when(patientRepository.findByIdUnscoped(request.getPatientId()))
            .thenReturn(Optional.of(buildPatient(request.getPatientId(), "P", "Q")));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(sending));
        when(staffRepository.findById(me)).thenReturn(Optional.of(staffAt(me, "Me", sending, CALLER_ID)));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(elsewhere));
        when(roleValidator.getCurrentUserId()).thenReturn(CALLER_ID);

        assertThatThrownBy(() -> generalReferralService.createReferral(request))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(referralRepository, never()).save(any());
    }
}
