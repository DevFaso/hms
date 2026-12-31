package com.example.hms.service;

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
import com.example.hms.service.impl.GeneralReferralServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import java.util.Map;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
class GeneralReferralServiceImplTest {

    @Mock private GeneralReferralRepository referralRepository;
    @Mock private com.example.hms.repository.AppointmentRepository appointmentRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private com.example.hms.service.ReferralEventRecorder eventRecorder;
    @Mock private com.example.hms.repository.ReferralEventRepository eventRepository;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    /** QA D1060: the slot rules, stubbed to their 30-minute fallback (SlotPolicyStubs). */
    @org.mockito.Mock
    private com.example.hms.service.scheduling.AppointmentSlotPolicy slotPolicy;

    @InjectMocks
    private GeneralReferralServiceImpl service;

    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID referringProviderId = UUID.randomUUID();
    private final UUID receivingProviderId = UUID.randomUUID();
    private final UUID departmentId = UUID.randomUUID();
    private final UUID referralId = UUID.randomUUID();

    private Patient patient;
    private Hospital hospital;
    private Staff referringProvider;
    private Staff receivingProvider;
    private Department department;

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        com.example.hms.testsupport.SlotPolicyStubs.defaultLength(slotPolicy);
        org.mockito.Mockito.lenient().when(registrationRepository.existsByPatientIdAndHospitalId(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        org.mockito.Mockito.lenient().when(roleValidator.isDoctor(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Jane");
        patient.setLastName("Smith");

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("City Hospital");

        referringProvider = new Staff();
        referringProvider.setId(referringProviderId);
        // QA D205: the referrer is the signed-in clinician, at the sending hospital.
        com.example.hms.model.User caller = new com.example.hms.model.User();
        caller.setId(UUID.randomUUID());
        referringProvider.setUser(caller);
        referringProvider.setHospital(hospital);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(caller.getId());

        receivingProvider = new Staff();
        receivingProvider.setId(receivingProviderId);
        receivingProvider.setHospital(hospital);
        // QA D273: the receiver is a physician, which RoleValidator answers from the user.
        com.example.hms.model.User receiver = new com.example.hms.model.User();
        receiver.setId(UUID.randomUUID());
        receivingProvider.setUser(receiver);

        department = new Department();
        department.setId(departmentId);
        department.setName("Cardiology");
        department.setHospital(hospital);
    }

    private GeneralReferralRequestDTO buildRequest() {
        GeneralReferralRequestDTO dto = new GeneralReferralRequestDTO();
        dto.setPatientId(patientId);
        dto.setHospitalId(hospitalId);
        dto.setReferringProviderId(referringProviderId);
        dto.setTargetSpecialty(ReferralSpecialty.CARDIOLOGY);
        dto.setReferralType(ReferralType.CONSULTATION);
        dto.setUrgency(ReferralUrgency.ROUTINE);
        dto.setReferralReason("Evaluation needed");
        return dto;
    }

    private GeneralReferral buildReferral() {
        GeneralReferral r = new GeneralReferral();
        r.setId(referralId);
        r.setPatient(patient);
        r.setHospital(hospital);
        r.setReferringProvider(referringProvider);
        r.setStatus(ReferralStatus.DRAFT);
        r.setTargetSpecialty(ReferralSpecialty.CARDIOLOGY);
        r.setReferralType(ReferralType.CONSULTATION);
        r.setUrgency(ReferralUrgency.ROUTINE);
        r.setReferralReason("Evaluation needed");
        return r;
    }

    // ── createReferral ──────────────────────────────────────────────────────

    @Nested
    @DisplayName("createReferral")
    class CreateReferral {

        @Test
        @DisplayName("creates referral without optional fields")
        void createMinimal() {
            GeneralReferralRequestDTO request = buildRequest();

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result).isNotNull();
            assertThat(result.getStatus()).isEqualTo(ReferralStatus.DRAFT);
            assertThat(result.getPriorityScore()).isEqualTo(25);
        }

        @Test
        @DisplayName("creates referral with receiving provider and department")
        void createWithOptionalFields() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setReceivingProviderId(receivingProviderId);
            request.setTargetDepartmentId(departmentId);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
            when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result.getReceivingProviderId()).isEqualTo(receivingProviderId);
            assertThat(result.getTargetDepartmentId()).isEqualTo(departmentId);
        }

        @Test
        @DisplayName("review of #1739: a receiver moved to another hospital while the referral waited for the lock")
        void createRefusesAReceiverMovedUnderTheLock() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setReceivingProviderId(receivingProviderId);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
            when(staffRepository.belongsToHospitalNow(receivingProviderId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.createReferral(request))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
            verify(staffRepository).findLockedById(receivingProviderId);
            verify(referralRepository, never()).save(any(GeneralReferral.class));
        }

        @Test
        @DisplayName("priority score for EMERGENCY urgency")
        void priorityScoreEmergency() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setUrgency(ReferralUrgency.EMERGENCY);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result.getPriorityScore()).isEqualTo(100);
        }

        @Test
        @DisplayName("priority score for URGENT urgency")
        void priorityScoreUrgent() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setUrgency(ReferralUrgency.URGENT);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result.getPriorityScore()).isEqualTo(75);
        }

        @Test
        @DisplayName("priority score for PRIORITY urgency")
        void priorityScorePriority() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setUrgency(ReferralUrgency.PRIORITY);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result.getPriorityScore()).isEqualTo(50);
        }

        @Test
        @DisplayName("throws when patient not found")
        void throwsWhenPatientNotFound() {
            GeneralReferralRequestDTO request = buildRequest();
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createReferral(request))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("throws when receiving provider not found")
        void throwsWhenReceivingProviderNotFound() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setReceivingProviderId(receivingProviderId);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createReferral(request))
                    .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("handles null medications list via copyList")
        void handlesNullMedications() {
            GeneralReferralRequestDTO request = buildRequest();
            request.setCurrentMedications(null);
            request.setDiagnoses(null);

            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));
            when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> {
                GeneralReferral r = inv.getArgument(0);
                r.setId(referralId);
                return r;
            });

            GeneralReferralResponseDTO result = service.createReferral(request);

            assertThat(result).isNotNull();
        }
    }

    // ── getReferral ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("getReferral returns DTO")
    void getReferral() {
        GeneralReferral referral = buildReferral();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        GeneralReferralResponseDTO result = service.getReferral(referralId);

        assertThat(result.getId()).isEqualTo(referralId);
    }

    @Test
    @DisplayName("getReferral throws when not found")
    void getReferralThrows() {
        when(referralRepository.findById(referralId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getReferral(referralId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── submitReferral ──────────────────────────────────────────────────────

    @Test
    @DisplayName("submitReferral transitions draft to submitted")
    void submitReferral() {
        var notices = org.mockito.Mockito.mock(com.example.hms.service.notification.ReferralNotices.class);
        service.setWorkNotices(notices);
        GeneralReferral referral = buildReferral();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));

        GeneralReferralResponseDTO result = service.submitReferral(referralId);
        org.mockito.Mockito.verify(notices).submitted(referral);

        assertThat(result.getStatus()).isEqualTo(ReferralStatus.SUBMITTED);
    }

    @Test
    @DisplayName("QA D412: a nurse cannot submit a doctor's draft referral")
    void submitReferralByAnotherClinicianIsRefused() {
        GeneralReferral referral = buildReferral();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.submitReferral(referralId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(referral.getStatus()).isEqualTo(ReferralStatus.DRAFT);
        verify(referralRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D430: the patient portal never lists a draft referral")
    void portalPatientDoesNotSeeDrafts() {
        GeneralReferral draft = buildReferral();
        GeneralReferral sent = buildReferral();
        sent.setId(UUID.randomUUID());
        sent.setStatus(ReferralStatus.SUBMITTED);
        UUID portalPatientId = draft.getPatient().getId();
        when(referralRepository.findByPatientIdOrderByCreatedAtDesc(portalPatientId)).thenReturn(List.of(draft, sent));

        List<GeneralReferralResponseDTO> visible = service.getReferralsForPortalPatient(portalPatientId);

        assertThat(visible).extracting(GeneralReferralResponseDTO::getStatus).containsExactly(ReferralStatus.SUBMITTED);
    }

    @Test
    void rejectionNotifiesReferrer() {
        var notices = org.mockito.Mockito.mock(com.example.hms.service.notification.ReferralNotices.class);
        service.setWorkNotices(notices);
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());
        var request = new com.example.hms.payload.dto.referral.RejectReferralRequestDTO();
        request.setReason("no");
        service.rejectReferral(referralId, request);
        org.mockito.Mockito.verify(notices).rejected(referral);
    }

    @Test
    @DisplayName("QA r126 A-05: accepting, closing and withdrawing a referral each tell the other side")
    void everyStepTheOtherSideWaitsOnIsNotified() {
        var notices = org.mockito.Mockito.mock(com.example.hms.service.notification.ReferralNotices.class);
        service.setWorkNotices(notices);
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());

        service.acknowledgeReferral(referralId, "Acknowledged", receivingProviderId);
        org.mockito.Mockito.verify(notices).accepted(referral);

        service.completeReferral(referralId, "Summary text", "Follow-up plan");
        org.mockito.Mockito.verify(notices).completed(referral);

        referral.setStatus(ReferralStatus.SUBMITTED);
        when(roleValidator.getCurrentUserId()).thenReturn(referringProvider.getUser().getId());
        service.cancelReferral(referralId, "Patient declined");
        org.mockito.Mockito.verify(notices).cancelled(referral);
        org.mockito.Mockito.verifyNoMoreInteractions(notices);
    }

    // ── acknowledgeReferral ─────────────────────────────────────────────────

    @Test
    @DisplayName("acknowledgeReferral sets receiving provider and notes")
    void acknowledgeReferral() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));
        // QA D955: the receiving physician acknowledges, not the referrer.
        when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());

        GeneralReferralResponseDTO result = service.acknowledgeReferral(referralId, "Acknowledged", receivingProviderId);

        assertThat(result.getStatus()).isEqualTo(ReferralStatus.ACKNOWLEDGED);
    }

    @Test
    @DisplayName("QA r112 R112-01: a receiver who has left is never named on acknowledge")
    void acknowledgeReferralRefusesAReceiverWhoHasLeft() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        receivingProvider.setActive(false);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());

        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, "Acknowledged", receivingProviderId))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        assertThat(referral.getStatus()).isEqualTo(ReferralStatus.SUBMITTED);
        verify(referralRepository, never()).save(any());
    }

    @Test
    @DisplayName("review of #1739: a receiver moved to another hospital while the acknowledgement waited for the lock")
    void acknowledgeReferralRefusesAReceiverMovedUnderTheLock() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findById(receivingProviderId)).thenReturn(Optional.of(receivingProvider));
        when(staffRepository.belongsToHospitalNow(receivingProviderId, hospitalId)).thenReturn(false);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());

        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, "Acknowledged", receivingProviderId))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(com.example.hms.service.support.ActivePractitionerGuard.INACTIVE_KEY);
        verify(staffRepository).findLockedById(receivingProviderId);
        assertThat(referral.getStatus()).isEqualTo(ReferralStatus.SUBMITTED);
        verify(referralRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D955: the referrer cannot acknowledge her own internal referral as its receiver")
    void qaD955_theReferrerCannotBeTheReceiver() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, "self", referringProviderId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(referralRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D955: a referral cannot be created with its referrer as receiver")
    void qaD955_theReferrerCannotBeTheReceiverAtCreation() {
        GeneralReferralRequestDTO dto = buildRequest();
        dto.setReceivingProviderId(referringProviderId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));

        assertThatThrownBy(() -> service.createReferral(dto))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(referralRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D955: a colleague cannot name the referrer as the receiver either")
    void qaD955_theReferrerCannotBeNamedTheReceiver() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());
        when(staffRepository.findById(referringProviderId)).thenReturn(Optional.of(referringProvider));

        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, "colleague", referringProviderId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {"start", "complete", "reject", "schedule"})
    @DisplayName("QA D955: every receiving-side step is refused to the clinician who sent the referral")
    void qaD955_noReceivingSideStepForTheReferrer(String step) {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));

        org.assertj.core.api.ThrowableAssert.ThrowingCallable call = switch (step) {
            case "start" -> () -> service.startReferral(referralId);
            case "complete" -> () -> service.completeReferral(referralId, "s", "f");
            case "reject" -> () -> {
                com.example.hms.payload.dto.referral.RejectReferralRequestDTO r =
                    new com.example.hms.payload.dto.referral.RejectReferralRequestDTO();
                r.setReason("no");
                service.rejectReferral(referralId, r);
            };
            default -> () -> {
                com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO r =
                    new com.example.hms.payload.dto.referral.ScheduleReferralRequestDTO();
                r.setAppointmentTime(java.time.LocalDateTime.now().plusDays(1));
                service.scheduleReferral(referralId, r);
            };
        };
        assertThatThrownBy(call).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(referralRepository, never()).save(any());
    }

    // ── completeReferral ────────────────────────────────────────────────────

    @Test
    @DisplayName("completeReferral sets summary and follow-up")
    void completeReferral() {
        GeneralReferral referral = buildReferral();
        referral.setStatus(ReferralStatus.ACKNOWLEDGED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roleValidator.getCurrentUserId()).thenReturn(receivingProvider.getUser().getId());

        GeneralReferralResponseDTO result = service.completeReferral(referralId, "Summary text", "Follow-up plan");

        assertThat(result.getStatus()).isEqualTo(ReferralStatus.COMPLETED);
    }

    // ── cancelReferral ──────────────────────────────────────────────────────

    @Test
    @DisplayName("cancelReferral sets cancellation reason")
    void cancelReferral() {
        GeneralReferral referral = buildReferral();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));

        service.cancelReferral(referralId, "Patient declined");

        verify(referralRepository).save(any(GeneralReferral.class));
    }

    /** QA D509: DOCTOR2_A sends POST /referrals/{id}/cancel on DOCTOR_A's referral. */
    @Test
    void d509_anotherDoctorAtTheSendingHospitalCannotCancel() {
        GeneralReferral referral = buildReferral();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(UUID.randomUUID());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.cancelReferral(referralId, "QA"))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(referralRepository, never()).save(any(GeneralReferral.class));
    }

    /** QA D510: DOCTOR_B at the receiving hospital cancels hospital A's submitted referral. */
    @Test
    void d510_receivingHospitalCannotCancel() {
        Hospital receiving = new Hospital();
        receiving.setId(UUID.randomUUID());
        GeneralReferral referral = buildReferral();
        referral.setReceivingHospital(receiving);
        referral.submit();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(receiving.getId());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.cancelReferral(referralId, "QA"))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(referralRepository, never()).save(any(GeneralReferral.class));
    }

    /** D509/D510 path re-verified: the referrer at the sending hospital still cancels. */
    @Test
    void d510_referrerAtTheSendingHospitalCancels() {
        Hospital receiving = new Hospital();
        receiving.setId(UUID.randomUUID());
        GeneralReferral referral = buildReferral();
        referral.setReceivingHospital(receiving);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(referralRepository.save(any(GeneralReferral.class))).thenAnswer(inv -> inv.getArgument(0));

        service.cancelReferral(referralId, "QA");

        assertThat(referral.getStatus()).isEqualTo(ReferralStatus.CANCELLED);
    }

    /** QA D509: a draft cancelled before it was sent never reaches the receiving hospital. */
    @Test
    void d509_cancelledDraftIsInvisibleToTheReceivingHospital() {
        Hospital receiving = new Hospital();
        receiving.setId(UUID.randomUUID());
        GeneralReferral cancelledDraft = buildReferral();
        cancelledDraft.setReceivingHospital(receiving);
        cancelledDraft.cancel("QA");
        GeneralReferral sentThenCancelled = buildReferral();
        sentThenCancelled.setId(UUID.randomUUID());
        sentThenCancelled.setReceivingHospital(receiving);
        sentThenCancelled.submit();
        sentThenCancelled.cancel("QA");
        when(roleValidator.requireActiveHospitalId()).thenReturn(receiving.getId());
        when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(receiving.getId())).thenReturn(List.of());
        when(referralRepository.findByReceivingHospitalIdOrderByCreatedAtDesc(receiving.getId()))
            .thenReturn(List.of(cancelledDraft, sentThenCancelled));

        assertThat(service.getAllReferrals(null))
            .extracting(GeneralReferralResponseDTO::getId)
            .containsExactly(sentThenCancelled.getId());

        when(referralRepository.findById(referralId)).thenReturn(Optional.of(cancelledDraft));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getReferral(referralId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── list methods ────────────────────────────────────────────────────────

    @Test
    @DisplayName("getReferralsByPatient delegates to repository")
    void getReferralsByPatient() {
        when(referralRepository.findByPatientIdOrderByCreatedAtDesc(patientId)).thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = service.getReferralsByPatient(patientId);

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("getReferralsByPatient follows the patient across the readable hospitals and accounts the reach")
    void getReferralsByPatientFollowsThePatient() {
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital();
        other.setId(otherHospitalId);
        other.setName("Hôpital B");
        GeneralReferral local = buildReferral();
        GeneralReferral foreign = buildReferral();
        foreign.setId(UUID.randomUUID());
        foreign.setHospital(other);
        // QA D623: a foreign row is listed once it was sent; its draft is not.
        foreign.setStatus(ReferralStatus.SUBMITTED);
        foreign.setSubmittedAt(java.time.LocalDateTime.now());
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
                .thenReturn(Set.of(hospitalId, otherHospitalId));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(hospitalId, otherHospitalId)))
                .thenReturn(List.of(local, foreign));

        List<GeneralReferralResponseDTO> result = service.getReferralsByPatient(patientId);

        assertThat(result).extracting(GeneralReferralResponseDTO::getId).containsExactly(referralId, foreign.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
                eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    /**
     * QA R116-P5-11: the patient closed sharing; the referral hospital B received (and is handling) vanished from
     * B's patient view while it stayed on B's queue. Addressed to B, it stays on B's patient list too, and is not
     * accounted as a read of another hospital's record; a referral of a third hospital stays withheld.
     */
    @Test
    @DisplayName("getReferralsByPatient keeps a referral addressed to this hospital when sharing is closed")
    void aReferralAddressedHereStaysOnThePatientListWhenSharingIsClosed() {
        UUID sendingHospitalId = UUID.randomUUID();
        Hospital sending = new Hospital();
        sending.setId(sendingHospitalId);
        Hospital here = new Hospital();
        here.setId(hospitalId);
        GeneralReferral addressedHere = buildReferral();
        addressedHere.setId(UUID.randomUUID());
        addressedHere.setHospital(sending);
        addressedHere.setReceivingHospital(here);
        addressedHere.setStatus(ReferralStatus.ACKNOWLEDGED);
        addressedHere.setSubmittedAt(java.time.LocalDateTime.now());
        GeneralReferral draftAddressedHere = buildReferral();
        draftAddressedHere.setId(UUID.randomUUID());
        draftAddressedHere.setHospital(sending);
        draftAddressedHere.setReceivingHospital(here);
        draftAddressedHere.setStatus(ReferralStatus.DRAFT);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        // The patient opted out: the readable set is this hospital alone.
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId));
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, Set.of(hospitalId)))
                .thenReturn(List.of());
        when(referralRepository.findByPatient_IdAndReceivingHospital_IdOrderByCreatedAtDesc(patientId, hospitalId))
                .thenReturn(List.of(addressedHere, draftAddressedHere));

        List<GeneralReferralResponseDTO> result = service.getReferralsByPatient(patientId);

        assertThat(result).extracting(GeneralReferralResponseDTO::getId).containsExactly(addressedHere.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(), eq(Map.of()), anyString());
    }

    @Test
    @DisplayName("getReferralsByPatient counts only the third-hospital referrals as disclosures when sharing is open")
    void aReferralAddressedHereIsNeverCountedAsACrossHospitalRead() {
        UUID sendingHospitalId = UUID.randomUUID();
        Hospital sending = new Hospital();
        sending.setId(sendingHospitalId);
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        Hospital here = new Hospital();
        here.setId(hospitalId);
        GeneralReferral addressedHere = buildReferral();
        addressedHere.setId(UUID.randomUUID());
        addressedHere.setHospital(sending);
        addressedHere.setReceivingHospital(here);
        addressedHere.setStatus(ReferralStatus.ACKNOWLEDGED);
        addressedHere.setSubmittedAt(java.time.LocalDateTime.now());
        GeneralReferral thirdParty = buildReferral();
        thirdParty.setId(UUID.randomUUID());
        thirdParty.setHospital(sending);
        thirdParty.setReceivingHospital(elsewhere);
        thirdParty.setStatus(ReferralStatus.ACKNOWLEDGED);
        thirdParty.setSubmittedAt(java.time.LocalDateTime.now());
        Set<UUID> readable = Set.of(hospitalId, sendingHospitalId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(readable);
        when(referralRepository.findByPatient_IdAndHospital_IdInOrderByCreatedAtDesc(patientId, readable))
                .thenReturn(List.of(addressedHere, thirdParty));
        when(referralRepository.findByPatient_IdAndReceivingHospital_IdOrderByCreatedAtDesc(patientId, hospitalId))
                .thenReturn(List.of(addressedHere));

        List<GeneralReferralResponseDTO> result = service.getReferralsByPatient(patientId);

        assertThat(result).extracting(GeneralReferralResponseDTO::getId)
                .containsExactlyInAnyOrder(addressedHere.getId(), thirdParty.getId());
        // Rex review of #1778: the receiving hospital is a party to the referral addressed to it.
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
                eq(Map.of(sendingHospitalId.toString(), 1L)), anyString());
    }

    @Test
    @DisplayName("getReferralsByReferringProvider delegates to repository")
    void getReferralsByReferringProvider() {
        when(referralRepository.findByReferringProviderIdOrderByCreatedAtDesc(referringProviderId))
                .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = service.getReferralsByReferringProvider(referringProviderId);

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("getReferralsByReceivingProvider delegates to repository")
    void getReferralsByReceivingProvider() {
        when(referralRepository.findByReceivingProviderIdOrderByCreatedAtDesc(receivingProviderId))
                .thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = service.getReferralsByReceivingProvider(receivingProviderId);

        assertThat(result).isEmpty();
    }

    // ── getReferralsByHospital ───────────────────────────────────────────────

    @Nested
    @DisplayName("getReferralsByHospital")
    class GetReferralsByHospital {

        @Test
        @DisplayName("filters by status when provided")
        void filtersByStatus() {
            when(referralRepository.findByHospitalIdAndStatusOrderByCreatedAtDesc(hospitalId, ReferralStatus.SUBMITTED))
                    .thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getReferralsByHospital(hospitalId, "SUBMITTED");

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("returns all when status is null")
        void returnsAllWhenNull() {
            when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getReferralsByHospital(hospitalId, null);

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("returns all when status is blank")
        void returnsAllWhenBlank() {
            when(referralRepository.findByHospitalIdOrderByCreatedAtDesc(hospitalId)).thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getReferralsByHospital(hospitalId, "  ");

            assertThat(result).isEmpty();
        }
    }

    // ── getAllReferrals ──────────────────────────────────────────────────────

    @Nested
    @DisplayName("getAllReferrals")
    class GetAllReferrals {

        @Test
        @DisplayName("filters by status when provided")
        void filtersByStatus() {
            when(referralRepository.findByStatusOrderByCreatedAtDesc(ReferralStatus.COMPLETED))
                    .thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getAllReferrals("COMPLETED");

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("returns all when status is null")
        void returnsAllWhenNull() {
            when(referralRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getAllReferrals(null);

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("returns all when status is blank")
        void returnsAllWhenBlank() {
            when(referralRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of());

            List<GeneralReferralResponseDTO> result = service.getAllReferrals("  ");

            assertThat(result).isEmpty();
        }
    }

    // ── getOverdueReferrals ─────────────────────────────────────────────────

    @Test
    @DisplayName("getOverdueReferrals delegates to repository")
    void getOverdueReferrals() {
        when(referralRepository.findOverdueReferrals(any())).thenReturn(List.of());

        List<GeneralReferralResponseDTO> result = service.getOverdueReferrals();

        assertThat(result).isEmpty();
    }
    @Test
    void recentOversight_appliesVerifiedHospitalPinBeforePageLimit() {
        var hospitalId = java.util.UUID.randomUUID();
        var pageable = org.springframework.data.domain.PageRequest.of(0, 3);
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .superAdmin(true).headerOverridden(true).activeHospitalId(hospitalId).build());
        try {
            org.mockito.Mockito.when(referralRepository.findByHospital_Id(hospitalId, pageable))
                .thenReturn(org.springframework.data.domain.Page.empty());
            service.getRecentForSuperAdmin(pageable);
            org.mockito.Mockito.verify(referralRepository).findByHospital_Id(hospitalId, pageable);
            org.mockito.Mockito.verify(referralRepository, org.mockito.Mockito.never()).findAll(pageable);
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

}
