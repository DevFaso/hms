package com.example.hms.service.impl;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.PatientPrimaryCareResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.medication.PatientMedicationResponseDTO;
import com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.payload.dto.portal.CareTeamDTO;
import com.example.hms.payload.dto.portal.HealthSummaryDTO;
import com.example.hms.payload.dto.portal.PatientProfileDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.service.AppointmentService;
import com.example.hms.service.BillingInvoiceService;
import com.example.hms.service.ConsultationService;
import com.example.hms.service.DischargeSummaryService;
import com.example.hms.service.EncounterService;
import com.example.hms.service.GeneralReferralService;
import com.example.hms.service.ImmunizationService;
import com.example.hms.service.PatientConsentService;
import com.example.hms.service.PatientLabResultService;
import com.example.hms.service.PatientMedicationService;
import com.example.hms.service.PatientPrimaryCareService;
import com.example.hms.service.PatientVitalSignService;
import com.example.hms.service.PrescriptionService;
import com.example.hms.service.TreatmentPlanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for Phase 1 patient portal service methods.
 * Tests cover: profile read/update, health summary, lab results, medications,
 * prescriptions, vitals, encounters, appointments, invoices, consents,
 * immunizations, consultations, treatment plans, referrals,
 * care team, access log, after-visit summaries, and IDOR rejection paths
 * (the consent write paths went with E9 #65).
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"java:S100", "java:S1192"})
class PatientPortalServiceImplPhase1Test {

    @Mock private PatientRepository patientRepository;
    @Mock private com.example.hms.service.PatientAddressHistoryRecorder addressHistoryRecorder;
    @Mock private ControllerAuthUtils authUtils;
    @Mock private PatientLabResultService labResultService;
    @Mock private PatientMedicationService medicationService;
    @Mock private PatientVitalSignService vitalSignService;
    @Mock private PatientConsentService consentService;
    @Mock private ImmunizationService immunizationService;
    @Mock private BillingInvoiceService billingInvoiceService;
    @Mock private EncounterService encounterService;
    @Mock private PrescriptionService prescriptionService;
    @Mock private AppointmentService appointmentService;
    @Mock private ConsultationService consultationService;
    @Mock private TreatmentPlanService treatmentPlanService;
    @Mock private GeneralReferralService referralService;
    @Mock private AppointmentRepository appointmentRepository;
    @Mock private AppointmentMapper appointmentMapper;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private RefillRequestRepository refillRequestRepository;
    @Mock private DischargeSummaryService dischargeSummaryService;
    @Mock private PatientPrimaryCareService primaryCareService;
    @Mock private com.example.hms.service.disclosure.DisclosureAccountingService disclosureAccountingService;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private com.example.hms.repository.HospitalRepository hospitalRepository;
    @Mock private com.example.hms.repository.DepartmentRepository departmentRepository;
    @Mock private com.example.hms.repository.StaffRepository staffRepository;
    @Mock private com.example.hms.repository.EncounterRepository encounterRepository;
    @Mock private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private com.example.hms.service.StaffAvailabilityService staffAvailabilityService;
    @Mock private com.example.hms.repository.PatientProxyRepository patientProxyRepository;
    @Mock private com.example.hms.repository.UserRepository userRepository;
    @Mock private com.example.hms.service.NotificationService notificationService;
    @Mock private com.example.hms.service.EmailService emailService;
    @Mock private com.example.hms.repository.QuestionnaireRepository questionnaireRepository;
    @Mock private com.example.hms.repository.QuestionnaireResponseRepository questionnaireResponseRepository;
    @Mock private com.example.hms.mapper.QuestionnaireMapper questionnaireMapper;

    @Mock private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;

    /** QA D1212 (round 24): the summary's best-effort cards read through IsolatedReads. */
    @org.mockito.Spy
    private com.example.hms.service.support.IsolatedReads isolatedReads =
        com.example.hms.service.support.IsolatedReadsTestSupport.inline();

    /** QA D2730: the real proxy filter, over the real classifier. */
    @org.mockito.Spy
    private com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter =
        new com.example.hms.service.recordaccess.ProxyRecordFilter(
            new com.example.hms.service.recordaccess.SensitivityClassifierImpl(),
            mock(com.example.hms.repository.LabTestDefinitionRepository.class));

    /** Policy 2026-11-20: the grant check hands the verified grant to the read filter. */
    @org.mockito.Spy
    private com.example.hms.service.recordaccess.ProxyReadScope proxyReadScope =
        new com.example.hms.service.recordaccess.ProxyReadScope();

    @InjectMocks
    private PatientPortalServiceImpl service;

    @Mock private Authentication auth;

    private UUID userId;
    private UUID patientId;
    private Patient patient;
    private User user;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        patientId = UUID.randomUUID();

        user = new User();
        user.setId(userId);
        user.setUsername("patient.john");

        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("John");
        patient.setLastName("Smith");
        patient.setAllergies("Penicillin,Aspirin");
        patient.setChronicConditions("Hypertension,Diabetes");
        patient.setUser(user);
    }

    /** Common stub: both resolvePatientId() and findPatient() succeed. */
    private void stubPatientResolution() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        when(patientRepository.findByUserId(userId)).thenReturn(Optional.of(patient));
    }

    /** Common stub: userId resolves but no patient record exists. */
    private void stubPatientNotFound() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(userId));
        when(patientRepository.findByUserId(userId)).thenReturn(Optional.empty());
    }

    /** Common stub: auth cannot be resolved to a userId. */
    private void stubAuthNotResolvable() {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.empty());
    }

    // ══════════════════════════════════════════════════════════════════════
    // resolvePatientId
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("resolvePatientId")
    class ResolvePatientId {

        @Test
        @DisplayName("should return patientId when user and patient both exist")
        void resolvePatientId_success() {
            stubPatientResolution();
            UUID result = service.resolvePatientId(auth);
            assertThat(result).isEqualTo(patientId);
        }

        @Test
        @DisplayName("should throw BusinessException when userId cannot be resolved")
        void resolvePatientId_noUser_throwsBusinessException() {
            stubAuthNotResolvable();
            assertThatThrownBy(() -> service.resolvePatientId(auth))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("patient.refill.decision.userUnresolved");
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when no patient linked to user")
        void resolvePatientId_noPatient_throwsResourceNotFoundException() {
            stubPatientNotFound();
            assertThatThrownBy(() -> service.resolvePatientId(auth))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "patient.portal.noRecord");
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Profile
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyProfile")
    class GetMyProfile {

        @Test
        @DisplayName("should return PatientProfileDTO with correct fields")
        void getMyProfile_success() {
            patient.setEmail("john@example.com");
            patient.setCity("Paris");
            stubPatientResolution();

            PatientProfileDTO result = service.getMyProfile(auth);

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(patientId);
            assertThat(result.getFirstName()).isEqualTo("John");
            assertThat(result.getLastName()).isEqualTo("Smith");
            assertThat(result.getEmail()).isEqualTo("john@example.com");
            assertThat(result.getCity()).isEqualTo("Paris");
            assertThat(result.getUsername()).isEqualTo("patient.john");
        }

        @Test
        @DisplayName("QA D244: a patient registered at two hospitals gets the current hospital's MRN and both records")
        void getMyProfile_twoHospitals_carriesTheMrns() {
            stubPatientResolution();
            com.example.hms.model.Hospital a = new com.example.hms.model.Hospital();
            a.setId(UUID.randomUUID());
            a.setName("Hospital A");
            com.example.hms.model.Hospital b = new com.example.hms.model.Hospital();
            b.setId(UUID.randomUUID());
            b.setName("Hospital B");
            patient.setHospitalId(b.getId());
            com.example.hms.model.PatientHospitalRegistration regA = new com.example.hms.model.PatientHospitalRegistration();
            regA.setHospital(a);
            regA.setMrn("MRN-A");
            regA.setActive(true);
            com.example.hms.model.PatientHospitalRegistration regB = new com.example.hms.model.PatientHospitalRegistration();
            regB.setHospital(b);
            regB.setMrn("MRN-B");
            regB.setActive(true);
            when(registrationRepository.findByPatientId(patientId)).thenReturn(java.util.List.of(regA, regB));

            PatientProfileDTO result = service.getMyProfile(auth);

            assertThat(result.getMrn()).isEqualTo("MRN-B");
            assertThat(result.getHospitalRecords())
                .extracting(PatientProfileDTO.HospitalRecord::getMrn)
                .containsExactly("MRN-A", "MRN-B");
        }

        @Test
        @DisplayName("should propagate ResourceNotFoundException when patient not found")
        void getMyProfile_noPatient_throws() {
            stubPatientNotFound();
            assertThatThrownBy(() -> service.getMyProfile(auth))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Nested
    @DisplayName("updateMyProfile")
    class UpdateMyProfile {

        @Test
        @DisplayName("should update only non-null fields and save")
        void updateMyProfile_updatesNonNullFields() {
            stubPatientResolution();
            when(patientRepository.save(any(Patient.class))).thenAnswer(inv -> inv.getArgument(0));

            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder()
                    .phoneNumberPrimary("+33600000001")
                    .email("updated@example.com")
                    .city("Lyon")
                    .emergencyContactName("Marie Dupont")
                    .build();

            PatientProfileDTO result = service.updateMyProfile(auth, dto);

            assertThat(result.getPhoneNumberPrimary()).isEqualTo("+33600000001");
            assertThat(result.getEmail()).isEqualTo("updated@example.com");
            assertThat(result.getCity()).isEqualTo("Lyon");
            assertThat(result.getEmergencyContactName()).isEqualTo("Marie Dupont");
            verify(patientRepository).save(any(Patient.class));
        }

        @Test
        @DisplayName("should skip null fields and not overwrite existing values")
        void updateMyProfile_nullFieldsSkipped() {
            patient.setEmail("original@example.com");
            patient.setCity("Bordeaux");
            stubPatientResolution();
            when(patientRepository.save(any(Patient.class))).thenAnswer(inv -> inv.getArgument(0));

            // Only updating phone — email and city should stay
            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder()
                    .phoneNumberPrimary("+33600000099")
                    .build();

            PatientProfileDTO result = service.updateMyProfile(auth, dto);

            assertThat(result.getEmail()).isEqualTo("original@example.com");
            assertThat(result.getCity()).isEqualTo("Bordeaux");
            assertThat(result.getPhoneNumberPrimary()).isEqualTo("+33600000099");
        }

        @Test
        @DisplayName("should update all allowed fields when all provided")
        void updateMyProfile_allFields() {
            stubPatientResolution();
            when(patientRepository.save(any(Patient.class))).thenAnswer(inv -> inv.getArgument(0));

            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder()
                    .phoneNumberPrimary("+1111111111")
                    .phoneNumberSecondary("+2222222222")
                    .email("all@example.com")
                    .addressLine1("1 Rue de la Paix")
                    .addressLine2("Apt 3")
                    .city("Nice")
                    .state("PACA")
                    .zipCode("06000")
                    .country("France")
                    .emergencyContactName("Alice")
                    .emergencyContactPhone("+3333333333")
                    .emergencyContactRelationship("Sister")
                    .preferredPharmacy("Pharmacie Centrale")
                    .build();

            PatientProfileDTO result = service.updateMyProfile(auth, dto);

            assertThat(result.getPhoneNumberPrimary()).isEqualTo("+1111111111");
            assertThat(result.getPhoneNumberSecondary()).isEqualTo("+2222222222");
            assertThat(result.getEmail()).isEqualTo("all@example.com");
            assertThat(result.getAddressLine1()).isEqualTo("1 Rue de la Paix");
            assertThat(result.getAddressLine2()).isEqualTo("Apt 3");
            assertThat(result.getCity()).isEqualTo("Nice");
            assertThat(result.getState()).isEqualTo("PACA");
            assertThat(result.getZipCode()).isEqualTo("06000");
            assertThat(result.getCountry()).isEqualTo("France");
            assertThat(result.getEmergencyContactName()).isEqualTo("Alice");
            assertThat(result.getEmergencyContactPhone()).isEqualTo("+3333333333");
            assertThat(result.getEmergencyContactRelationship()).isEqualTo("Sister");
            assertThat(result.getPreferredPharmacy()).isEqualTo("Pharmacie Centrale");
        }

        @Test
        @DisplayName("D113 — a blank primary phone is a message, not a 500")
        void updateMyProfile_blankPrimaryPhoneRefused() {
            stubPatientResolution();
            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder().phoneNumberPrimary("  ").build();
            assertThatThrownBy(() -> service.updateMyProfile(auth, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(patientRepository, never()).save(any(Patient.class));
        }

        @Test
        @DisplayName("D113 — a phone that is not a number is refused; a local one is stored in E.164")
        void updateMyProfile_phoneIsNormalised() {
            stubPatientResolution();
            assertThatThrownBy(() -> service.updateMyProfile(auth,
                    PatientProfileUpdateDTO.builder().phoneNumberSecondary("call me maybe").build()))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);

            when(patientRepository.save(any(Patient.class))).thenAnswer(inv -> inv.getArgument(0));
            PatientProfileDTO result = service.updateMyProfile(auth,
                    PatientProfileUpdateDTO.builder().phoneNumberSecondary("70 20 20 20").build());
            assertThat(result.getPhoneNumberSecondary()).isEqualTo("+22670202020");
        }

        @Test
        @DisplayName("D113 — another patient's e-mail is refused")
        void updateMyProfile_emailOfAnotherPatientRefused() {
            stubPatientResolution();
            when(patientRepository.existsEmailOnOtherPatient("other@example.com", patientId)).thenReturn(true);
            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder().email(" other@example.com ").build();
            assertThatThrownBy(() -> service.updateMyProfile(auth, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(patientRepository, never()).save(any(Patient.class));
        }

        @Test
        @DisplayName("QA D926 review: saving one's own unchanged number is never refused, even when a child shares it")
        void updateMyProfile_unchangedSharedPhoneIsKept() {
            stubPatientResolution();
            patient.setPhoneNumberPrimary("+22670202020");
            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder()
                    .phoneNumberPrimary("70202020").build();
            org.mockito.Mockito.lenient().when(patientRepository.existsByPhoneNumberPrimaryAndIdNot(
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
            org.mockito.Mockito.lenient().when(patientRepository.save(org.mockito.ArgumentMatchers.any()))
                    .thenAnswer(inv -> inv.getArgument(0));
            org.assertj.core.api.Assertions.assertThatCode(() -> service.updateMyProfile(auth, dto))
                    .doesNotThrowAnyException();
        }

        @Test
        void phoneOnAnotherAccountUsesTheSameNeutralRefusalAsAPatientRecord() {
            stubPatientResolution();
            when(userRepository.existsByPhoneNumberInAndIdNot(org.mockito.ArgumentMatchers.anyCollection(),
                    org.mockito.ArgumentMatchers.eq(userId))).thenReturn(true);
            var dto = PatientProfileUpdateDTO.builder().phoneNumberPrimary("70202020").build();
            var accountRefusal = org.junit.jupiter.api.Assertions.assertThrows(
                    com.example.hms.exception.FieldBusinessException.class, () -> service.updateMyProfile(auth, dto));
            when(patientRepository.existsByPhoneNumberPrimaryAndIdNot("+22670202020", patientId)).thenReturn(true);
            var recordRefusal = org.junit.jupiter.api.Assertions.assertThrows(
                    com.example.hms.exception.FieldBusinessException.class, () -> service.updateMyProfile(auth, dto));
            assertThat(recordRefusal.getMessage()).isEqualTo(accountRefusal.getMessage());
            verify(patientRepository, never()).save(any(Patient.class));
        }

        @Test
        @DisplayName("D113 — another patient's primary phone is refused")
        void updateMyProfile_phoneOfAnotherPatientRefused() {
            stubPatientResolution();
            // Never single-result: two records may already share a number (QA D926/D942).
            when(patientRepository.existsByPhoneNumberPrimaryAndIdNot(
                    org.mockito.ArgumentMatchers.eq("+22670202020"), org.mockito.ArgumentMatchers.any()))
                    .thenReturn(true);
            PatientProfileUpdateDTO dto = PatientProfileUpdateDTO.builder().phoneNumberPrimary("70202020").build();
            assertThatThrownBy(() -> service.updateMyProfile(auth, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Health Summary
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getHealthSummary")
    class GetHealthSummary {

        @Test
        @DisplayName("should return aggregated health summary")
        void getHealthSummary_success() {
            stubPatientResolution();

            when(labResultService.getLabResultsForPatientPortal(eq(patientId), isNull(), eq(5)))
                    .thenReturn(List.of(new PatientLabResultResponseDTO()));
            PatientMedicationResponseDTO running = new PatientMedicationResponseDTO();
            running.setStatus("ACTIVE");
            PatientMedicationResponseDTO finished = new PatientMedicationResponseDTO();
            finished.setStatus("COMPLETED");
            PatientMedicationResponseDTO stopped = new PatientMedicationResponseDTO();
            stopped.setStatus("DISCONTINUED");
            // QA D720: "current medications" are the running courses only.
            when(medicationService.getMedicationsForPatientPortal(eq(patientId), isNull(), eq(100)))
                    .thenReturn(List.of(finished, running, stopped));
            when(vitalSignService.getRecentVitalsForPatientPortal(patientId, 5))
                    .thenReturn(List.of(new PatientVitalSignResponseDTO()));
            when(immunizationService.getImmunizationsForPatientPortal(patientId))
                    .thenReturn(List.of(new ImmunizationResponseDTO()));

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.ENGLISH);

            assertThat(result).isNotNull();
            assertThat(result.getProfile()).isNotNull();
            assertThat(result.getProfile().getId()).isEqualTo(patientId);
            assertThat(result.getRecentLabResults()).hasSize(1);
            assertThat(result.getCurrentMedications()).containsExactly(running);
            assertThat(result.getRecentVitals()).hasSize(1);
            assertThat(result.getImmunizations()).hasSize(1);
            assertThat(result.getAllergies()).containsExactly("Penicillin", "Aspirin");
            assertThat(result.getChronicConditions()).containsExactly("Hypertension", "Diabetes");
        }

        /** QA D1362 (round 31): the summary carries the server's totals, so a card counts every row. */
        @Test
        void getHealthSummary_carriesTheTotals() {
            stubPatientResolution();
            when(labResultService.countLabResultsForPatientPortal(patientId)).thenReturn(125L);
            when(medicationService.countMedicationsForPatientPortal(patientId)).thenReturn(444L);

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.FRENCH);

            assertThat(result.getLabResultTotal()).isEqualTo(125L);
            assertThat(result.getMedicationTotal()).isEqualTo(444L);
        }

        /** QA D1362: a total that cannot be read is absent (the page then shows no count), never a broken summary. */
        @Test
        void getHealthSummary_aTotalThatFailsIsAbsent() {
            stubPatientResolution();
            when(labResultService.countLabResultsForPatientPortal(patientId)).thenThrow(new IllegalStateException("db"));

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.FRENCH);

            assertThat(result.getLabResultTotal()).isNull();
            assertThat(result.getProfile()).isNotNull();
        }

        /**
         * QA D1214 (round 23): "Pathologies actives" was empty for every
         * patient - the summary never set activeDiagnoses. The doctor's
         * ACTIVE problems (and V14-era ACTIVE diagnoses) are listed, once
         * each; a resolved problem and an inactive legacy row are not.
         */
        @Test
        @DisplayName("QA D1214: the doctor's active diagnoses reach the patient's summary")
        void getHealthSummary_listsActiveDiagnoses() {
            stubPatientResolution();
            com.example.hms.repository.PatientProblemRepository problems =
                mock(com.example.hms.repository.PatientProblemRepository.class);
            com.example.hms.repository.PatientDiagnosisRepository diagnoses =
                mock(com.example.hms.repository.PatientDiagnosisRepository.class);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "patientProblemRepository", problems);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "patientDiagnosisRepository", diagnoses);
            com.example.hms.model.PatientProblem malaria = new com.example.hms.model.PatientProblem();
            malaria.setProblemDisplay("Paludisme à Plasmodium falciparum, simple");
            malaria.setProblemCode("B50.9");
            com.example.hms.model.PatientProblem codeOnly = new com.example.hms.model.PatientProblem();
            codeOnly.setProblemCode("I10");
            when(problems.findByPatient_IdAndStatusOrderByCreatedAtDesc(patientId,
                    com.example.hms.enums.ProblemStatus.ACTIVE)).thenReturn(List.of(malaria, codeOnly));
            com.example.hms.model.PatientDiagnosis legacySame = new com.example.hms.model.PatientDiagnosis();
            legacySame.setDescription("Paludisme à Plasmodium falciparum, simple");
            legacySame.setStatus("ACTIVE");
            com.example.hms.model.PatientDiagnosis legacyResolved = new com.example.hms.model.PatientDiagnosis();
            legacyResolved.setDescription("Fracture ancienne");
            legacyResolved.setStatus("RESOLVED");
            when(diagnoses.findByPatient_IdOrderByDiagnosedAtDesc(patientId))
                .thenReturn(List.of(legacySame, legacyResolved));
            when(labResultService.getLabResultsForPatientPortal(any(), any(), anyInt())).thenReturn(List.of());
            when(medicationService.getMedicationsForPatientPortal(any(), any(), anyInt())).thenReturn(List.of());
            when(vitalSignService.getRecentVitalsForPatientPortal(any(), anyInt())).thenReturn(List.of());
            when(immunizationService.getImmunizationsForPatientPortal(any())).thenReturn(List.of());

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.FRENCH);

            assertThat(result.getActiveDiagnoses())
                .containsExactly("Paludisme à Plasmodium falciparum, simple", "I10");
        }

        @Test
        @DisplayName("should return empty lists when sub-services throw (partial availability)")
        void getHealthSummary_subServiceFailure_returnsEmptyLists() {
            stubPatientResolution();

            when(labResultService.getLabResultsForPatientPortal(any(), any(), anyInt()))
                    .thenThrow(new RuntimeException("lab service down"));
            when(medicationService.getMedicationsForPatientPortal(any(), any(), anyInt()))
                    .thenThrow(new RuntimeException("med service down"));
            when(vitalSignService.getRecentVitalsForPatientPortal(any(), anyInt()))
                    .thenThrow(new RuntimeException("vital service down"));
            when(immunizationService.getImmunizationsForPatientPortal(any()))
                    .thenThrow(new RuntimeException("immunization service down"));

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.ENGLISH);

            assertThat(result.getRecentLabResults()).isEmpty();
            assertThat(result.getCurrentMedications()).isEmpty();
            assertThat(result.getRecentVitals()).isEmpty();
            assertThat(result.getImmunizations()).isEmpty();
        }

        @Test
        @DisplayName("should return empty allergies and chronicConditions when fields are null")
        void getHealthSummary_nullCsvFields_returnsEmptyLists() {
            patient.setAllergies(null);
            patient.setChronicConditions(null);
            stubPatientResolution();

            when(labResultService.getLabResultsForPatientPortal(any(), any(), anyInt())).thenReturn(List.of());
            when(medicationService.getMedicationsForPatientPortal(any(), any(), anyInt())).thenReturn(List.of());
            when(vitalSignService.getRecentVitalsForPatientPortal(any(), anyInt())).thenReturn(List.of());
            when(immunizationService.getImmunizationsForPatientPortal(any())).thenReturn(List.of());

            HealthSummaryDTO result = service.getHealthSummary(auth, Locale.ENGLISH);

            assertThat(result.getAllergies()).isEmpty();
            assertThat(result.getChronicConditions()).isEmpty();
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Lab Results
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyLabResults")
    class GetMyLabResults {

        @Test
        @DisplayName("should delegate to labResultService with correct patientId and limit")
        void getMyLabResults_delegates() {
            stubPatientResolution();
            List<PatientLabResultResponseDTO> expected = List.of(new PatientLabResultResponseDTO());
            when(labResultService.getLabResultsForPatientPortal(patientId, null, 10)).thenReturn(expected);

            List<PatientLabResultResponseDTO> result = service.getMyLabResults(auth, 10);

            assertThat(result).isEqualTo(expected);
            verify(labResultService).getLabResultsForPatientPortal(patientId, null, 10);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Medications
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyMedications")
    class GetMyMedications {

        @Test
        @DisplayName("should delegate to medicationService with correct patientId and limit")
        void getMyMedications_delegates() {
            stubPatientResolution();
            List<PatientMedicationResponseDTO> expected = List.of(new PatientMedicationResponseDTO());
            when(medicationService.getMedicationsForPatientPortal(patientId, null, 20)).thenReturn(expected);

            List<PatientMedicationResponseDTO> result = service.getMyMedications(auth, 20);

            assertThat(result).isEqualTo(expected);
            verify(medicationService).getMedicationsForPatientPortal(patientId, null, 20);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Prescriptions
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyPrescriptions")
    class GetMyPrescriptions {

        @Test
        @DisplayName("should delegate to prescriptionService with correct patientId and locale")
        void getMyPrescriptions_delegates() {
            stubPatientResolution();
            PrescriptionResponseDTO staff = new PrescriptionResponseDTO();
            staff.setId(UUID.randomUUID());
            staff.setMedicationName("Amoxicilline");
            when(prescriptionService.getPrescriptionsForPortalPatient(patientId, Locale.ENGLISH))
                    .thenReturn(List.of(staff));

            List<PrescriptionResponseDTO> result = service.getMyPrescriptions(auth, Locale.ENGLISH);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getId()).isEqualTo(staff.getId());
            assertThat(result.get(0).getMedicationName()).isEqualTo("Amoxicilline");
            verify(prescriptionService).getPrescriptionsForPortalPatient(patientId, Locale.ENGLISH);
        }

        @Test
        @DisplayName("QA R117-R-02: the patient's copy carries no contact detail, staff record id or verification workflow")
        void getMyPrescriptions_carriesThePatientFieldsOnly() {
            stubPatientResolution();
            PrescriptionResponseDTO staff = new PrescriptionResponseDTO();
            staff.setId(UUID.randomUUID());
            staff.setMedicationName("Amoxicilline");
            staff.setStaffFullName("Dr Exemple");
            staff.setNotes("Après le repas");
            staff.setPatientEmail("patient@example.org");
            staff.setPatientPhone("+10000000000");
            staff.setStaffId(UUID.randomUUID());
            staff.setSignedByStaffId(UUID.randomUUID());
            staff.setCosignedByStaffId(UUID.randomUUID());
            staff.setPharmacistVerifiedByUserId(UUID.randomUUID());
            staff.setPharmacistVerifiedByName("Pharmacien Exemple");
            staff.setPharmacistVerificationNote("note pour le prescripteur");
            staff.setOverrideReason("motif interne");
            staff.setPediatricDoseReviewedByName("Dr Exemple");
            staff.setCdsAdvisories(List.of());
            staff.setRequiresCosign(true);
            when(prescriptionService.getPrescriptionsForPortalPatient(patientId, Locale.ENGLISH))
                    .thenReturn(List.of(staff));

            PrescriptionResponseDTO shown = service.getMyPrescriptions(auth, Locale.ENGLISH).get(0);

            assertThat(shown.getPatientEmail()).isNull();
            assertThat(shown.getPatientPhone()).isNull();
            assertThat(shown.getStaffId()).isNull();
            assertThat(shown.getSignedByStaffId()).isNull();
            assertThat(shown.getCosignedByStaffId()).isNull();
            assertThat(shown.getPharmacistVerifiedByUserId()).isNull();
            assertThat(shown.getPharmacistVerifiedByName()).isNull();
            assertThat(shown.getPharmacistVerificationNote()).isNull();
            assertThat(shown.getOverrideReason()).isNull();
            assertThat(shown.getPediatricDoseReviewedByName()).isNull();
            assertThat(shown.getCdsAdvisories()).isNull();
            assertThat(shown.isRequiresCosign()).isFalse();
            // What the patient screens read stays.
            assertThat(shown.getMedicationName()).isEqualTo("Amoxicilline");
            assertThat(shown.getStaffFullName()).isEqualTo("Dr Exemple");
            assertThat(shown.getNotes()).isEqualTo("Après le repas");
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Vital Signs
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyVitals")
    class GetMyVitals {

        @Test
        @DisplayName("should delegate to vitalSignService with correct patientId and limit")
        void getMyVitals_delegates() {
            stubPatientResolution();
            List<PatientVitalSignResponseDTO> expected = List.of(new PatientVitalSignResponseDTO());
            when(vitalSignService.getRecentVitalsForPatientPortal(patientId, 5)).thenReturn(expected);

            List<PatientVitalSignResponseDTO> result = service.getMyVitals(auth, 5);

            assertThat(result).isEqualTo(expected);
            verify(vitalSignService).getRecentVitalsForPatientPortal(patientId, 5);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Encounters
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyEncounters")
    class GetMyEncounters {

        @Test
        @DisplayName("should delegate to encounterService with correct patientId and locale")
        void getMyEncounters_delegates() {
            stubPatientResolution();
            List<EncounterResponseDTO> expected = List.of(new EncounterResponseDTO());
            when(encounterService.getEncountersForPortalPatient(patientId))
                    .thenReturn(expected);

            List<EncounterResponseDTO> result = service.getMyEncounters(auth, Locale.ENGLISH);

            assertThat(result).isEqualTo(expected);
            verify(encounterService).getEncountersForPortalPatient(patientId);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Appointments
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyAppointments")
    class GetMyAppointments {

        @Test
        void marksFutureBookingsButNotArrivedAppointmentsForPortalAndMobile() {
            stubPatientResolution();
            when(auth.getName()).thenReturn("patient");
            var future = new AppointmentResponseDTO();
            future.setAppointmentDate(java.time.LocalDate.now().plusDays(30));
            future.setStartTime(java.time.LocalTime.NOON);
            future.setStatus(com.example.hms.enums.AppointmentStatus.SCHEDULED);
            var arrived = new AppointmentResponseDTO();
            arrived.setAppointmentDate(java.time.LocalDate.now().plusDays(30));
            arrived.setStartTime(java.time.LocalTime.NOON);
            arrived.setStatus(com.example.hms.enums.AppointmentStatus.CHECKED_IN);
            when(appointmentService.getAppointmentsByPatientId(patientId, Locale.ENGLISH, "patient"))
                .thenReturn(List.of(future, arrived));

            var result = service.getMyAppointments(auth, Locale.ENGLISH);
            assertThat(result).hasSize(2);
            assertThat(future.getUpcoming()).isTrue();
            assertThat(arrived.getUpcoming()).isFalse();
        }

        @Test
        @DisplayName("should delegate with patientId, locale and username from auth")
        void getMyAppointments_delegates() {
            stubPatientResolution();
            when(auth.getName()).thenReturn("patient.john");
            List<AppointmentResponseDTO> expected = List.of(new AppointmentResponseDTO());
            when(appointmentService.getAppointmentsByPatientId(patientId, Locale.ENGLISH, "patient.john"))
                    .thenReturn(expected);

            List<AppointmentResponseDTO> result = service.getMyAppointments(auth, Locale.ENGLISH);

            assertThat(result).isEqualTo(expected);
            verify(appointmentService).getAppointmentsByPatientId(patientId, Locale.ENGLISH, "patient.john");
        }

        @Test
        @DisplayName("QA D642: returns the appointments soonest first, by date then start time")
        void getMyAppointments_inDateOrder() {
            stubPatientResolution();
            when(auth.getName()).thenReturn("patient.john");
            AppointmentResponseDTO oct30 = new AppointmentResponseDTO();
            oct30.setAppointmentDate(java.time.LocalDate.of(2026, 10, 30));
            oct30.setStartTime(java.time.LocalTime.of(9, 0));
            AppointmentResponseDTO oct28Late = new AppointmentResponseDTO();
            oct28Late.setAppointmentDate(java.time.LocalDate.of(2026, 10, 28));
            oct28Late.setStartTime(java.time.LocalTime.of(14, 0));
            AppointmentResponseDTO oct28 = new AppointmentResponseDTO();
            oct28.setAppointmentDate(java.time.LocalDate.of(2026, 10, 28));
            oct28.setStartTime(java.time.LocalTime.of(8, 30));
            when(appointmentService.getAppointmentsByPatientId(patientId, Locale.FRENCH, "patient.john"))
                    .thenReturn(List.of(oct30, oct28Late, oct28));

            assertThat(service.getMyAppointments(auth, Locale.FRENCH)).containsExactly(oct28, oct28Late, oct30);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Invoices
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyInvoices")
    class GetMyInvoices {

        @Test
        @DisplayName("should delegate to billingInvoiceService with patientId, pageable and locale")
        void getMyInvoices_delegates() {
            stubPatientResolution();
            Pageable pageable = PageRequest.of(0, 10);
            Page<BillingInvoiceResponseDTO> expected = new PageImpl<>(List.of(new BillingInvoiceResponseDTO()));
            when(billingInvoiceService.getInvoicesForPortalPatient(patientId, pageable, Locale.ENGLISH))
                    .thenReturn(expected);

            Page<BillingInvoiceResponseDTO> result = service.getMyInvoices(auth, pageable, Locale.ENGLISH);

            assertThat(result).isEqualTo(expected);
            verify(billingInvoiceService).getInvoicesForPortalPatient(patientId, pageable, Locale.ENGLISH);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Consents (read)
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyConsents")
    class GetMyConsents {

        @Test
        @DisplayName("should delegate to consentService with patientId and pageable")
        void getMyConsents_delegates() {
            stubPatientResolution();
            Pageable pageable = PageRequest.of(0, 5);
            Page<PatientConsentResponseDTO> expected = new PageImpl<>(List.of(new PatientConsentResponseDTO()));
            when(consentService.getOwnConsents(patientId, pageable)).thenReturn(expected);

            Page<PatientConsentResponseDTO> result = service.getMyConsents(auth, pageable);

            assertThat(result).isEqualTo(expected);
            // QA D4281: not the hospital-scoped read, which refuses a patient.
            verify(consentService).getOwnConsents(patientId, pageable);
            verify(consentService, org.mockito.Mockito.never()).getConsentsByPatient(any(), any());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Immunizations
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyImmunizations")
    class GetMyImmunizations {

        @Test
        @DisplayName("should delegate to immunizationService with patientId")
        void getMyImmunizations_delegates() {
            stubPatientResolution();
            List<ImmunizationResponseDTO> expected = List.of(new ImmunizationResponseDTO());
            when(immunizationService.getImmunizationsForPatientPortal(patientId)).thenReturn(expected);

            List<ImmunizationResponseDTO> result = service.getMyImmunizations(auth);

            assertThat(result).isEqualTo(expected);
            verify(immunizationService).getImmunizationsForPatientPortal(patientId);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Consultations
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyConsultations")
    class GetMyConsultations {

        @Test
        @DisplayName("should delegate to consultationService with patientId")
        void getMyConsultations_delegates() {
            stubPatientResolution();
            List<ConsultationResponseDTO> expected = List.of(new ConsultationResponseDTO());
            when(consultationService.getConsultationsForPortalPatient(patientId)).thenReturn(expected);

            List<ConsultationResponseDTO> result = service.getMyConsultations(auth);

            assertThat(result).isEqualTo(expected);
            verify(consultationService).getConsultationsForPortalPatient(patientId);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Treatment Plans
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyTreatmentPlans")
    class GetMyTreatmentPlans {

        @Test
        @DisplayName("should delegate to treatmentPlanService with patientId and pageable")
        void getMyTreatmentPlans_delegates() {
            stubPatientResolution();
            Pageable pageable = PageRequest.of(0, 10);
            Page<TreatmentPlanResponseDTO> expected = new PageImpl<>(List.of(new TreatmentPlanResponseDTO()));
            when(treatmentPlanService.listForPortalPatient(patientId, pageable)).thenReturn(expected);

            Page<TreatmentPlanResponseDTO> result = service.getMyTreatmentPlans(auth, pageable);

            assertThat(result).isEqualTo(expected);
            verify(treatmentPlanService).listForPortalPatient(patientId, pageable);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Referrals
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyReferrals")
    class GetMyReferrals {

        @Test
        @DisplayName("should delegate to referralService with patientId")
        void getMyReferrals_delegates() {
            stubPatientResolution();
            List<GeneralReferralResponseDTO> expected = List.of(new GeneralReferralResponseDTO());
            when(referralService.getReferralsForPortalPatient(patientId)).thenReturn(expected);

            List<GeneralReferralResponseDTO> result = service.getMyReferrals(auth);

            assertThat(result).isEqualTo(expected);
            verify(referralService).getReferralsForPortalPatient(patientId);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // After-Visit Summaries
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyAfterVisitSummaries")
    class GetMyAfterVisitSummaries {

        @Test
        @DisplayName("should delegate to dischargeSummaryService with patientId")
        void getMyAfterVisitSummaries_delegates() {
            stubPatientResolution();
            List<DischargeSummaryResponseDTO> expected = List.of(new DischargeSummaryResponseDTO());
            when(dischargeSummaryService.getDischargeSummariesForPortalPatient(patientId))
                    .thenReturn(expected);

            List<DischargeSummaryResponseDTO> result = service.getMyAfterVisitSummaries(auth, Locale.ENGLISH);

            assertThat(result).isEqualTo(expected);
            verify(dischargeSummaryService).getDischargeSummariesForPortalPatient(patientId);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Care Team
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyCareTeam")
    class GetMyCareTeam {

        @Test
        @DisplayName("should return care team with current PCP and history")
        void getMyCareTeam_withCurrentPcp() {
            stubPatientResolution();

            PatientPrimaryCareResponseDTO currentPcp = new PatientPrimaryCareResponseDTO();
            currentPcp.setId(UUID.randomUUID());
            currentPcp.setCurrent(true);

            PatientPrimaryCareResponseDTO historyEntry = new PatientPrimaryCareResponseDTO();
            historyEntry.setId(UUID.randomUUID());
            historyEntry.setCurrent(false);

            when(primaryCareService.getOwnPrimaryCareLinks(patientId)).thenReturn(List.of(currentPcp, historyEntry));

            CareTeamDTO result = service.getMyCareTeam(auth);

            assertThat(result.getPrimaryCare()).isNotNull();
            assertThat(result.getPrimaryCare().getId()).isEqualTo(currentPcp.getId());
            assertThat(result.getPrimaryCareHistory()).hasSize(2);
        }

        @Test
        @DisplayName("should return null primaryCare when no current PCP assigned")
        void getMyCareTeam_noPcp() {
            stubPatientResolution();

            when(primaryCareService.getOwnPrimaryCareLinks(patientId)).thenReturn(List.of());

            CareTeamDTO result = service.getMyCareTeam(auth);

            assertThat(result.getPrimaryCare()).isNull();
            assertThat(result.getPrimaryCareHistory()).isEmpty();
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Access Log
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("getMyAccessLog")
    class GetMyAccessLog {

        @Test
        @DisplayName("should return the disclosure service's entries for the resolved patient")
        void getMyAccessLog_mapsEntries() {
            stubPatientResolution();
            Pageable pageable = PageRequest.of(0, 10);

            AccessLogEntryDTO entry = AccessLogEntryDTO.builder()
                    .id(UUID.randomUUID())
                    .actor("dr.martin")
                    .eventType("PATIENT_ACCESS")
                    .entityType("PATIENT")
                    .resourceId(patientId.toString())
                    .description("Doctor viewed patient record")
                    .status("SUCCESS")
                    .timestamp(LocalDateTime.now())
                    .build();

            when(disclosureAccountingService.getEntriesAsPatientSees(patientId, null, null, pageable))
                    .thenReturn(new PageImpl<>(List.of(entry)));

            Page<AccessLogEntryDTO> result = service.getMyAccessLog(auth, pageable);

            assertThat(result.getContent()).hasSize(1);
            AccessLogEntryDTO out = result.getContent().get(0);
            assertThat(out.getActor()).isEqualTo("dr.martin");
            assertThat(out.getEventType()).isEqualTo("PATIENT_ACCESS");
            assertThat(out.getDescription()).isEqualTo("Doctor viewed patient record");
        }
    }

    @Nested
    @DisplayName("QA D1471: contact name, city and e-mail on the profile")
    class ProfileContactRules {

        private void savable() {
            stubPatientResolution();
        }

        @Test
        @DisplayName("digits only and a@b are refused on their fields")
        void refused() {
            savable();
            for (var bad : List.of(
                    java.util.Map.entry("emergencyContactName", PatientProfileUpdateDTO.builder().emergencyContactName("12345").build()),
                    java.util.Map.entry("city", PatientProfileUpdateDTO.builder().city("12345").build()),
                    java.util.Map.entry("email", PatientProfileUpdateDTO.builder().email("a@b").build()))) {
                assertThatThrownBy(() -> service.updateMyProfile(auth, bad.getValue()))
                        .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                            refused -> assertThat(refused.getField()).isEqualTo(bad.getKey()));
            }
            verify(patientRepository, never()).save(any(Patient.class));
        }

        @Test
        @DisplayName("a row stored before the rule stays editable on its other fields, resent whole")
        void existingRowsStayEditable() {
            savable();
            patient.setCity("12345");
            patient.setEmergencyContactName("12345");
            patient.setEmail("a@b");
            when(patientRepository.save(any(Patient.class))).thenAnswer(inv -> inv.getArgument(0));

            PatientProfileDTO saved = service.updateMyProfile(auth, PatientProfileUpdateDTO.builder()
                    .city("12345").emergencyContactName("12345").email("a@b").addressLine1("Secteur 15").build());

            assertThat(saved.getAddressLine1()).isEqualTo("Secteur 15");
            assertThat(saved.getCity()).isEqualTo("12345");
            assertThat(saved.getEmail()).isEqualTo("a@b");
        }
    }

    @Nested
    @DisplayName("D2730: the proxy's « Dossier de santé » reads through the proxy filter only")
    class ProxyRecordsReadThroughTheFilter {

        @Test
        @DisplayName("a VIEW_RECORDS grant reads every card through its *ForProxy read, never the patient's own")
        void everyCardIsAProxyRead() {
            UUID caregiverId = UUID.randomUUID();
            com.example.hms.model.PatientProxy grant = com.example.hms.model.PatientProxy.builder()
                .grantorPatient(patient)
                .status(com.example.hms.enums.ProxyStatus.ACTIVE)
                .permissions("VIEW_RECORDS")
                .build();
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(caregiverId));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                    patientId, caregiverId, com.example.hms.enums.ProxyStatus.ACTIVE))
                .thenReturn(Optional.of(grant));
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            PatientMedicationResponseDTO running = new PatientMedicationResponseDTO();
            running.setStatus("ACTIVE");
            when(labResultService.getLabResultsForProxy(patientId, 5))
                .thenReturn(List.of(new PatientLabResultResponseDTO()));
            when(medicationService.getMedicationsForProxy(patientId, 100)).thenReturn(List.of(running));
            when(immunizationService.getImmunizationsForProxy(patientId))
                .thenReturn(List.of(new ImmunizationResponseDTO()));
            when(labResultService.countLabResultsForProxy(patientId)).thenReturn(1L);
            when(medicationService.countMedicationsForProxy(patientId)).thenReturn(1L);
            when(vitalSignService.getRecentVitalsForProxy(patientId, 5))
                .thenReturn(List.of(new PatientVitalSignResponseDTO()));
            patient.setAllergies("Pénicilline");
            patient.setChronicConditions("VIH, Asthme");

            HealthSummaryDTO result = service.getProxyRecords(auth, patientId, Locale.FRENCH);

            assertThat(result.getRecentLabResults()).hasSize(1);
            assertThat(result.getCurrentMedications()).containsExactly(running);
            assertThat(result.getImmunizations()).hasSize(1);
            assertThat(result.getLabResultTotal()).isEqualTo(1L);
            assertThat(result.getMedicationTotal()).isEqualTo(1L);
            verify(labResultService, never()).getLabResultsForPatientPortal(any(), any(), anyInt());
            verify(labResultService, never()).countLabResultsForPatientPortal(any());
            verify(medicationService, never()).getMedicationsForPatientPortal(any(), any(), anyInt());
            verify(medicationService, never()).countMedicationsForPatientPortal(any());
            verify(immunizationService, never()).getImmunizationsForPatientPortal(any());
            assertThat(result.getRecentVitals()).hasSize(1);
            verify(vitalSignService, never()).getRecentVitalsForPatientPortal(any(), anyInt());
            // Free text that names diagnoses carries no tag: a proxy gets none of it.
            assertThat(result.getChronicConditions()).isEmpty();
            assertThat(result.getProfile().getChronicConditions()).isNull();
            assertThat(result.getAllergies()).containsExactly("Pénicilline");
        }

        @Test
        @DisplayName("QA D3901 (Rex P2): a proxy reads the blood group's value, never where and when the laboratory grouped the patient")
        void theBloodGroupReachesAProxyWithoutItsProvenance() {
            UUID caregiverId = UUID.randomUUID();
            com.example.hms.model.PatientProxy grant = com.example.hms.model.PatientProxy.builder()
                .grantorPatient(patient)
                .status(com.example.hms.enums.ProxyStatus.ACTIVE)
                .permissions("VIEW_RECORDS")
                .build();
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(caregiverId));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                    patientId, caregiverId, com.example.hms.enums.ProxyStatus.ACTIVE))
                .thenReturn(Optional.of(grant));
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            com.example.hms.service.transfusion.PatientBloodGroupStatusService status =
                org.mockito.Mockito.mock(com.example.hms.service.transfusion.PatientBloodGroupStatusService.class);
            when(status.ofOwnRecord(patient)).thenReturn(com.example.hms.payload.dto.BloodGroupStatusDTO.builder()
                .declared("A+").confirmed("B+").discrepancy(true)
                .confirmedAt(java.time.LocalDateTime.of(2026, 11, 25, 9, 30)).confirmedHospitalName("Centre Test")
                .alloImmunised(true).antibodySpecificities("anti-E").build());
            service.setBloodGroupStatus(status);

            com.example.hms.payload.dto.BloodGroupStatusDTO shown =
                service.getProxyRecords(auth, patientId, Locale.FRENCH).getProfile().getBloodGroup();

            assertThat(shown.getDeclared()).isEqualTo("A+");
            assertThat(shown.getConfirmed()).isEqualTo("B+");
            assertThat(shown.isDiscrepancy()).isTrue();
            assertThat(shown.getConfirmedAt()).isNull();
            assertThat(shown.getConfirmedHospitalName()).isNull();
            assertThat(shown.getAlloImmunised()).isNull();
            assertThat(shown.getAntibodySpecificities()).isNull();
        }
    }
}
