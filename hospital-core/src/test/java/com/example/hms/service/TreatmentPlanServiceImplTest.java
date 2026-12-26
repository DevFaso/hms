package com.example.hms.service;

import com.example.hms.enums.TreatmentPlanReviewAction;
import com.example.hms.enums.TreatmentPlanStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.TreatmentPlanMapper;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.treatment.TreatmentPlan;
import com.example.hms.model.treatment.TreatmentPlanFollowUp;
import com.example.hms.model.treatment.TreatmentPlanReview;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanFollowUpDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanFollowUpRequestDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanRequestDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanReviewDTO;
import com.example.hms.payload.dto.clinical.treatment.TreatmentPlanReviewRequestDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TreatmentPlanFollowUpRepository;
import com.example.hms.repository.TreatmentPlanRepository;
import com.example.hms.repository.TreatmentPlanReviewRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TreatmentPlanServiceImplTest {

    // QA D1232 (round 24): the refusals are message keys now; the assertions
    // read them in English through the real bundles (set up in setUp).
    @org.junit.jupiter.api.AfterEach
    void resetRefusalLocale() {
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        com.example.hms.security.CallerIdentityTestSupport.clear();
    }

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock private TreatmentPlanRepository treatmentPlanRepository;
    @Mock private TreatmentPlanFollowUpRepository treatmentPlanFollowUpRepository;
    @Mock private TreatmentPlanReviewRepository treatmentPlanReviewRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private TreatmentPlanMapper treatmentPlanMapper;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;

    @InjectMocks private TreatmentPlanServiceImpl service;

    private UUID patientId, hospitalId, encounterId, assignmentId, authorId, supervisingId, signOffId, planId;
    private Patient patient;
    private Hospital hospital;
    private Encounter encounter;
    private UserRoleHospitalAssignment assignment;
    private Staff author, supervising, signOff;
    private TreatmentPlan plan;
    private TreatmentPlanRequestDTO requestDTO;
    private TreatmentPlanResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        encounterId = UUID.randomUUID();
        assignmentId = UUID.randomUUID();
        authorId = UUID.randomUUID();
        supervisingId = UUID.randomUUID();
        signOffId = UUID.randomUUID();
        planId = UUID.randomUUID();

        patient = new Patient();
        patient.setId(patientId);

        hospital = new Hospital();
        hospital.setId(hospitalId);

        encounter = new Encounter();
        encounter.setId(encounterId);
        encounter.setHospital(hospital);
        encounter.setPatient(patient);

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(assignmentId);
        assignment.setHospital(hospital);

        author = new Staff();
        author.setId(authorId);
        author.setHospital(hospital);
        com.example.hms.security.CallerIdentityTestSupport.actAs(author, hospital);

        supervising = new Staff();
        supervising.setId(supervisingId);
        supervising.setHospital(hospital);

        signOff = new Staff();
        signOff.setId(signOffId);
        signOff.setHospital(hospital);

        plan = TreatmentPlan.builder()
                .patient(patient)
                .hospital(hospital)
                .encounter(encounter)
                .assignment(assignment)
                .author(author)
                .supervisingStaff(supervising)
                .signOffBy(signOff)
                .problemStatement("Pain management")
                .build();
        plan.setId(planId);

        requestDTO = TreatmentPlanRequestDTO.builder()
                .patientId(patientId)
                .hospitalId(hospitalId)
                .encounterId(encounterId)
                .assignmentId(assignmentId)
                .authorStaffId(authorId)
                .supervisingStaffId(supervisingId)
                .signOffStaffId(signOffId)
                .problemStatement("Pain management")
                .build();

        responseDTO = TreatmentPlanResponseDTO.builder()
                .id(planId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .status(TreatmentPlanStatus.DRAFT)
                .problemStatement("Pain management")
                .build();

        // Sonar S6809: production wires `self` via setSelf(@Lazy ...).
        // Point self at the SUT here so listAll(...) → self.listByHospital(...)
        // doesn't NPE in the unit test.
        service.setSelf(service);
    }

    // ---- create ----

    @Test
    void create_success() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.create(requestDTO);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(planId);
        verify(treatmentPlanRepository).save(plan);
    }

    @Test
    void create_patientNotFound_throws() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

        assertThatExceptionOfType(ResourceNotFoundException.class)
                .isThrownBy(() -> service.create(requestDTO))
                .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("patient.notFound"));
    }

    @Test
    void create_usesUnscopedPatientLookup() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        service.create(requestDTO);
        verify(patientRepository).findByIdUnscoped(patientId);
    }

    @Test
    void create_hospitalNotFound_throws() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "hospital.notFound");
    }

    @Test
    void create_encounterNotFound_throws() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "encounter.notfound");
    }

    @Test
    void create_assignmentNotFound_throws() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "roleAssignment.notFound");
    }

    @Test
    void create_authorNotFound_throws() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(staffRepository.findById(authorId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "staff.notFound");
    }

    @Test
    void create_noEncounter_success() {
        requestDTO.setEncounterId(null);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.create(requestDTO);
        assertThat(result).isNotNull();
    }

    @Test
    void create_noOptionalStaff_success() {
        requestDTO.setSupervisingStaffId(null);
        requestDTO.setSignOffStaffId(null);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.create(requestDTO);
        assertThat(result).isNotNull();
    }

    @Test
    void create_assignmentHospitalMismatch_throws() {
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        assignment.setHospital(otherHospital);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                // QA D1232 (round 24): a keyed refusal, read through the bundles (was an English IllegalStateException).
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasMessageContaining("The assignment belongs to another hospital.");
    }

    @Test
    void create_authorHospitalMismatch_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        author.setHospital(other);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("staff must belong to hospital");
    }

    @Test
    void create_encounterHospitalMismatch_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        encounter.setHospital(other);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                // QA D1232 (round 24): a keyed refusal, read through the bundles (was an English IllegalStateException).
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasMessageContaining("The encounter belongs to another hospital.");
    }

    @Test
    void create_encounterPatientMismatch_throws() {
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        encounter.setPatient(other);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                // QA D1232 (round 24): a keyed refusal, read through the bundles (was an English IllegalStateException).
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .hasMessageContaining("same patient");
    }

    @Test
    void create_withFollowUps_success() {
        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Check-up")
                .instructions("Follow up in 2 weeks")
                .dueOn(LocalDate.now().plusWeeks(2))
                .build();
        requestDTO.setFollowUps(List.of(fuReq));

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.create(requestDTO);
        assertThat(result).isNotNull();
    }

    // ---- update ----

    @Test
    void update_success() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        doNothing().when(treatmentPlanMapper).applyRequest(eq(plan), eq(requestDTO), any());
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.update(planId, requestDTO);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(planId);
    }

    @Test
    void update_planNotFound_throws() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(planId, requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "treatmentPlan.notFound");
    }

    // ---- getById ----

    @Test
    void getById_success() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.getById(planId);

        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(planId);
    }

    @Test
    void getById_notFound_throws() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(planId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "treatmentPlan.notFound");
    }

    // ---- listByPatient ----

    @Test
    void listByPatient_success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));
        when(treatmentPlanRepository.findAllByPatientId(patientId, pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listByPatient(patientId, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void d1910_thePatientReadsApprovedPlansOnly() {
        // QA D1910 class (round 53): the patient read the author's draft and in-review plans.
        Pageable pageable = PageRequest.of(0, 10);
        when(treatmentPlanRepository.findAllByPatientIdAndStatusIn(patientId,
                java.util.EnumSet.of(com.example.hms.enums.TreatmentPlanStatus.APPROVED), pageable))
            .thenReturn(new PageImpl<>(List.of(plan)));
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        assertThat(service.listForPortalPatient(patientId, pageable).getContent()).hasSize(1);
        verify(treatmentPlanRepository, never()).findAllByPatientId(any(), any());
    }

    // ---- listByHospital ----

    @Test
    void listByHospital_withStatus_success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));
        when(treatmentPlanRepository.findAllByHospitalIdAndStatus(hospitalId, TreatmentPlanStatus.DRAFT, pageable))
                .thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listByHospital(hospitalId, TreatmentPlanStatus.DRAFT, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void listByHospital_noStatus_success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));
        when(treatmentPlanRepository.findAllByHospitalId(hospitalId, pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listByHospital(hospitalId, null, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    // ---- QA r111 P3-01 (review): follow-up assignees ----

    private Staff leftStaff(Hospital at) {
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setHospital(at);
        staff.setActive(false);
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setFirstName("Parti");
        user.setLastName("FICTIF");
        user.setActive(true);
        staff.setUser(user);
        return staff;
    }

    @Test
    void r111_aFollowUpAssigneeFromAnotherHospitalReadsAsUnknownAndIsNeverNamed() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        Staff foreign = leftStaff(other);
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").assignedStaffId(foreign.getId()).build();

        assertThatThrownBy(() -> service.addFollowUp(planId, fuReq))
                .isInstanceOf(ResourceNotFoundException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("FICTIF"));
        verify(treatmentPlanFollowUpRepository, org.mockito.Mockito.never()).save(any());

        TreatmentPlanFollowUpRequestDTO inList = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").assignedStaffId(foreign.getId()).build();
        when(staffRepository.findAllById(any())).thenReturn(List.of(foreign));
        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "applyFollowUps", plan, List.of(inList)))
                .isInstanceOf(ResourceNotFoundException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("FICTIF"));
    }

    @Test
    void r111_aFollowUpKeptForALeftPractitionerStaysButAnotherOneIsRefused() {
        Staff left = leftStaff(hospital);
        plan.addFollowUp(TreatmentPlanFollowUp.builder().label("Revue").assignedStaff(left).build());
        when(staffRepository.findAllById(any())).thenReturn(List.of(left));
        TreatmentPlanFollowUpRequestDTO kept = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").assignedStaffId(left.getId()).build();
        TreatmentPlanFollowUpRequestDTO added = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Nouvelle revue").assignedStaffId(left.getId()).build();

        // The follow-up already theirs survives an edit of the plan.
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "applyFollowUps", plan, List.of(kept));
        assertThat(plan.getFollowUps()).extracting(TreatmentPlanFollowUp::getAssignedStaff).containsExactly(left);

        // A second follow-up for them is new work.
        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "applyFollowUps", plan, List.of(kept, added)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                        .isEqualTo("practitioner.inactive"));
    }

    @Test
    void r111_swappingAPractitionerWhoLeftOntoAnotherTaskIsNewWork() {
        // Review of #1732: the left practitioner keeps no right to the other task by swapping names with a colleague.
        Staff left = leftStaff(hospital);
        Staff colleague = leftStaff(hospital);
        colleague.setActive(true);
        plan.addFollowUp(TreatmentPlanFollowUp.builder().label("Revue").assignedStaff(left).build());
        plan.addFollowUp(TreatmentPlanFollowUp.builder().label("Pansement").assignedStaff(colleague).build());
        when(staffRepository.findAllById(any())).thenReturn(List.of(left, colleague));
        TreatmentPlanFollowUpRequestDTO reviewToColleague = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").assignedStaffId(colleague.getId()).build();
        TreatmentPlanFollowUpRequestDTO dressingToLeft = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Pansement").assignedStaffId(left.getId()).build();

        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "applyFollowUps", plan, List.of(reviewToColleague, dressingToLeft)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                        .isEqualTo("practitioner.inactive"));
    }

    @Test
    void reviewOf1734_swappingTwoFollowUpsWithTheSameLabelButOtherDatesIsNewWork() {
        // Two « Revue » tasks, a week apart: the one who left keeps their own, never the other by a swap of names.
        Staff left = leftStaff(hospital);
        Staff colleague = leftStaff(hospital);
        colleague.setActive(true);
        java.time.LocalDate firstWeek = java.time.LocalDate.of(2027, 1, 4);
        java.time.LocalDate secondWeek = firstWeek.plusDays(7);
        Runnable seed = () -> {
            plan.clearFollowUps();
            TreatmentPlanFollowUp first = TreatmentPlanFollowUp.builder()
                    .label("Revue").dueOn(firstWeek).assignedStaff(left).build();
            first.setId(UUID.randomUUID());
            TreatmentPlanFollowUp second = TreatmentPlanFollowUp.builder()
                    .label("Revue").dueOn(secondWeek).assignedStaff(colleague).build();
            second.setId(UUID.randomUUID());
            plan.addFollowUp(first);
            plan.addFollowUp(second);
        };
        seed.run();
        when(staffRepository.findAllById(any())).thenReturn(List.of(left, colleague));

        // Unchanged (case and spacing aside), both are kept: the one who left still has their own week.
        TreatmentPlanFollowUpRequestDTO firstKept = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").dueOn(firstWeek).assignedStaffId(left.getId()).build();
        TreatmentPlanFollowUpRequestDTO secondKept = TreatmentPlanFollowUpRequestDTO.builder()
                .label(" revue ").dueOn(secondWeek).assignedStaffId(colleague.getId()).build();
        org.assertj.core.api.Assertions.assertThatCode(() -> org.springframework.test.util.ReflectionTestUtils
                .invokeMethod(service, "applyFollowUps", plan, List.of(firstKept, secondKept)))
                .doesNotThrowAnyException();
        seed.run();

        // Swapped, the second week is new work for the one who left.
        TreatmentPlanFollowUpRequestDTO firstToColleague = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").dueOn(firstWeek).assignedStaffId(colleague.getId()).build();
        TreatmentPlanFollowUpRequestDTO secondToLeft = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Revue").dueOn(secondWeek).assignedStaffId(left.getId()).build();
        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "applyFollowUps", plan, List.of(firstToColleague, secondToLeft)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                        .isEqualTo("practitioner.inactive"));
    }

    @Test
    void reviewOf1746_aLabelOrInstructionsTextCannotPoseAsAnotherTask() {
        // Label « Review », instructions « x|2026-12-22|y », due on the 21st, against label « Review|2026-12-21|x »,
        // instructions « y », due on the 22nd: one text key read both the same; they are two tasks.
        Staff left = leftStaff(hospital);
        java.time.LocalDate the21st = java.time.LocalDate.of(2026, 12, 21);
        TreatmentPlanFollowUp kept = TreatmentPlanFollowUp.builder()
                .label("Review").instructions("x|2026-12-22|y").dueOn(the21st).assignedStaff(left).build();
        kept.setId(UUID.randomUUID());
        plan.addFollowUp(kept);
        when(staffRepository.findAllById(any())).thenReturn(List.of(left));
        TreatmentPlanFollowUpRequestDTO other = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Review|2026-12-21|x").instructions("y").dueOn(the21st.plusDays(1))
                .assignedStaffId(left.getId()).build();

        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "applyFollowUps", plan, List.of(other)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                        .isEqualTo("practitioner.inactive"));
    }

    // ---- addFollowUp ----

    @Test
    void addFollowUp_success() {
        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Lab Review")
                .instructions("Review blood work")
                .dueOn(LocalDate.now().plusDays(7))
                .build();
        TreatmentPlanFollowUp followUp = TreatmentPlanFollowUp.builder()
                .treatmentPlan(plan)
                .label("Lab Review")
                .instructions("Review blood work")
                .build();
        followUp.setId(UUID.randomUUID());
        TreatmentPlanFollowUpDTO fuDTO = new TreatmentPlanFollowUpDTO();

        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(treatmentPlanFollowUpRepository.save(any(TreatmentPlanFollowUp.class))).thenReturn(followUp);
        when(treatmentPlanMapper.toFollowUpDTO(followUp)).thenReturn(fuDTO);

        TreatmentPlanFollowUpDTO result = service.addFollowUp(planId, fuReq);

        assertThat(result).isNotNull();
        verify(treatmentPlanFollowUpRepository).save(any(TreatmentPlanFollowUp.class));
    }

    @Test
    void addFollowUp_planNotFound_throws() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.empty());

        TreatmentPlanFollowUpRequestDTO request = new TreatmentPlanFollowUpRequestDTO();
        assertThatThrownBy(() -> service.addFollowUp(planId, request))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void addFollowUp_withAssignedStaff_success() {
        UUID staffId = UUID.randomUUID();
        Staff assignedStaff = new Staff();
        assignedStaff.setId(staffId);
        assignedStaff.setHospital(hospital); // QA r111 review: a follow-up assignee is one of the plan hospital's staff

        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Check")
                .assignedStaffId(staffId)
                .build();
        TreatmentPlanFollowUp followUp = TreatmentPlanFollowUp.builder()
                .treatmentPlan(plan)
                .label("Check")
                .assignedStaff(assignedStaff)
                .build();
        followUp.setId(UUID.randomUUID());
        TreatmentPlanFollowUpDTO fuDTO = new TreatmentPlanFollowUpDTO();

        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(assignedStaff));
        when(treatmentPlanFollowUpRepository.save(any(TreatmentPlanFollowUp.class))).thenReturn(followUp);
        when(treatmentPlanMapper.toFollowUpDTO(followUp)).thenReturn(fuDTO);

        TreatmentPlanFollowUpDTO result = service.addFollowUp(planId, fuReq);
        assertThat(result).isNotNull();
    }

    // ---- updateFollowUp ----

    @Test
    void updateFollowUp_success() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        UUID followUpId = UUID.randomUUID();
        TreatmentPlanFollowUp followUp = TreatmentPlanFollowUp.builder()
                .treatmentPlan(plan)
                .label("Old")
                .build();
        followUp.setId(followUpId);
        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("New Label")
                .instructions("New instructions")
                .dueOn(LocalDate.now().plusMonths(1))
                .build();
        TreatmentPlanFollowUpDTO fuDTO = new TreatmentPlanFollowUpDTO();

        when(treatmentPlanFollowUpRepository.findByIdAndTreatmentPlanId(followUpId, planId))
                .thenReturn(Optional.of(followUp));
        when(treatmentPlanFollowUpRepository.save(followUp)).thenReturn(followUp);
        when(treatmentPlanMapper.toFollowUpDTO(followUp)).thenReturn(fuDTO);

        TreatmentPlanFollowUpDTO result = service.updateFollowUp(planId, followUpId, fuReq);

        assertThat(result).isNotNull();
        assertThat(followUp.getLabel()).isEqualTo("New Label");
    }

    @Test
    void updateFollowUp_notFound_throws() {
        UUID followUpId = UUID.randomUUID();
        when(treatmentPlanFollowUpRepository.findByIdAndTreatmentPlanId(followUpId, planId))
                .thenReturn(Optional.empty());

        TreatmentPlanFollowUpRequestDTO request = new TreatmentPlanFollowUpRequestDTO();
        assertThatThrownBy(() -> service.updateFollowUp(planId, followUpId, request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "treatmentPlan.followUp.notFound");
    }

    // ---- addReview ----

    @Test
    void addReview_success() {
        UUID reviewerId = UUID.randomUUID();
        Staff reviewer = new Staff();
        reviewer.setId(reviewerId);

        TreatmentPlanReviewRequestDTO reviewReq = TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(reviewerId)
                .action(TreatmentPlanReviewAction.APPROVED)
                .comment("Looks good")
                .build();
        TreatmentPlanReview review = TreatmentPlanReview.builder()
                .treatmentPlan(plan)
                .reviewer(reviewer)
                .action(TreatmentPlanReviewAction.APPROVED)
                .comment("Looks good")
                .build();
        review.setId(UUID.randomUUID());
        TreatmentPlanReviewDTO reviewDTO = new TreatmentPlanReviewDTO();

        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(treatmentPlanReviewRepository.save(any(TreatmentPlanReview.class))).thenReturn(review);
        when(treatmentPlanMapper.toReviewDTO(review)).thenReturn(reviewDTO);
        // QA D503 class: the reviewer is the signed-in clinician.
        reviewer.setHospital(hospital);
        com.example.hms.security.CallerIdentityTestSupport.actAs(reviewer, hospital);

        TreatmentPlanReviewDTO result = service.addReview(planId, reviewReq);

        assertThat(result).isNotNull();
        verify(treatmentPlanReviewRepository).save(any(TreatmentPlanReview.class));
    }

    @Test
    void qaD955_theAuthorCannotApproveHerOwnPlan() {
        TreatmentPlanReviewRequestDTO reviewReq = TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(authorId)
                .action(TreatmentPlanReviewAction.APPROVED)
                .build();
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));

        assertThatThrownBy(() -> service.addReview(planId, reviewReq))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(treatmentPlanReviewRepository, never()).save(any());
    }

    /** Stubs every lookup create and update make before the status rule. */
    private void stubWriteContext() {
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
    }

    /** QA D1127: the author created plans 20c8ed12 and 15939396 straight as APPROVED. */
    @Test
    void qaD1127_aPlanIsNotCreatedApproved() {
        stubWriteContext();
        requestDTO.setStatus(com.example.hms.enums.TreatmentPlanStatus.APPROVED);

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("treatmentPlan.approve.byReviewOnly");
        verify(treatmentPlanRepository, never()).save(any());
    }

    /** QA D1127: the author moved plan f59dbc6c DRAFT to APPROVED with a PUT. */
    @Test
    void qaD1127_anEditCannotApproveThePlan() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        stubWriteContext();
        plan.setStatus(com.example.hms.enums.TreatmentPlanStatus.DRAFT);
        requestDTO.setStatus(com.example.hms.enums.TreatmentPlanStatus.APPROVED);

        assertThatThrownBy(() -> service.update(planId, requestDTO))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("treatmentPlan.approve.byReviewOnly");
        verify(treatmentPlanRepository, never()).save(any());
        assertThat(plan.getStatus()).isEqualTo(com.example.hms.enums.TreatmentPlanStatus.DRAFT);
    }

    @Test
    void qaD1127_theRuleOnlyRefusesAMoveIntoApproved() {
        org.assertj.core.api.Assertions.assertThatCode(() -> TreatmentPlanServiceImpl.requireNotApprovedByWrite(
                com.example.hms.enums.TreatmentPlanStatus.APPROVED, com.example.hms.enums.TreatmentPlanStatus.APPROVED))
            .doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThatCode(() -> TreatmentPlanServiceImpl.requireNotApprovedByWrite(
                null, com.example.hms.enums.TreatmentPlanStatus.IN_REVIEW))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> TreatmentPlanServiceImpl.requireNotApprovedByWrite(
                com.example.hms.enums.TreatmentPlanStatus.REVISIONS_REQUIRED,
                com.example.hms.enums.TreatmentPlanStatus.APPROVED))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
    }

    /** QA D5004 (r82): a new plan opens as a draft or in review; nothing else is a status of a plan not yet written. */
    @Test
    void qaD5004_aNewPlanOpensAsADraftOrInReview() {
        for (com.example.hms.enums.TreatmentPlanStatus status : com.example.hms.enums.TreatmentPlanStatus.values()) {
            boolean opening = status == com.example.hms.enums.TreatmentPlanStatus.DRAFT
                || status == com.example.hms.enums.TreatmentPlanStatus.IN_REVIEW;
            if (opening) {
                org.assertj.core.api.Assertions.assertThatCode(() -> TreatmentPlanServiceImpl.requireOpeningStatus(status))
                    .doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> TreatmentPlanServiceImpl.requireOpeningStatus(status))
                    .as(status.name())
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("treatmentPlan.create.statusNotOpening");
            }
        }
        org.assertj.core.api.Assertions.assertThatCode(() -> TreatmentPlanServiceImpl.requireOpeningStatus(null))
            .doesNotThrowAnyException();
    }

    /** QA D1127: the one road to APPROVED is another clinician's review, which now moves the status. */
    @Test
    void qaD1127_aColleaguesApprovalApprovesThePlan() {
        UUID reviewerId = UUID.randomUUID();
        Staff reviewer = new Staff();
        reviewer.setId(reviewerId);
        reviewer.setHospital(hospital);
        plan.setStatus(com.example.hms.enums.TreatmentPlanStatus.IN_REVIEW);
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        when(treatmentPlanReviewRepository.save(any(TreatmentPlanReview.class))).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.security.CallerIdentityTestSupport.actAs(reviewer, hospital);

        service.addReview(planId, TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(reviewerId).action(TreatmentPlanReviewAction.APPROVED).build());

        assertThat(plan.getStatus()).isEqualTo(com.example.hms.enums.TreatmentPlanStatus.APPROVED);
        verify(treatmentPlanRepository).save(plan);

        service.addReview(planId, TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(reviewerId).action(TreatmentPlanReviewAction.CHANGES_REQUESTED).build());
        assertThat(plan.getStatus()).isEqualTo(com.example.hms.enums.TreatmentPlanStatus.REVISIONS_REQUIRED);
    }

    /** QA D1066 class: a review moves the status now, so a cancelled plan is never revived by one. */
    @Test
    void qaD1127_aCancelledPlanIsNotRevivedByAReview() {
        UUID reviewerId = UUID.randomUUID();
        Staff reviewer = new Staff();
        reviewer.setId(reviewerId);
        reviewer.setHospital(hospital);
        plan.setStatus(com.example.hms.enums.TreatmentPlanStatus.CANCELLED);
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(reviewerId)).thenReturn(Optional.of(reviewer));
        com.example.hms.security.CallerIdentityTestSupport.actAs(reviewer, hospital);

        assertThatThrownBy(() -> service.addReview(planId, TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(reviewerId).action(TreatmentPlanReviewAction.APPROVED).build()))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("treatmentPlan.cancelled.locked");
        verify(treatmentPlanReviewRepository, never()).save(any());
        assertThat(plan.getStatus()).isEqualTo(com.example.hms.enums.TreatmentPlanStatus.CANCELLED);
    }

    @Test
    void qaD503_aReviewCannotBeFiledInAColleaguesName() {
        UUID colleagueId = UUID.randomUUID();
        Staff colleague = new Staff();
        colleague.setId(colleagueId);
        colleague.setHospital(hospital);
        colleague.setUser(new com.example.hms.model.User());
        colleague.getUser().setId(UUID.randomUUID());
        TreatmentPlanReviewRequestDTO reviewReq = TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(colleagueId)
                .action(TreatmentPlanReviewAction.CHANGES_REQUESTED)
                .build();
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(colleagueId)).thenReturn(Optional.of(colleague));

        assertThatThrownBy(() -> service.addReview(planId, reviewReq))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @Test
    void qaD930_aColleagueCannotRewriteThePlanBySendingBackItsAuthor() {
        Staff colleague = new Staff();
        colleague.setId(UUID.randomUUID());
        colleague.setHospital(hospital);
        com.example.hms.security.CallerIdentityTestSupport.actAs(colleague, hospital);
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        org.mockito.Mockito.lenient().when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        org.mockito.Mockito.lenient().when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        org.mockito.Mockito.lenient().when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        org.mockito.Mockito.lenient().when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        org.mockito.Mockito.lenient().when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.update(planId, requestDTO))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                // QA D1112: the authorship rule, not "act in your own name" (identity.notCaller).
                .satisfies(e -> org.assertj.core.api.Assertions.assertThat(e.getMessage())
                    .containsAnyOf("treatmentPlan.authorOnly", "Only the clinician who wrote this treatment plan", "Seul le clinicien qui a rédigé ce plan"));
        verify(treatmentPlanRepository, never()).save(any());
    }

    @Test
    void addReview_reviewerNotFound_throws() {
        UUID reviewerId = UUID.randomUUID();
        TreatmentPlanReviewRequestDTO reviewReq = TreatmentPlanReviewRequestDTO.builder()
                .reviewerStaffId(reviewerId)
                .action(TreatmentPlanReviewAction.APPROVED)
                .build();

        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(staffRepository.findById(reviewerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.addReview(planId, reviewReq))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "staff.notFound");
    }

    @Test
    void addReview_planNotFound_throws() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.empty());

        TreatmentPlanReviewRequestDTO request = new TreatmentPlanReviewRequestDTO();
        assertThatThrownBy(() -> service.addReview(planId, request))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ---- create with follow-ups that have assigned staff ----

    @Test
    void create_withFollowUps_assignedStaff_success() {
        UUID fuStaffId = UUID.randomUUID();
        Staff fuStaff = new Staff();
        fuStaff.setId(fuStaffId);
        fuStaff.setHospital(hospital); // QA r111 review: a follow-up assignee is one of the plan hospital's staff

        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Blood work")
                .assignedStaffId(fuStaffId)
                .build();
        requestDTO.setFollowUps(List.of(fuReq));

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(staffRepository.findAllById(Set.of(fuStaffId))).thenReturn(List.of(fuStaff));
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);
        when(treatmentPlanRepository.save(plan)).thenReturn(plan);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        TreatmentPlanResponseDTO result = service.create(requestDTO);
        assertThat(result).isNotNull();
    }

    @Test
    void create_withFollowUps_staffNotFound_throws() {
        UUID fuStaffId = UUID.randomUUID();

        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Blood work")
                .assignedStaffId(fuStaffId)
                .build();
        requestDTO.setFollowUps(List.of(fuReq));

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));
        when(staffRepository.findAllById(Set.of(fuStaffId))).thenReturn(List.of());
        when(treatmentPlanMapper.toEntity(eq(requestDTO), eq(patient), any())).thenReturn(plan);

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasFieldOrPropertyWithValue("messageKey", "staff.notFound");
    }

    // ---- supervising staff hospital mismatch ----

    @Test
    void create_supervisingStaffHospitalMismatch_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        supervising.setHospital(other);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("staff must belong to hospital");
    }

    // ---- listAll ----

    @Test
    void listAll_withStatus_success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));
        when(treatmentPlanRepository.findAllByStatus(TreatmentPlanStatus.DRAFT, pageable))
                .thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listAll(TreatmentPlanStatus.DRAFT, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void listAll_noStatus_success() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));
        when(treatmentPlanRepository.findAll(pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listAll(null, pageable);

        assertThat(result.getContent()).hasSize(1);
    }

    // ---- signOff staff hospital mismatch ----

    @Test
    void create_signOffStaffHospitalMismatch_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        signOff.setHospital(other);

        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(encounter));
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.of(assignment));
        when(staffRepository.findById(authorId)).thenReturn(Optional.of(author));
        when(staffRepository.findById(supervisingId)).thenReturn(Optional.of(supervising));
        when(staffRepository.findById(signOffId)).thenReturn(Optional.of(signOff));

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("staff must belong to hospital");
    }

    // ---- updateFollowUp with assigned staff ----

    @Test
    void updateFollowUp_withAssignedStaff_success() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        UUID followUpId = UUID.randomUUID();
        UUID staffMemberId = UUID.randomUUID();
        Staff assignedStaff = new Staff();
        assignedStaff.setId(staffMemberId);
        assignedStaff.setHospital(hospital); // QA r111 review: a follow-up assignee is one of the plan hospital's staff

        TreatmentPlanFollowUp followUp = TreatmentPlanFollowUp.builder()
                .treatmentPlan(plan)
                .label("Old")
                .build();
        followUp.setId(followUpId);

        TreatmentPlanFollowUpRequestDTO fuReq = TreatmentPlanFollowUpRequestDTO.builder()
                .label("Updated")
                .instructions("Updated instructions")
                .assignedStaffId(staffMemberId)
                .build();
        TreatmentPlanFollowUpDTO fuDTO = new TreatmentPlanFollowUpDTO();

        when(treatmentPlanFollowUpRepository.findByIdAndTreatmentPlanId(followUpId, planId))
                .thenReturn(Optional.of(followUp));
        when(staffRepository.findById(staffMemberId)).thenReturn(Optional.of(assignedStaff));
        when(treatmentPlanFollowUpRepository.save(followUp)).thenReturn(followUp);
        when(treatmentPlanMapper.toFollowUpDTO(followUp)).thenReturn(fuDTO);

        TreatmentPlanFollowUpDTO result = service.updateFollowUp(planId, followUpId, fuReq);

        assertThat(result).isNotNull();
        assertThat(followUp.getAssignedStaff()).isEqualTo(assignedStaff);
    }

    // ── Tenant isolation tests ──

    @Test
    void getById_crossHospital_throws404() {
        UUID otherHospitalId = UUID.randomUUID();
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospitalId);

        assertThatThrownBy(() -> service.getById(planId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getById_sameHospital_success() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        assertThat(service.getById(planId)).isNotNull();
    }

    @Test
    void getById_superAdmin_noFilter() {
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        assertThat(service.getById(planId)).isNotNull();
    }

    @Test
    void listByPatient_scopedToHospital() {
        UUID activeHospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(treatmentPlanRepository.findAllByPatientIdAndHospitalId(patientId, activeHospId, pageable))
                .thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listByPatient(patientId, pageable);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void listByHospital_scopedOverridesParam() {
        UUID paramHospId = UUID.randomUUID();
        UUID activeHospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(treatmentPlanRepository.findAllByHospitalId(activeHospId, pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listByHospital(paramHospId, null, pageable);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void listAll_scopedToHospital() {
        UUID activeHospId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));

        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(treatmentPlanRepository.findAllByHospitalId(activeHospId, pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listAll(null, pageable);
        assertThat(result.getContent()).hasSize(1);
    }

    @Test
    void listAll_superAdmin_allPlans() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<TreatmentPlan> page = new PageImpl<>(List.of(plan));

        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(treatmentPlanRepository.findAll(pageable)).thenReturn(page);
        when(treatmentPlanMapper.toResponseDTO(plan)).thenReturn(responseDTO);

        Page<TreatmentPlanResponseDTO> result = service.listAll(null, pageable);
        assertThat(result.getContent()).hasSize(1);
    }

    /** QA D1428 class: a cancelled or archived plan takes no follow-up, new or edited. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.TreatmentPlanStatus.class,
        names = {"CANCELLED", "ARCHIVED"})
    void qaD1428_aClosedPlanTakesNoFollowUp(com.example.hms.enums.TreatmentPlanStatus closed) {
        plan.setStatus(closed);
        when(treatmentPlanRepository.findById(planId)).thenReturn(Optional.of(plan));
        TreatmentPlanFollowUpRequestDTO request = new TreatmentPlanFollowUpRequestDTO();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.addFollowUp(planId, request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(treatmentPlanFollowUpRepository, org.mockito.Mockito.never()).save(any());
    }
}
