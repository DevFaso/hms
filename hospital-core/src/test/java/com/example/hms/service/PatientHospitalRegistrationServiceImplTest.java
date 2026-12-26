package com.example.hms.service;

import static com.example.hms.testsupport.RandomIds.withoutRandomIds;
import com.example.hms.enums.FacilityType;
import com.example.hms.enums.PatientStayStatus;
import com.example.hms.exception.PatientAlreadyRegisteredException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientHospitalRegistrationMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.PatientHospitalRegistrationRequestDTO;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.payload.dto.RegistrationDeskRow;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PatientHospitalRegistrationServiceImplTest {

    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private PatientHospitalRegistrationMapper mapper;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private AuditEventLogService auditService;
    @Mock private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;
    @Mock private com.example.hms.repository.PatientRecordSharingOptOutRepository optOutRepository;
    @Mock private com.example.hms.service.support.DeskAccountLookupThrottle lookupThrottle;
    @Mock private CrossOrganisationLinkNotifier linkNotifier;
    @Mock private com.example.hms.service.support.RecordReadScope recordReadScope;

    @InjectMocks private PatientHospitalRegistrationServiceImpl service;

    private UUID patientId, hospitalId, registrationId;
    private Patient patient;
    private Hospital hospital;
    private PatientHospitalRegistration registration;
    private PatientHospitalRegistrationResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        registrationId = UUID.randomUUID();

        patient = Patient.builder().dateOfBirth(LocalDate.of(1990, 1, 1)).build();
        patient.setId(patientId);

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("General Hospital");

        registration = PatientHospitalRegistration.builder()
            .mrn("mrn-TEST123")
            .registrationDate(LocalDate.now())
            .active(true)
            .build();
        registration.setId(registrationId);
        registration.setPatient(patient);
        registration.setHospital(hospital);

        responseDTO = new PatientHospitalRegistrationResponseDTO();
        // The existing cases are links inside the organisation; the cross-organisation rules are below.
        org.mockito.Mockito.lenient().when(organisationBoundary.sameOrganisation(any(), any())).thenReturn(true);
        // Within the desk's link budget unless a test says otherwise.
        org.mockito.Mockito.lenient().when(lookupThrottle.reserveLinkAttempt(any())).thenReturn(true);
        // QA D763: the one MRN generator, real, over the mocked repository.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "mrnGenerator",
            new PatientMrnGenerator(registrationRepository));
    }

    /**
     * QA D756 + D763 replay: RECEPTIONIST_B clicks "Lier à cet hôpital" on the
     * 409 match card, which POSTs /registrations {patientId, hospitalId: B}
     * for a patient registered only at A. The tenant-scoped findById cannot
     * see that patient from B, so the link answered 404. It must find them
     * unscoped, register them at B with B's MRN format, and audit the link.
     */
    @Test
    void qaD756_receptionistLinksAPatientRegisteredOnlyElsewhereById() {
        hospital.setCode("CNK");
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();
        // The scoped lookup would miss the patient (registered at A only).
        org.mockito.Mockito.lenient().when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.registerPatient(dto)).isEqualTo(responseDTO);

        verify(patientRepository, never()).findById(patientId);
        assertThat(registration.getMrn()).matches("CNK[0-9]{4}");
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.PATIENT_UPDATE);
        assertThat(audit.getValue().getEntityType()).isEqualTo("PatientHospitalRegistration");
        assertThat(audit.getValue().getEventDescription()).doesNotContain(registration.getMrn());
    }

    /** QA D763: the username path uses the same hospital MRN format, never "mrn-". */
    @Test
    void qaD763_usernamePathMrnUsesTheHospitalFormat() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientUsername("john.doe").hospitalName("General Hospital").build();
        when(patientRepository.findByUsernameOrEmail("john.doe")).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalByName("General Hospital")).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        service.registerPatient(dto);

        assertThat(registration.getMrn()).matches("GEN[0-9]{4}").doesNotStartWith("mrn-");
    }

    /** QA D771: the 409 speaks the request's language and names no UUID. */
    @Test
    void qaD771_alreadyRegisteredMessageIsLocalisedAndHasNoUuids() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
                .patientId(patientId).hospitalId(hospitalId).build();
            when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
            when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
            when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);

            assertThatThrownBy(() -> service.registerPatient(dto))
                .isInstanceOf(PatientAlreadyRegisteredException.class)
                .hasMessage("Ce patient est déjà enregistré dans cet établissement.")
                .hasMessageNotContaining(patientId.toString())
                .hasMessageNotContaining(hospitalId.toString());
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    // ---- registerPatient ----

    @Test
    void registerPatient_byPatientId_success() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        PatientHospitalRegistrationResponseDTO result = service.registerPatient(dto);
        assertThat(result).isEqualTo(responseDTO);
        verify(registrationRepository).save(registration);
    }

    @Test
    void registerPatient_byUsername_success() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientUsername("john.doe").hospitalName("General Hospital").build();

        when(patientRepository.findByUsernameOrEmail("john.doe")).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalByName("General Hospital")).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        PatientHospitalRegistrationResponseDTO result = service.registerPatient(dto);
        assertThat(result).isEqualTo(responseDTO);
    }

    @Test
    void registerPatient_alreadyRegistered_throws() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(PatientAlreadyRegisteredException.class);
    }

    // ---- tenant isolation ----

    @Test
    void registerPatient_foreignHospitalTarget_throwsAccessDenied() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        // Caller is pinned to a DIFFERENT hospital than the write target
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(registrationRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void registerPatient_ownHospitalTarget_succeeds() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.registerPatient(dto)).isEqualTo(responseDTO);
    }

    @Test
    void getRegistrationsByPatient_scopedToActiveHospitalForNonSuperAdmin() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        PatientHospitalRegistration foreignReg = PatientHospitalRegistration.builder().active(true).build();
        foreignReg.setId(UUID.randomUUID());
        foreignReg.setPatient(patient);
        foreignReg.setHospital(otherHospital);

        when(registrationRepository.findByPatientId(patientId))
            .thenReturn(java.util.List.of(registration, foreignReg));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        var result = service.getRegistrationsByPatient(patientId, 0, 10, null);

        assertThat(result).containsExactly(responseDTO);
    }

    @Test
    void getById_crossHospitalRowReadsAs404ForPinnedCaller() {
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.getById(registrationId))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    void registerPatient_patientNotFound_throws() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting("messageKey").isEqualTo(PatientHospitalRegistrationServiceImpl.MSG_NOT_LINKED);
    }

    @Test
    void registerPatient_hospitalNotFound_throws() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // QA D1299 (round 28; assertions changed): the refusal was an IllegalArgumentException with no
    // field; it is a FieldBusinessException (a 400, as before) naming the missing reference.
    @Test
    void registerPatient_noPatientRef_namesPatientId() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .hospitalId(hospitalId).build();

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getFieldErrors()).containsOnlyKeys("patientId"));
    }

    @Test
    void registerPatient_noHospitalRef_namesHospitalId() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).build();

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getFieldErrors()).containsOnlyKeys("hospitalId"));
    }

    /** QA D1299: an empty body names the patient and the hospital in one refusal. */
    @Test
    void registerPatient_emptyBody_namesBothReferences_D1299() {
        assertThatThrownBy(() -> service.registerPatient(PatientHospitalRegistrationRequestDTO.builder().build()))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getFieldErrors())
                    .containsOnlyKeys("patientId", "hospitalId"));
    }

    @Test
    void registerPatient_minorWithoutGuardian_throwsIllegalArg() {
        patient.setDateOfBirth(LocalDate.now().minusYears(10));
        patient.setEmergencyContactName(null);
        patient.setEmergencyContactPhone(null);
        patient.setEmergencyContactRelationship(null);
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("guardian");
    }

    // ---- getById ----

    @Test
    void getById_success() {
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.getById(registrationId)).isEqualTo(responseDTO);
    }

    @Test
    void getById_notFound() {
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getById(registrationId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---- getRegistrationsByPatient (UUID, paginated) ----

    @Test
    void getRegistrationsByPatient_byUUID_paginated() {
        when(registrationRepository.findByPatientId(patientId)).thenReturn(List.of(registration));
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        List<PatientHospitalRegistrationResponseDTO> result = service.getRegistrationsByPatient(patientId, 0, 10, null);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRegistrationsByPatient_byUUID_filteredByActive() {
        when(registrationRepository.findByPatientId(patientId)).thenReturn(List.of(registration));
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        List<PatientHospitalRegistrationResponseDTO> result = service.getRegistrationsByPatient(patientId, 0, 10, true);
        assertThat(result).hasSize(1);
    }

    /** QA D527: the chart's "registered here?" read is narrowed to the one hospital asked for. */
    @Test
    void getRegistrationsByPatientAndHospital_keepsOnlyThatHospital() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        PatientHospitalRegistration elsewhere = PatientHospitalRegistration.builder().active(true).build();
        elsewhere.setHospital(other);
        registration.setActive(true);
        when(registrationRepository.findByPatientId(patientId)).thenReturn(List.of(elsewhere, registration));
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.getRegistrationsByPatientAndHospital(patientId, hospitalId, true))
            .containsExactly(responseDTO);
        assertThat(service.getRegistrationsByPatientAndHospital(patientId, other.getId(), false)).isEmpty();
    }

    // ---- getRegistrationsByHospital ----

    /**
     * A desk-list projection row. {@code patientId == null} models a registration
     * whose patient row no longer exists — the state that used to 500 the page.
     */
    private RegistrationDeskRow deskRow(boolean active, UUID rowPatientId) {
        return new RegistrationDeskRow(
            UUID.randomUUID(), "mrn-ABC1234",
            rowPatientId, rowPatientId == null ? null : "jdoe",
            rowPatientId == null ? null : "John", null, rowPatientId == null ? null : "Doe",
            null, null, null,
            hospitalId, "General Hospital", "GH", "1 Main St",
            LocalDate.now(), active,
            PatientStayStatus.ADMITTED, null,
            null, null, null, null, null, null);
    }

    @Test
    void getRegistrationsByHospital_success() {
        RegistrationDeskRow row = deskRow(true, patientId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.findDeskRowsByHospitalId(hospitalId)).thenReturn(List.of(row));
        when(mapper.toDeskResponseDTO(row)).thenReturn(responseDTO);

        List<PatientHospitalRegistrationResponseDTO> result = service.getRegistrationsByHospital(hospitalId, 0, 10, null);
        assertThat(result).hasSize(1);
    }

    @Test
    void getRegistrationsByHospital_activeFilter_appliesToFetchedRows() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.findDeskRowsByHospitalId(hospitalId))
            .thenReturn(List.of(deskRow(false, patientId)));

        assertThat(service.getRegistrationsByHospital(hospitalId, 0, 200, true)).isEmpty();
    }

    @Test
    void getRegistrationsByHospital_otherHospital_isNotReadable() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThat(service.getRegistrationsByHospital(hospitalId, 0, 200, true)).isEmpty();
        verify(registrationRepository, never()).findDeskRowsByHospitalId(any());
    }

    @Test
    void getRegistrationsByHospital_superAdmin_readsAnyHospital() {
        RegistrationDeskRow row = deskRow(true, patientId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(registrationRepository.findDeskRowsByHospitalId(hospitalId)).thenReturn(List.of(row));
        when(mapper.toDeskResponseDTO(row)).thenReturn(responseDTO);

        assertThat(service.getRegistrationsByHospital(hospitalId, 0, 200, null)).hasSize(1);
    }

    /**
     * The production failure: registration b4dcaa91 pointed at a patient_id with
     * no matching clinical.patients row, and the whole desk 500'd. An orphan must
     * list alongside the healthy rows, not replace them with an error.
     */
    @Test
    void getRegistrationsByHospital_orphanedPatient_stillListsAlongsideHealthyRows() {
        RegistrationDeskRow healthy = deskRow(true, patientId);
        RegistrationDeskRow orphan = deskRow(true, null);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.findDeskRowsByHospitalId(hospitalId))
            .thenReturn(List.of(healthy, orphan));
        when(mapper.toDeskResponseDTO(any(RegistrationDeskRow.class))).thenReturn(responseDTO);

        assertThat(service.getRegistrationsByHospital(hospitalId, 0, 200, true))
            .as("an orphaned registration degrades to null patient details, it does not fail the page")
            .hasSize(2);
    }

    // ---- updateRegistration (UUID-based) ----

    @Test
    void updateRegistration_byUUID_success() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .currentRoom("Room A").currentBed("Bed 1").build();
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.updateRegistration(registrationId, dto)).isEqualTo(responseDTO);
    }

    /** QA D1430: ending a registration takes a reason, kept on the row and audited; reactivating clears it. */
    @Test
    void deactivatingNeedsAReasonKeepsItAndReactivatingClearsIt() {
        registration.setActive(true);
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));

        for (String blank : new String[] {null, "", "  "}) {
            PatientHospitalRegistrationRequestDTO refused = PatientHospitalRegistrationRequestDTO.builder()
                .active(false).deactivationReason(blank).build();
            assertThatThrownBy(() -> service.updateRegistration(registrationId, refused))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    ex -> assertThat(ex.getField()).isEqualTo("deactivationReason"));
            assertThat(registration.isActive()).isTrue();
        }
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);
        service.updateRegistration(registrationId, PatientHospitalRegistrationRequestDTO.builder()
            .active(false).deactivationReason("  Parti vivre ailleurs ").build());
        assertThat(registration.isActive()).isFalse();
        assertThat(registration.getDeactivationReason()).isEqualTo("Parti vivre ailleurs");
        verify(auditService).logEvent(org.mockito.ArgumentMatchers.argThat(event ->
            "Patient registration deactivated".equals(event.getEventDescription())));

        // Still inactive, another field edited: nothing to ask, the reason stays.
        service.updateRegistration(registrationId, PatientHospitalRegistrationRequestDTO.builder()
            .active(false).currentRoom("12").build());
        assertThat(registration.getDeactivationReason()).isEqualTo("Parti vivre ailleurs");

        when(hospitalRepository.findClinicalById(registration.getHospital().getId()))
            .thenReturn(Optional.of(registration.getHospital()));
        service.updateRegistration(registrationId, PatientHospitalRegistrationRequestDTO.builder().active(true).build());
        assertThat(registration.isActive()).isTrue();
        assertThat(registration.getDeactivationReason()).isNull();
    }

    /** RCPT-CLIN: the desk's form no longer holds the note, and its PUT emptied what an administrator wrote. */
    @Test
    void aReceptionistsUpdateKeepsTheStoredDischargeNote_anAdministratorsWritesIt() {
        registration.setReadyForDischargeNote("Sortie apr\u00e8s avis");
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);
        try {
            signIn("ROLE_RECEPTIONIST");
            service.updateRegistration(registrationId, PatientHospitalRegistrationRequestDTO.builder()
                .currentRoom("Room A").readyForDischargeNote("").build());
            assertThat(registration.getReadyForDischargeNote()).isEqualTo("Sortie apr\u00e8s avis");
            assertThat(registration.getCurrentRoom()).isEqualTo("Room A");

            signIn("ROLE_HOSPITAL_ADMIN");
            service.updateRegistration(registrationId, PatientHospitalRegistrationRequestDTO.builder()
                .readyForDischargeNote("Autre").build());
            assertThat(registration.getReadyForDischargeNote()).isEqualTo("Autre");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private static void signIn(String role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("someone", "n/a",
                org.springframework.security.core.authority.AuthorityUtils.createAuthorityList(role)));
    }

    @Test
    void reactivationAtAProvider_isRefusedAsRegisterPatientRefusesIt() {
        // A legacy (or planted) inactive registration at a pharmacy.
        hospital.setFacilityType(FacilityType.PHARMACY);
        registration.setActive(false);
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(registrationRepository.findByMrnAndHospitalName("mrn-TEST123", "General Hospital"))
            .thenReturn(Optional.of(registration));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO reactivate = PatientHospitalRegistrationRequestDTO.builder()
            .hospitalName("General Hospital").active(true).build();

        Throwable asUpdate = catchThrowable(() -> service.updateRegistration(registrationId, reactivate));
        registration.setActive(false);
        Throwable asPatch = catchThrowable(() -> service.patchRegistration("mrn-TEST123", reactivate));
        Throwable asRegister = catchThrowable(() -> service.registerPatient(PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build()));

        assertThat(asRegister).isInstanceOf(ResourceNotFoundException.class);
        assertThat(asUpdate).hasSameClassAs(asRegister).hasMessage(asRegister.getMessage());
        assertThat(asPatch).hasSameClassAs(asRegister).hasMessage(asRegister.getMessage());
        verify(registrationRepository, never()).save(any());
    }

    @Test
    void reactivationAtAHospital_goesThrough() {
        registration.setActive(false);
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.updateRegistration(registrationId,
            PatientHospitalRegistrationRequestDTO.builder().active(true).build())).isEqualTo(responseDTO);
        assertThat(registration.isActive()).isTrue();
    }

    @Test
    void updateRegistration_byUUID_notFound() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder().build();
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateRegistration(registrationId, dto))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---- patchRegistration ----

    @Test
    void patchRegistration_byMrn_success() {
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .hospitalName("General Hospital").currentBed("Bed 2").build();
        when(registrationRepository.findByMrnAndHospitalName("mrn-TEST123", "General Hospital"))
            .thenReturn(Optional.of(registration));
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);

        assertThat(service.patchRegistration("mrn-TEST123", dto)).isEqualTo(responseDTO);
    }

    // ---- deregisterPatient ----

    @Test
    void deregisterPatient_byUUID_success() {
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.of(registration));
        service.deregisterPatient(registrationId);
        // The record's home is stored, under its lock, before the registration it may have been read from goes.
        var order = org.mockito.Mockito.inOrder(organisationBoundary, registrationRepository);
        order.verify(organisationBoundary).lockHome(registration.getPatient());
        order.verify(registrationRepository).delete(registration);
    }

    @Test
    void deregisterPatient_byUUID_notFound() {
        when(registrationRepository.findById(registrationId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deregisterPatient(registrationId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---- getPatientsRegisteredInMultipleHospitals ----

    /** A verified super-admin in global view reads the platform's list. */
    @Test
    void getPatientsRegisteredInMultipleHospitals_delegates() {
        when(recordReadScope.actingHospitalIdOrNullForGlobal()).thenReturn(null);
        when(registrationRepository.findPatientsRegisteredInMultipleHospitals()).thenReturn(List.of());
        assertThat(service.getPatientsRegisteredInMultipleHospitals()).isEmpty();
    }

    /** At a hospital: its own patients, and of each patient's other hospitals only the readable ones. */
    @Test
    void getPatientsRegisteredInMultipleHospitals_atAHospitalNamesOnlyTheReadableHospitals() {
        UUID shared = UUID.randomUUID();
        UUID notShared = UUID.randomUUID();
        UUID otherReadable = UUID.randomUUID();
        UUID otherWithheld = UUID.randomUUID();
        PatientMultiHospitalSummaryDTO sharedHere = summaryRow(shared, hospitalId);
        PatientMultiHospitalSummaryDTO sharedThere = summaryRow(shared, otherReadable);
        when(recordReadScope.actingHospitalIdOrNullForGlobal()).thenReturn(hospitalId);
        when(registrationRepository.findPatientsRegisteredInMultipleHospitalsIncluding(hospitalId)).thenReturn(List.of(
            sharedHere, sharedThere, summaryRow(shared, otherWithheld),
            summaryRow(notShared, hospitalId), summaryRow(notShared, otherWithheld)));
        // The whole list is one question to the sharing rule, whatever the number of patients.
        when(recordReadScope.registrationHospitalIdsByPatient(java.util.Map.of(
                shared, java.util.Set.of(hospitalId, otherReadable, otherWithheld),
                notShared, java.util.Set.of(hospitalId, otherWithheld)), hospitalId))
            .thenReturn(java.util.Map.of(shared, java.util.Set.of(hospitalId, otherReadable),
                notShared, java.util.Set.of(hospitalId)));

        assertThat(service.getPatientsRegisteredInMultipleHospitals()).containsExactly(sharedHere, sharedThere);
        org.mockito.Mockito.verify(recordReadScope, org.mockito.Mockito.never()).readableHospitalIds(any(), any());
        // What was named of another hospital is accounted: the patient who is not shown is not.
        org.mockito.Mockito.verify(recordReadScope).recordReachOfMany(
            org.mockito.ArgumentMatchers.eq(java.util.Map.of(shared, List.of(hospitalId, otherReadable))),
            org.mockito.ArgumentMatchers.eq(hospitalId), any());
        org.mockito.Mockito.verify(registrationRepository, org.mockito.Mockito.never())
            .findPatientsRegisteredInMultipleHospitals();
    }

    private static PatientMultiHospitalSummaryDTO summaryRow(UUID patientId, UUID atHospitalId) {
        return PatientMultiHospitalSummaryDTO.builder().patientId(patientId).patientName("Test Patient")
            .hospitalId(atHospitalId).hospitalName("Hospital").build();
    }

    // ---- linking a patient of another organisation ----

    private static final String PHONE = "+22670001234";

    private void anotherOrganisationsPatient() {
        org.mockito.Mockito.lenient().when(organisationBoundary.sameOrganisation(any(), any())).thenReturn(false);
        patient.setFirstName("Awa");
        patient.setLastName("Test");
        patient.setPhoneNumberPrimary(PHONE);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
    }

    private PatientHospitalRegistrationRequestDTO.PatientHospitalRegistrationRequestDTOBuilder identity() {
        return PatientHospitalRegistrationRequestDTO.builder().patientId(patientId).hospitalId(hospitalId)
            .firstName("awa").lastName("TEST").dateOfBirth(LocalDate.of(1990, 1, 1)).phone("70 00 12 34")
            .patientPresentAttested(true);
    }

    private void linkGoesThrough(PatientHospitalRegistrationRequestDTO dto) {
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        when(registrationRepository.existsByMrnAndHospitalId(anyString(), eq(hospitalId))).thenReturn(false);
        when(mapper.toEntity(dto, patient, hospital)).thenReturn(registration);
        when(registrationRepository.save(registration)).thenReturn(registration);
        when(mapper.toResponseDTO(registration)).thenReturn(responseDTO);
    }

    private void assertNotLinked(PatientHospitalRegistrationRequestDTO dto) {
        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting("messageKey").isEqualTo(PatientHospitalRegistrationServiceImpl.MSG_NOT_LINKED);
        verify(registrationRepository, never()).save(any());
        verify(linkNotifier, never()).notifyLinked(any(), any());
        verify(lookupThrottle).reserveLinkAttempt(any());
        verify(lookupThrottle).auditLinkRefusal(any(), eq(hospitalId));
    }

    @Test
    void anotherOrganisationsPatient_byBareId_isRefusedAsAnUnknownOne() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));

        assertNotLinked(PatientHospitalRegistrationRequestDTO.builder().patientId(patientId).hospitalId(hospitalId).build());
    }

    @Test
    void anotherOrganisationsPatient_byUsernameOrEmail_isRefusedAsAnUnknownOne() {
        anotherOrganisationsPatient();
        when(patientRepository.findByUsernameOrEmail("awa@example.org")).thenReturn(Optional.of(patient));

        assertNotLinked(PatientHospitalRegistrationRequestDTO.builder().patientUsername("awa@example.org")
            .hospitalId(hospitalId).build());
    }

    @Test
    void unknownUsername_getsTheSameAnswerAsAnotherOrganisationsPatient() {
        anotherOrganisationsPatient();
        when(patientRepository.findByUsernameOrEmail("nobody")).thenReturn(Optional.empty());
        when(patientRepository.findByUsernameOrEmail("awa.t")).thenReturn(Optional.of(patient));

        Throwable unknown = catchThrowable(() -> service.registerPatient(PatientHospitalRegistrationRequestDTO.builder()
            .patientUsername("nobody").hospitalId(hospitalId).build()));
        Throwable foreign = catchThrowable(() -> service.registerPatient(PatientHospitalRegistrationRequestDTO.builder()
            .patientUsername("awa.t").hospitalId(hospitalId).build()));

        assertThat(unknown).isInstanceOf(ResourceNotFoundException.class);
        assertThat(foreign).hasSameClassAs(unknown).hasMessage(unknown.getMessage());
    }

    @Test
    void anotherOrganisationsPatient_onAMatchingIdentity_isLinkedAuditedAndTold() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        assertThat(service.registerPatient(dto)).isEqualTo(responseDTO);

        verify(linkNotifier).notifyLinked(patient, hospital);
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditService).logEvent(audit.capture());
        assertThat(audit.getValue().getPatientId()).isEqualTo(patientId);
        assertThat(audit.getValue().getEventDescription()).contains("from another organisation, patient present");
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> details = (java.util.Map<String, Object>) audit.getValue().getDetails();
        assertThat(details).containsEntry("crossOrganisation", true).containsEntry("patientPresentAttested", true)
            .containsEntry("matchedOn", "PHONE");
        // The audit names what matched, never the values typed.
        assertThat(withoutRandomIds(details.toString())).doesNotContain("1234").doesNotContain("Awa");
    }

    /** Runs {@code link} inside a transaction that is still open, then ends it as {@code committed} says. */
    private void inATransactionThat(boolean committed, Runnable link) {
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            link.run();
            // Nothing of the link's success is recorded while its transaction can still roll back.
            verify(auditService, never()).logEvent(any());
            for (var synchronization : org.springframework.transaction.support.TransactionSynchronizationManager
                    .getSynchronizations()) {
                if (committed) {
                    synchronization.afterCommit();
                }
                synchronization.afterCompletion(committed
                    ? org.springframework.transaction.support.TransactionSynchronization.STATUS_COMMITTED
                    : org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void aLinkThatRollsBack_leavesNoSuccessAudit_andACommittedOneLeavesOne() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        inATransactionThat(false, () -> service.registerPatient(dto));
        verify(auditService, never()).logEvent(any());

        inATransactionThat(true, () -> service.registerPatient(dto));
        verify(auditService).logEvent(org.mockito.ArgumentMatchers.argThat(event ->
            patientId.equals(event.getPatientId()) && hospitalId.equals(event.getHospitalId())));
    }

    @Test
    void aSameOrganisationLinkThatRollsBack_leavesNoSuccessAudit() {
        org.mockito.Mockito.lenient().when(organisationBoundary.sameOrganisation(any(), any())).thenReturn(true);
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        linkGoesThrough(dto);

        inATransactionThat(false, () -> service.registerPatient(dto));
        verify(auditService, never()).logEvent(any());
    }

    // ── the record's home (PatientHome): hospital, else organisation stamp, read from the record only ─────────

    private Organization organisationOfTheLinkingHospital() {
        Organization organisation = new Organization();
        organisation.setId(UUID.randomUUID());
        hospital.setOrganization(organisation);
        return organisation;
    }

    @Test
    void aLinkKeepsTheHomeHospitalOfTheRecord() {
        anotherOrganisationsPatient();
        organisationOfTheLinkingHospital();
        UUID home = UUID.randomUUID();
        UUID homeOrganisation = UUID.randomUUID();
        patient.setHospitalId(home);
        patient.setOrganizationId(homeOrganisation);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        service.registerPatient(dto);

        assertThat(patient.getHospitalId()).isEqualTo(home);
        assertThat(patient.getOrganizationId()).isEqualTo(homeOrganisation);
        verify(patientRepository, never()).save(patient);
    }

    @Test
    void aLinkKeepsTheOrganisationStampOfARecordWithoutAHomeHospital() {
        anotherOrganisationsPatient();
        organisationOfTheLinkingHospital();
        UUID stamped = UUID.randomUUID();
        patient.setHospitalId(null);
        patient.setOrganizationId(stamped);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        service.registerPatient(dto);

        assertThat(patient.getHospitalId()).isNull();
        assertThat(patient.getOrganizationId()).isEqualTo(stamped);
        verify(patientRepository, never()).save(patient);
    }

    @Test
    void aLinkTakesTheRecordsLockFirst_andKeepsTheHomeItsEarlierRegistrationGave() {
        anotherOrganisationsPatient();
        organisationOfTheLinkingHospital();
        patient.setHospitalId(null);
        patient.setOrganizationId(null);
        UUID earlier = UUID.randomUUID();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        // Under the lock, a record known only by an earlier registration is given that hospital (the boundary's).
        org.mockito.Mockito.doAnswer(call -> {
            patient.setHospitalId(earlier);
            return null;
        }).when(organisationBoundary).lockHome(patient);
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        service.registerPatient(dto);

        var order = org.mockito.Mockito.inOrder(organisationBoundary, registrationRepository);
        order.verify(organisationBoundary).lockHome(patient);
        order.verify(organisationBoundary).sameOrganisation(patient, hospital);
        order.verify(registrationRepository).save(any());
        assertThat(patient.getHospitalId()).isEqualTo(earlier);
        verify(patientRepository, never()).save(patient);
    }

    @Test
    void aRecordWithNoHomeAtAllTakesTheLinkingHospital() {
        anotherOrganisationsPatient();
        Organization organisation = organisationOfTheLinkingHospital();
        patient.setHospitalId(null);
        patient.setOrganizationId(null);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        service.registerPatient(dto);

        assertThat(patient.getHospitalId()).isEqualTo(hospitalId);
        assertThat(patient.getOrganizationId()).isEqualTo(organisation.getId());
        verify(patientRepository).save(patient);
    }

    @Test
    void anotherOrganisationsPatient_byRecordNumber_isLinked() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistration elsewhere = PatientHospitalRegistration.builder().mrn("TNM0042").build();
        when(registrationRepository.findByPatientId(patientId)).thenReturn(List.of(elsewhere));
        PatientHospitalRegistrationRequestDTO dto = identity().phone(null).recordNumber(" tnm0042 ").build();
        linkGoesThrough(dto);

        assertThat(service.registerPatient(dto)).isEqualTo(responseDTO);
    }

    @Test
    void anotherOrganisationsPatient_whoseNameDiffers_isRefused() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));

        assertNotLinked(identity().lastName("Other").build());
    }

    @Test
    void anotherOrganisationsPatient_whoseBirthDateDiffers_isRefused() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));

        assertNotLinked(identity().dateOfBirth(LocalDate.of(1990, 1, 2)).build());
    }

    @Test
    void anotherOrganisationsPatient_whosePhoneDiffers_isRefused() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));

        assertNotLinked(identity().phone("70 00 99 99").build());
    }

    @Test
    void anotherOrganisationsPatient_everyIdentifierTypedMustMatch() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        patient.setNationalUniqueId("123456789012");

        // The phone matches, the national id typed beside it does not.
        assertNotLinked(identity().nationalUniqueId("123456789099").build());
    }

    @Test
    void anotherOrganisationsPatient_whoClosedSharing_isRefusedAsAnUnknownOne() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patientId)).thenReturn(true);

        assertNotLinked(identity().build());
    }

    @Test
    void anIdentityWithoutTheAttestation_isRefusedOnItsField_beforeAnyPatientIsLookedUp() {
        PatientHospitalRegistrationRequestDTO dto = identity().patientPresentAttested(false).build();

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("patientPresentAttested");
        verify(patientRepository, never()).findByIdUnscoped(any());
    }

    @Test
    void anIdentityWithoutAStrongIdentifier_isRefusedOnItsField_beforeAnyPatientIsLookedUp() {
        PatientHospitalRegistrationRequestDTO dto = identity().phone(null).build();

        assertThatThrownBy(() -> service.registerPatient(dto))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("phone");
        verify(patientRepository, never()).findByIdUnscoped(any());
    }

    @Test
    void aDeskThatUsedUpItsRefusals_getsLimitReached_whateverItNames() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(lookupThrottle.blocked(any())).thenReturn(true);

        assertThatThrownBy(() -> service.registerPatient(identity().build()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo(PatientHospitalRegistrationServiceImpl.MSG_LIMIT_REACHED);
        verify(patientRepository, never()).findByIdUnscoped(any());
        verify(lookupThrottle).auditLinkLimited(any(), eq(hospitalId));
    }

    @Test
    void aLinkFromAnotherOrganisation_takesItsPlaceInTheBudgetBeforeTheRecordIsCompared() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(lookupThrottle.reserveLinkAttempt(any())).thenReturn(false);

        assertThatThrownBy(() -> service.registerPatient(identity().build()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo(PatientHospitalRegistrationServiceImpl.MSG_LIMIT_REACHED);
        verify(optOutRepository, never()).existsByPatient_IdAndRevokedAtIsNull(any());
        verify(registrationRepository, never()).save(any());
        verify(lookupThrottle).auditLinkLimited(any(), eq(hospitalId));
    }

    @Test
    void aLinkFromAnotherOrganisationThatGoesThrough_alsoTookItsPlace() {
        anotherOrganisationsPatient();
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        PatientHospitalRegistrationRequestDTO dto = identity().build();
        linkGoesThrough(dto);

        service.registerPatient(dto);

        verify(lookupThrottle).reserveLinkAttempt(any());
        verify(lookupThrottle, never()).auditLinkRefusal(any(), any());
    }

    @Test
    void aPatientOfTheOrganisation_isLinkedByIdAsBefore_withoutNotice() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        PatientHospitalRegistrationRequestDTO dto = PatientHospitalRegistrationRequestDTO.builder()
            .patientId(patientId).hospitalId(hospitalId).build();
        linkGoesThrough(dto);

        assertThat(service.registerPatient(dto)).isEqualTo(responseDTO);
        verify(linkNotifier, never()).notifyLinked(any(), any());
        verify(optOutRepository, never()).existsByPatient_IdAndRevokedAtIsNull(any());
    }
}
