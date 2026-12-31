package com.example.hms.service.impl;

import com.example.hms.enums.ObgynReferralStatus;
import com.example.hms.enums.ObgynReferralUrgency;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ObgynReferralMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.referral.ObgynReferral;
import com.example.hms.model.referral.ObgynReferralMessage;
import com.example.hms.payload.dto.referral.ObgynReferralAcknowledgeRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCancelRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCompletionRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralCreateRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralMessageDTO;
import com.example.hms.payload.dto.referral.ObgynReferralMessageRequestDTO;
import com.example.hms.payload.dto.referral.ObgynReferralResponseDTO;
import com.example.hms.payload.dto.referral.ReferralStatusSummaryDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.ObgynReferralMessageRepository;
import com.example.hms.repository.ObgynReferralRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import tools.jackson.databind.ObjectMapper;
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

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import java.util.Map;
import java.util.Set;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class ObgynReferralServiceImplTest {

    @Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @Mock private ObgynReferralRepository referralRepository;
    @Mock private ObgynReferralMessageRepository messageRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private com.example.hms.repository.StaffRepository staffRepository;
    @Mock private ObgynReferralMapper referralMapper;
    @Mock private ObjectMapper objectMapper;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    @Mock private com.example.hms.service.support.ObstetricRuleSkipRecorder skipRecorder;
    @Mock private com.example.hms.service.notification.ReferralNotices notices;
    @InjectMocks private ObgynReferralServiceImpl service;

    private UUID patientId, hospitalId, referralId, userId;
    private Patient patient;
    private Hospital hospital;
    private User user;
    private ObgynReferral referral;

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        referralId = UUID.randomUUID();
        userId = UUID.randomUUID();

        patient = new Patient(); patient.setId(patientId);
        patient.setFirstName("Jane"); patient.setLastName("Doe");
        hospital = new Hospital(); hospital.setId(hospitalId);
        user = new User(); user.setId(userId);
        user.setUsername("midwife1"); user.setFirstName("Test"); user.setLastName("User");
        user.setUserRoles(new HashSet<>());

        referral = ObgynReferral.builder()
            .patient(patient).hospital(hospital).midwife(user)
            .status(ObgynReferralStatus.SUBMITTED)
            .urgency(ObgynReferralUrgency.ROUTINE)
            .build();
        referral.setId(referralId);
    }

    @Test void createReferral_success() throws Exception {
        ObgynReferralCreateRequestDTO req = new ObgynReferralCreateRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        req.setUrgency(ObgynReferralUrgency.ROUTINE);
        req.setReferralReason("Routine checkup");

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername("midwife1")).thenReturn(Optional.of(user));
        when(referralRepository.save(any())).thenAnswer(inv -> { ObgynReferral r = inv.getArgument(0); r.setId(referralId); return r; });
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");

        ObgynReferralResponseDTO result = service.createReferral(req, "midwife1");
        assertThat(result.getId()).isEqualTo(referralId);
    }

    /** QA D1538 (round 40): an antenatal referral for a man or a 6-year-old is refused on patientId. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"male", "child"})
    void d1538_aReferralForAManOrAChildIsRefusedOnThePatient(String who) {
        if ("male".equals(who)) {
            patient.setGender("MALE");
        } else {
            patient.setGender("FEMALE");
            patient.setDateOfBirth(java.time.LocalDate.now().minusYears(6));
        }
        ObgynReferralCreateRequestDTO req = new ObgynReferralCreateRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        req.setUrgency(ObgynReferralUrgency.ROUTINE);
        req.setCareContext(com.example.hms.enums.ObgynReferralCareContext.ANTENATAL);
        req.setGestationalAgeWeeks(23);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> service.createReferral(req, "midwife1"))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("patientId");
                assertThat(e.getMessageKey()).isEqualTo("male".equals(who)
                    ? com.example.hms.utility.ObstetricEligibility.MESSAGE_KEY
                    : com.example.hms.utility.ObstetricEligibility.TOO_YOUNG_MESSAGE_KEY);
            });
        org.mockito.Mockito.verify(referralRepository, org.mockito.Mockito.never()).save(any());
    }

    private ObgynReferralCreateRequestDTO urgentReferral() throws Exception {
        ObgynReferralCreateRequestDTO req = new ObgynReferralCreateRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        req.setUrgency(ObgynReferralUrgency.URGENT);
        req.setCareContext(com.example.hms.enums.ObgynReferralCareContext.ANTENATAL);
        com.example.hms.payload.dto.referral.ReferralAttachmentUploadDTO upload =
            new com.example.hms.payload.dto.referral.ReferralAttachmentUploadDTO();
        upload.setTempFileId("tmp-1");
        req.setAttachments(java.util.List.of(upload));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername("midwife1")).thenReturn(Optional.of(user));
        when(referralRepository.save(any())).thenAnswer(inv -> { ObgynReferral r = inv.getArgument(0); r.setId(referralId); return r; });
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        return req;
    }

    /**
     * QA D1538 review: an URGENT referral is never refused by the obstetric rule, but one placed for a man
     * is flagged for review and the skip is audited.
     */
    @Test void d1538_anUrgentReferralForAManIsFlaggedAndAudited() throws Exception {
        patient.setGender("MALE");
        ObgynReferralCreateRequestDTO req = urgentReferral();

        service.createReferral(req, "midwife1");

        org.mockito.ArgumentCaptor<ObgynReferral> saved = org.mockito.ArgumentCaptor.forClass(ObgynReferral.class);
        org.mockito.Mockito.verify(referralRepository).save(saved.capture());
        assertThat(saved.getValue().isObstetricRuleSkipped()).isTrue();
        org.mockito.Mockito.verify(skipRecorder).record(patient, "URGENT", "OBGYN_REFERRAL", referralId, hospitalId);
    }

    /** QA D1538 review: an URGENT referral for a woman skips nothing: no flag, no audit. */
    @Test void d1538_anUrgentReferralForAWomanIsNotFlagged() throws Exception {
        patient.setGender("FEMALE");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(27));
        ObgynReferralCreateRequestDTO req = urgentReferral();

        service.createReferral(req, "midwife1");

        org.mockito.ArgumentCaptor<ObgynReferral> saved = org.mockito.ArgumentCaptor.forClass(ObgynReferral.class);
        org.mockito.Mockito.verify(referralRepository).save(saved.capture());
        assertThat(saved.getValue().isObstetricRuleSkipped()).isFalse();
        org.mockito.Mockito.verifyNoInteractions(skipRecorder);
    }

    @Test void createReferral_patientNotFound() {
        ObgynReferralCreateRequestDTO req = new ObgynReferralCreateRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createReferral(req, "midwife1"))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    /**
     * QA r127 A-02: a priority or urgent referral is sent without an attachment (no screen can attach one), and
     * the doctors are told of it under the urgent wording.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ObgynReferralUrgency.class, names = {"PRIORITY", "URGENT"})
    void qaR127A02_aPriorityOrUrgentReferralIsSentWithoutAnAttachmentAndTheDoctorsAreTold(ObgynReferralUrgency urgency)
            throws Exception {
        patient.setGender("FEMALE");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(27));
        ObgynReferralCreateRequestDTO req = urgentReferral();
        req.setUrgency(urgency);
        req.setAttachments(null);

        ObgynReferralResponseDTO result = service.createReferral(req, "midwife1");

        assertThat(result.getId()).isEqualTo(referralId);
        org.mockito.ArgumentCaptor<ObgynReferral> saved = org.mockito.ArgumentCaptor.forClass(ObgynReferral.class);
        org.mockito.Mockito.verify(referralRepository).save(saved.capture());
        assertThat(saved.getValue().getUrgency()).isEqualTo(urgency);
        assertThat(saved.getValue().getStatus()).isEqualTo(ObgynReferralStatus.SUBMITTED);
        org.mockito.Mockito.verify(notices).obstetricSubmitted(hospitalId, referralId, false, "midwife1");
    }

    /** QA r127 A-02: a routine referral tells the doctors too; it told nobody. */
    @Test void qaR127A02_aRoutineReferralTellsTheDoctors() throws Exception {
        patient.setGender("FEMALE");
        patient.setDateOfBirth(java.time.LocalDate.now().minusYears(27));
        ObgynReferralCreateRequestDTO req = urgentReferral();
        req.setUrgency(ObgynReferralUrgency.ROUTINE);
        req.setAttachments(null);

        service.createReferral(req, "midwife1");

        org.mockito.Mockito.verify(notices).obstetricSubmitted(hospitalId, referralId, true, "midwife1");
    }

    private void actAt(String role) {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .permittedHospitalIds(Set.of(hospitalId))
            .superAdmin(false)
            .build());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(user, null,
                role == null ? List.of()
                    : List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))));
    }

    private static final Pageable QUEUE_ORDER = PageRequest.of(0, 10,
        org.springframework.data.domain.Sort.by("slaDueAt").ascending().and(org.springframework.data.domain.Sort.by("id")));

    /** QA r127 A-02: a doctor reads the acting hospital's referrals nobody has acknowledged, in the queue's order. */
    @Test void qaR127A02_aDoctorReadsTheActingHospitalsQueue_inItsOwnOrderAndTrimmed() {
        actAt("ROLE_DOCTOR");
        when(referralRepository.findByHospital_IdAndStatus(hospitalId, ObgynReferralStatus.SUBMITTED, QUEUE_ORDER))
            .thenReturn(new PageImpl<>(List.of(referral)));
        when(referralMapper.toResponseDTO(referral)).thenReturn(ObgynReferralResponseDTO.builder().id(referralId)
            .referralReason("reason")
            .patient(com.example.hms.payload.dto.referral.ReferralPatientSummaryDTO.builder()
                .id(patientId).firstName("Jane").dateOfBirth(java.time.LocalDate.of(1999, 1, 1)).build())
            .messages(List.of(ObgynReferralMessageDTO.builder().body("thread").build()))
            .letterStoragePath("letters/x.pdf")
            .build());

        // Whatever order and size the request asks for, the queue keeps its own.
        Page<ObgynReferralResponseDTO> page = service.getReferralsAwaitingObgyn(
            PageRequest.of(0, 10, org.springframework.data.domain.Sort.by("historySummary")));

        assertThat(page.getContent()).hasSize(1);
        ObgynReferralResponseDTO row = page.getContent().get(0);
        assertThat(row.getId()).isEqualTo(referralId);
        assertThat(row.getReferralReason()).isEqualTo("reason");
        assertThat(row.getPatient().getFirstName()).isEqualTo("Jane");
        assertThat(row.getPatient().getDateOfBirth()).isNull();
        assertThat(row.getMessages()).isEmpty();
        assertThat(row.getAttachments()).isEmpty();
        assertThat(row.getLetterStoragePath()).isNull();
        verify(referralRepository, never()).findByHospital_IdAndStatusAndMidwife_Id(any(), any(), any(), any());
    }

    /** A page is capped. */
    @Test void qaR127A02_theQueuePageIsCapped() {
        actAt("ROLE_DOCTOR");
        when(referralRepository.findByHospital_IdAndStatus(any(), any(), any())).thenReturn(Page.empty());

        service.getReferralsAwaitingObgyn(PageRequest.of(0, 5000));

        org.mockito.ArgumentCaptor<Pageable> asked = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(referralRepository).findByHospital_IdAndStatus(eq(hospitalId), eq(ObgynReferralStatus.SUBMITTED), asked.capture());
        assertThat(asked.getValue().getPageSize()).isEqualTo(50);
    }

    /** A midwife reads the referrals she sent and still waits on, never her colleagues'. */
    @Test void qaR127A02_aMidwifeReadsOnlyTheReferralsSheSent() {
        actAt("ROLE_MIDWIFE");
        when(referralRepository.findByHospital_IdAndStatusAndMidwife_Id(
            hospitalId, ObgynReferralStatus.SUBMITTED, userId, QUEUE_ORDER)).thenReturn(new PageImpl<>(List.of(referral)));
        when(referralMapper.toResponseDTO(referral)).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());

        assertThat(service.getReferralsAwaitingObgyn(PageRequest.of(0, 10)).getContent())
            .extracting(ObgynReferralResponseDTO::getId).containsExactly(referralId);
        verify(referralRepository, never()).findByHospital_IdAndStatus(any(), any(), any());
    }

    /** Any other role, and a view with no hospital, reads nothing. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_NURSE", "ROLE_RECEPTIONIST", "ROLE_HOSPITAL_ADMIN",
        "ROLE_BILLING_SPECIALIST", "ROLE_SUPER_ADMIN", "none"})
    void qaR127A02_nobodyElseReadsTheQueue(String role) {
        actAt("none".equals(role) ? null : role);

        assertThat(service.getReferralsAwaitingObgyn(PageRequest.of(0, 10)).getContent()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(referralRepository, referralMapper);
    }

    @Test void qaR127A02_withNoHospitalToActAtTheQueueIsEmpty() {
        assertThat(service.getReferralsAwaitingObgyn(PageRequest.of(0, 10)).getContent()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(referralRepository);
    }

    /**
     * Review of #1945: every transition locks the referral's row before it reads the status it checks, so two
     * doctors acknowledging at once are served one after the other.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"acknowledge", "start", "complete", "cancel", "message"})
    void everyTransitionLocksTheReferralBeforeItReadsIt(String transition) {
        when(referralRepository.findById(referralId)).thenReturn(Optional.empty());
        org.assertj.core.api.ThrowableAssert.ThrowingCallable call = switch (transition) {
            case "acknowledge" -> () -> service.acknowledgeReferral(referralId, new ObgynReferralAcknowledgeRequestDTO(), "doc");
            case "start" -> () -> service.startReferral(referralId, "doc");
            case "complete" -> () -> service.completeReferral(referralId, new ObgynReferralCompletionRequestDTO(), "doc");
            case "cancel" -> () -> service.cancelReferral(referralId, new ObgynReferralCancelRequestDTO(), "midwife1");
            default -> () -> service.addMessage(referralId, new ObgynReferralMessageRequestDTO(), "midwife1");
        };

        assertThatThrownBy(call).isInstanceOf(ResourceNotFoundException.class);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(referralRepository);
        order.verify(referralRepository).findByIdForUpdate(referralId);
        order.verify(referralRepository).findById(referralId);
    }

    /** A read takes no lock. */
    @Test void aReadTakesNoLock() {
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        service.getReferral(referralId);
        service.getMessages(referralId);
        verify(referralRepository, never()).findByIdForUpdate(any());
    }

    @Test void getReferral_success() {
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralMapper.toResponseDTO(referral)).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());
        assertThat(service.getReferral(referralId).getId()).isEqualTo(referralId);
    }

    @Test void getReferral_notFound() {
        when(referralRepository.findById(referralId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getReferral(referralId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getReferralsForPatient() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<ObgynReferral> page = new PageImpl<>(List.of(referral));
        when(referralRepository.findByPatient_Id(patientId, pageable)).thenReturn(page);
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());
        Page<ObgynReferralResponseDTO> result = service.getReferralsForPatient(patientId, pageable);
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test void getReferralsForHospital() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<ObgynReferral> page = new PageImpl<>(List.of(referral));
        when(referralRepository.findByHospital_Id(hospitalId, pageable)).thenReturn(page);
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());
        assertThat(service.getReferralsForHospital(hospitalId, pageable).getTotalElements()).isEqualTo(1);
    }

    @Test void getReferralsForObgyn() {
        Pageable pageable = PageRequest.of(0, 10);
        when(referralRepository.findByObgyn_Id(userId, pageable)).thenReturn(new PageImpl<>(List.of()));
        assertThat(service.getReferralsForObgyn(userId, pageable).getTotalElements()).isZero();
    }

    @Test void acknowledgeReferral_success() {
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(userId); req.setPlanSummary("Will consult");
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(activeStaff()));
        when(userRepository.findByIdWithRolesAndProfiles(userId)).thenReturn(Optional.of(user));
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).status(ObgynReferralStatus.ACKNOWLEDGED).build());
        ObgynReferralResponseDTO result = service.acknowledgeReferral(referralId, req, "admin");
        assertThat(result.getStatus()).isEqualTo(ObgynReferralStatus.ACKNOWLEDGED);
    }

    /** r81: an obstetrician who is not staff of the referral's hospital answers as an unknown user. */
    @Test void acknowledgeReferral_obgynOfAnotherHospital_isUnknown() {
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(userId); req.setPlanSummary("Will consult");
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, req, "admin"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.never()).findByIdWithRolesAndProfiles(any());
        assertThat(referral.getObgyn()).isNull();
    }

    /** Review of #1739: an obstetrician moved to another hospital while the acknowledgement waited for the lock. */
    @Test void acknowledgeReferral_obgynMovedUnderTheLock_isUnknown() {
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(userId); req.setPlanSummary("Will consult");
        com.example.hms.model.Staff staff = activeStaff();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        when(staffRepository.belongsToHospitalNow(staff.getId(), hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, req, "admin"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).belongsToHospitalNow(staff.getId(), hospitalId);
        org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.never()).findByIdWithRolesAndProfiles(any());
        assertThat(referral.getObgyn()).isNull();
    }

    /** QA r112 R112-01: an active staff row whose account was deactivated passed; it answers as unknown too. */
    @Test void acknowledgeReferral_obgynWhoseAccountWasDeactivated_isUnknown() {
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(userId); req.setPlanSummary("Will consult");
        com.example.hms.model.Staff staff = activeStaff();
        com.example.hms.model.User account = new com.example.hms.model.User();
        account.setId(userId);
        account.setActive(false);
        staff.setUser(account);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(staff));
        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, req, "admin"))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.never()).findByIdWithRolesAndProfiles(any());
        assertThat(referral.getObgyn()).isNull();
    }

    private static com.example.hms.model.Staff activeStaff() {
        com.example.hms.model.Staff staff = new com.example.hms.model.Staff();
        staff.setId(UUID.randomUUID());
        staff.setActive(true);
        return staff;
    }

    @Test void acknowledgeReferral_noObgynId_throws() {
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(null);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, req, "admin"))
            .isInstanceOf(BusinessException.class);
    }

    @Test void acknowledgeReferral_closedReferral_throws() {
        // Closed referrals are now blocked by the entity guard, which throws
        // IllegalStateException with a deterministic message — the previous
        // BusinessException("obgynReferral.closed") path is gone.
        referral.setStatus(ObgynReferralStatus.CANCELLED);
        ObgynReferralAcknowledgeRequestDTO req = new ObgynReferralAcknowledgeRequestDTO();
        req.setObgynUserId(userId);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(staffRepository.findByUserIdAndHospitalId(userId, hospitalId)).thenReturn(Optional.of(activeStaff()));
        when(userRepository.findByIdWithRolesAndProfiles(userId)).thenReturn(Optional.of(user));
        assertThatThrownBy(() -> service.acknowledgeReferral(referralId, req, "admin"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("referral.r7.wrongStatus"); // QA D1086: a key, no longer English
    }

    @Test void startReferralSuccess() {
        // ACKNOWLEDGED → IN_PROGRESS is the new transition this PR adds.
        referral.setStatus(ObgynReferralStatus.ACKNOWLEDGED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralMapper.toResponseDTO(any())).thenReturn(
            ObgynReferralResponseDTO.builder().id(referralId).status(ObgynReferralStatus.IN_PROGRESS).build());
        ObgynReferralResponseDTO result = service.startReferral(referralId, "admin");
        assertThat(result.getStatus()).isEqualTo(ObgynReferralStatus.IN_PROGRESS);
        assertThat(referral.getStatus()).isEqualTo(ObgynReferralStatus.IN_PROGRESS);
    }

    @Test void startReferralFromSubmittedThrows() {
        // start() requires ACKNOWLEDGED — direct SUBMITTED → IN_PROGRESS must be blocked
        // because it would bypass the receiving-midwife assignment captured in acknowledge().
        referral.setStatus(ObgynReferralStatus.SUBMITTED);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.startReferral(referralId, "admin"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("referral.r7.wrongStatus"); // QA D1086: a key, no longer English
    }

    @Test void completeReferral_success() {
        // Now requires ACKNOWLEDGED or IN_PROGRESS — direct SUBMITTED → COMPLETED is no
        // longer permitted (would skip the receiving-midwife assignment).
        referral.setStatus(ObgynReferralStatus.ACKNOWLEDGED);
        ObgynReferralCompletionRequestDTO req = new ObgynReferralCompletionRequestDTO();
        req.setPlanSummary("Completed plan"); req.setUpdateCareTeam(true);
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).status(ObgynReferralStatus.COMPLETED).build());
        // QA r126 A-05: the midwife who sent it is told, through her staff record at the referral's hospital.
        com.example.hms.model.Staff midwifeStaff = new com.example.hms.model.Staff();
        when(staffRepository.findByUserIdAndHospitalId(referral.getMidwife().getId(), referral.getHospital().getId()))
            .thenReturn(Optional.of(midwifeStaff));
        ObgynReferralResponseDTO result = service.completeReferral(referralId, req, "admin");
        assertThat(result.getStatus()).isEqualTo(ObgynReferralStatus.COMPLETED);
        org.mockito.Mockito.verify(notices).obstetricClosed(midwifeStaff, referral.getHospital().getId(), referralId, "admin");
    }

    @Test void cancelReferral_success() {
        signInAs(user);
        ObgynReferralCancelRequestDTO req = new ObgynReferralCancelRequestDTO();
        req.setReason("Patient transferred");
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).status(ObgynReferralStatus.CANCELLED).build());
        ObgynReferralResponseDTO result = service.cancelReferral(referralId, req, "admin");
        assertThat(result.getStatus()).isEqualTo(ObgynReferralStatus.CANCELLED);
    }

    /** QA D1098: the service states why too, whatever the caller (the DTO checks only the HTTP edge). */
    @Test void cancelReferral_refusesABlankReason_D1098() {
        signInAs(user);
        ObgynReferralCancelRequestDTO req = new ObgynReferralCancelRequestDTO();
        req.setReason(" ");
        ObgynReferralStatus before = referral.getStatus();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.cancelReferral(referralId, req, "admin"))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting(e -> ((com.example.hms.exception.BusinessException) e).getMessageKey())
            .isEqualTo("order.lifecycle.cancelReasonRequired");
        assertThat(referral.getStatus()).isEqualTo(before);
    }

    @Test void cancelReferral_alreadyClosed_throws() {
        signInAs(user);
        referral.setStatus(ObgynReferralStatus.COMPLETED);
        ObgynReferralCancelRequestDTO req = new ObgynReferralCancelRequestDTO();
        // QA D1098: a cancel now states its reason first; this test is about the terminal refusal.
        req.setReason("Patient transferred");
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.cancelReferral(referralId, req, "admin"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("referral.r7.cannotCancelTerminal"); // QA D1086: a key, no longer English
    }

    @Test void addMessage_success() {
        ObgynReferralMessageRequestDTO req = new ObgynReferralMessageRequestDTO();
        req.setBody("Hello");
        ObgynReferralMessage msg = ObgynReferralMessage.builder().referral(referral).sender(user).body("Hello").build();
        msg.setId(UUID.randomUUID());
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(userRepository.findByUsername("midwife1")).thenReturn(Optional.of(user));
        when(messageRepository.save(any())).thenReturn(msg);
        when(referralMapper.serializeMessageAttachments(any())).thenReturn(null);
        when(referralMapper.toMessageDTO(any())).thenReturn(ObgynReferralMessageDTO.builder().body("Hello").build());
        ObgynReferralMessageDTO result = service.addMessage(referralId, req, "midwife1");
        assertThat(result.getBody()).isEqualTo("Hello");
    }

    @Test void addMessage_cancelledReferral_throws() {
        referral.setStatus(ObgynReferralStatus.CANCELLED);
        ObgynReferralMessageRequestDTO req = new ObgynReferralMessageRequestDTO();
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.addMessage(referralId, req, "midwife1"))
            .isInstanceOf(BusinessException.class);
    }

    @Test void getMessages_success() {
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        when(messageRepository.findByReferral_IdOrderBySentAtAsc(referralId)).thenReturn(List.of());
        assertThat(service.getMessages(referralId)).isEmpty();
    }

    @Test void getStatusSummary() {
        when(referralRepository.countByStatus(any())).thenReturn(5L);
        when(referralRepository.countByStatusAndSlaDueAtBefore(any(), any())).thenReturn(2L);
        ReferralStatusSummaryDTO result = service.getStatusSummary();
        assertThat(result.getSubmitted()).isEqualTo(5L);
        assertThat(result.getOverdue()).isEqualTo(4L);
    }

    /** The summary a hospital reads counts its own referrals, never another hospital's. */
    @Test void getStatusSummary_actingAtAHospital_countsThatHospitalOnly() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .permittedHospitalIds(Set.of(hospitalId))
            .superAdmin(false)
            .build());
        when(referralRepository.countByStatusAndHospital_Id(any(), eq(hospitalId))).thenReturn(1L);
        when(referralRepository.countByStatusAndHospital_Id(ObgynReferralStatus.CANCELLED, hospitalId)).thenReturn(3L);
        when(referralRepository.countByStatusAndHospital_IdAndSlaDueAtBefore(any(), eq(hospitalId), any())).thenReturn(2L);
        // What the other hospitals hold must not reach the answer.
        lenient().when(referralRepository.countByStatus(any())).thenReturn(50L);
        lenient().when(referralRepository.countByStatusAndSlaDueAtBefore(any(), any())).thenReturn(20L);

        ReferralStatusSummaryDTO result = service.getStatusSummary();

        assertThat(result.getSubmitted()).isEqualTo(1L);
        assertThat(result.getAcknowledged()).isEqualTo(1L);
        assertThat(result.getInProgress()).isEqualTo(1L);
        assertThat(result.getCompleted()).isEqualTo(1L);
        assertThat(result.getCancelled()).isEqualTo(3L);
        assertThat(result.getOverdue()).isEqualTo(4L);
        verify(referralRepository, never()).countByStatus(any());
        verify(referralRepository, never()).countByStatusAndSlaDueAtBefore(any(), any());
    }

    /** A super-admin who selected a hospital reads that hospital's summary, as its staff do. */
    @Test void getStatusSummary_superAdminWhoSelectedAHospital_countsThatHospitalOnly() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .superAdmin(true)
            .headerOverridden(true)
            .build());
        when(referralRepository.countByStatusAndHospital_Id(any(), eq(hospitalId))).thenReturn(1L);

        assertThat(service.getStatusSummary().getSubmitted()).isEqualTo(1L);
        verify(referralRepository, never()).countByStatus(any());
    }

    /** Somebody who works at several hospitals and selected none is refused: no total stands in for a choice. */
    @Test void getStatusSummary_noHospitalSelected_refused() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .permittedHospitalIds(Set.of(hospitalId, UUID.randomUUID()))
            .superAdmin(false)
            .build());

        assertThatThrownBy(() -> service.getStatusSummary())
            .isInstanceOfSatisfying(BusinessException.class, refused -> assertThat(refused.getMessageKey())
                .isEqualTo(com.example.hms.utility.RoleValidator.HOSPITAL_CONTEXT_REQUIRED));
        verify(referralRepository, never()).countByStatus(any());
        verify(referralRepository, never()).countByStatusAndHospital_Id(any(), any());
    }

    /** The verified super-admin's global view keeps the platform's totals. */
    @Test void getStatusSummary_superAdminGlobalView_countsEveryHospital() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .superAdmin(true)
            .build());
        when(referralRepository.countByStatus(any())).thenReturn(5L);
        when(referralRepository.countByStatusAndSlaDueAtBefore(any(), any())).thenReturn(2L);

        ReferralStatusSummaryDTO result = service.getStatusSummary();

        assertThat(result.getSubmitted()).isEqualTo(5L);
        assertThat(result.getOverdue()).isEqualTo(4L);
        verify(referralRepository, never()).countByStatusAndHospital_Id(any(), any());
    }

    @AfterEach
    void clearHospitalContext() {
        HospitalContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    /** QA D930 class: a cancel is the referring midwife's own act, so these tests sign in as her. */
    private static void signInAs(User who) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(who, null, java.util.List.of()));
    }

    @Test void d930_aColleagueCannotCancelTheReferringMidwifesReferral() {
        User colleague = new User(); colleague.setId(UUID.randomUUID());
        signInAs(colleague);
        ObgynReferralCancelRequestDTO req = new ObgynReferralCancelRequestDTO();
        req.setReason("Not mine to cancel");
        when(referralRepository.findById(referralId)).thenReturn(Optional.of(referral));
        assertThatThrownBy(() -> service.cancelReferral(referralId, req, "colleague"))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(referral.getStatus()).isEqualTo(ObgynReferralStatus.SUBMITTED);
    }

    @Test void getReferralsForPatientFollowThePatientWhenActingInAHospital() {
        // E9 #59d — the referral written at Hôpital B is on the page at Hôpital A
        // when the policy reads B for this patient; accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital(); other.setId(otherHospitalId);
        ObgynReferral foreign = ObgynReferral.builder().patient(patient).hospital(other).midwife(user)
            .status(ObgynReferralStatus.SUBMITTED).urgency(ObgynReferralUrgency.ROUTINE).build();
        foreign.setId(UUID.randomUUID());
        Pageable pageable = PageRequest.of(0, 10);
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(userId)
            .activeHospitalId(hospitalId)
            .permittedHospitalIds(Set.of(hospitalId))
            .superAdmin(false)
            .build());
        when(recordAccessPolicy.readableHospitalIds(userId, patientId, hospitalId)).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(referralRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId, otherHospitalId), pageable))
            .thenReturn(new PageImpl<>(List.of(referral, foreign)));
        when(referralMapper.toResponseDTO(any())).thenReturn(ObgynReferralResponseDTO.builder().id(referralId).build());

        Page<ObgynReferralResponseDTO> result = service.getReferralsForPatient(patientId, pageable);

        assertThat(result.getTotalElements()).isEqualTo(2);
        verify(referralRepository, never()).findByPatient_Id(any(), any());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), eq(userId), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }


    @Test void createReferral_snapshotSerializationFails_throwsIllegalState() {
        ObgynReferralCreateRequestDTO req = new ObgynReferralCreateRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        req.setUrgency(ObgynReferralUrgency.ROUTINE);
        req.setReferralReason("Routine checkup");

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(userRepository.findByUsername("midwife1")).thenReturn(Optional.of(user));
        lenient().when(referralRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        // Jackson 3 throws its unchecked JacksonException; the snapshot must not be persisted half-built.
        when(objectMapper.writeValueAsString(any())).thenThrow(tools.jackson.databind.exc.MismatchedInputException.from((tools.jackson.core.JsonParser) null, Object.class, "boom"));

        assertThatThrownBy(() -> service.createReferral(req, "midwife1"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Unable to serialize referral snapshot");
    }
}
