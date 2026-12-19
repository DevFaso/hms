package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.IdentityDocumentType;
import com.example.hms.enums.PhoneOtpPurpose;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.ExistingAccountChallengeResponseDTO;
import com.example.hms.payload.dto.ExistingAccountPatientRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.service.support.DeskAccountLookupThrottle;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D4806 (r82): the desk registers a patient record on the existing account of a staff member of another hospital,
 * once the person read back the code sent to that account's phone and showed an identity document.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("D4806: a patient record on an existing staff account of another hospital")
class ExistingAccountPatientRegistrationServiceTest {

    @Mock private AccountIdentifierLookup accountLookup;
    @Mock private PatientAccountLinkGuard accountLinkGuard;
    @Mock private PhoneVerificationService phoneVerificationService;
    @Mock private PatientService patientService;
    @Mock private UserRoleHospitalAssignmentService assignmentService;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private AuditEventLogService auditEventLogService;

    private ExistingAccountPatientRegistrationService service;

    private final UUID hospitalA = UUID.randomUUID();
    private final UUID deskUserId = UUID.randomUUID();
    private final UUID challengeId = UUID.randomUUID();
    private final Role patientRole = new Role();
    private final UserRoleHospitalAssignment patientAssignment = new UserRoleHospitalAssignment();
    private User nurse;

    @BeforeEach
    void setUp() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        service = new ExistingAccountPatientRegistrationService(accountLookup, accountLinkGuard,
            phoneVerificationService,
            new DeskAccountLookupThrottle(java.time.Clock.systemDefaultZone(), auditEventLogService), patientService, assignmentService, assignmentRepository, roleRepository,
            hospitalRepository, auditEventLogService, validator);
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(hospitalA).build());

        nurse = new User();
        nurse.setId(UUID.randomUUID());
        nurse.setUsername("awa.nurse");
        nurse.setPhoneNumber("+22670112233");
        nurse.setActive(true);
        when(accountLookup.find(eq("awa.nurse"), anyString())).thenReturn(Optional.of(nurse));
        when(hospitalRepository.findById(hospitalA)).thenReturn(Optional.of(new Hospital()));
        patientRole.setId(UUID.randomUUID());
        patientRole.setCode("ROLE_PATIENT");
        when(roleRepository.findByCode("ROLE_PATIENT")).thenReturn(Optional.of(patientRole));
        patientAssignment.setId(UUID.randomUUID());
        patientAssignment.setActive(false);
        UserRoleHospitalAssignmentResponseDTO created = new UserRoleHospitalAssignmentResponseDTO();
        created.setId(patientAssignment.getId());
        // The role is created, then read back by its owner, hospital and role.
        when(assignmentService.assignRoleOnAccountCreation(any())).thenAnswer(inv -> {
            when(assignmentRepository.findByUserIdAndHospitalIdAndRoleId(nurse.getId(), hospitalA, patientRole.getId()))
                .thenReturn(Optional.of(patientAssignment));
            return created;
        });
        when(phoneVerificationService.requestVerification(nurse.getPhoneNumber(), deskUserId, hospitalA,
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, null))
            .thenReturn(new PhoneVerificationService.ChallengeView(challengeId, "+226 ** ** 22 33",
                LocalDateTime.now().plusMinutes(10), false));
        when(phoneVerificationService.consumeBoundChallenge(challengeId, nurse.getPhoneNumber(),
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, deskUserId, hospitalA, null)).thenReturn(true);
        PatientResponseDTO response = new PatientResponseDTO();
        response.setId(UUID.randomUUID());
        when(patientService.createPatientOnConfirmedStaffAccount(any(), any())).thenReturn(response);
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("the code goes to the account's own phone, never to a number the desk types")
    void theCodeGoesToTheAccountsPhone() {
        ExistingAccountChallengeResponseDTO sent = service.sendCode("awa.nurse", deskUserId);

        assertThat(sent.challengeId()).isEqualTo(challengeId);
        verify(accountLinkGuard).requireLinkableExistingStaffAccount(nurse, hospitalA);
        verify(phoneVerificationService).requestVerification(nurse.getPhoneNumber(), deskUserId, hospitalA,
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, null);
        verify(phoneVerificationService, never()).requestRegistrationVerification(any(), any(), any());
    }

    @Test
    @DisplayName("with the code read back: an active PATIENT role here, the record on the account, an audit row")
    void theRecordIsRegisteredOnTheAccount() {
        service.register(request(), deskUserId, Locale.FRENCH);

        // F5: the code proves this step only: its purpose, this desk user, this hospital (and, in the
        // verification service, a short age and one use).
        verify(phoneVerificationService).consumeBoundChallenge(challengeId, nurse.getPhoneNumber(),
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, deskUserId, hospitalA, null);
        verify(phoneVerificationService, never()).consumeVerifiedChallenge(any(), any());
        ArgumentCaptor<UserRoleHospitalAssignmentRequestDTO> role =
            ArgumentCaptor.forClass(UserRoleHospitalAssignmentRequestDTO.class);
        verify(assignmentService).assignRoleOnAccountCreation(role.capture());
        assertThat(role.getValue().getUserId()).isEqualTo(nurse.getId());
        assertThat(role.getValue().getHospitalId()).isEqualTo(hospitalA);
        assertThat(role.getValue().getRoleId()).isEqualTo(patientRole.getId());
        assertThat(role.getValue().isNoInvitation()).isTrue();
        assertThat(patientAssignment.getActive()).isTrue();

        ArgumentCaptor<PatientRequestDTO> registered = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(patientService).createPatientOnConfirmedStaffAccount(registered.capture(), eq(Locale.FRENCH));
        assertThat(registered.getValue().getUserId()).isEqualTo(nurse.getId());
        assertThat(registered.getValue().getHospitalId()).isEqualTo(hospitalA);
        verify(patientService, never()).createPatientByStaff(any(), any());

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.EXISTING_ACCOUNT_LINKED_TO_PATIENT);
        assertThat(audit.getValue().getUserId()).isEqualTo(deskUserId);
        assertThat(String.valueOf(audit.getValue().getDetails())).doesNotContain("B1234567");
    }

    @Test
    @DisplayName("the record's contact fields are checked too: an unreadable phone registers nothing")
    void anUnreadablePhoneRegistersNothing() {
        ExistingAccountPatientRequestDTO request = request();
        request.getPatient().setPhoneNumberPrimary("not a phone");

        assertThatThrownBy(() -> service.register(request, deskUserId, Locale.FRENCH))
            .isInstanceOfSatisfying(jakarta.validation.ConstraintViolationException.class, e ->
                assertThat(e.getConstraintViolations()).extracting(v -> v.getPropertyPath().toString())
                    .contains("phoneNumberPrimary"));
        verify(patientService, never()).createPatientOnConfirmedStaffAccount(any(), any());
    }

    @Test
    @DisplayName("F5: a code not read back for this step (another purpose, desk or hospital) registers nothing")
    void withoutTheCodeNothingIsWritten() {
        when(phoneVerificationService.consumeBoundChallenge(challengeId, nurse.getPhoneNumber(),
            PhoneOtpPurpose.EXISTING_ACCOUNT_LINK, deskUserId, hospitalA, null)).thenReturn(false);
        // A registration code for the same phone would have been accepted by the old, unbound claim.
        when(phoneVerificationService.consumeVerifiedChallenge(challengeId, nurse.getPhoneNumber())).thenReturn(true);
        ExistingAccountPatientRequestDTO request = request();

        assertThatThrownBy(() -> service.register(request, deskUserId, Locale.FRENCH))
            .isInstanceOf(ConflictException.class).hasMessage("phoneVerificationId:linkedAccount.codeNotConfirmed");
        verify(assignmentService, never()).assignRoleOnAccountCreation(any());
        verify(patientService, never()).createPatientOnConfirmedStaffAccount(any(), any());
    }

    @Test
    @DisplayName("the account-link rules are asked before any code is sent or anything written")
    void theLinkRulesComeFirst() {
        doThrow(new ConflictException(PatientAccountLinkGuard.EXISTING_NOT_LINKABLE_KEY))
            .when(accountLinkGuard).requireLinkableExistingStaffAccount(nurse, hospitalA);
        ExistingAccountPatientRequestDTO request = request();

        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId)).isInstanceOf(ConflictException.class);
        // At the register step an account no code could be sent to answers as a code not read back.
        assertThatThrownBy(() -> service.register(request, deskUserId, Locale.FRENCH))
            .isInstanceOf(ConflictException.class).hasMessage("phoneVerificationId:linkedAccount.codeNotConfirmed");
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
        verify(phoneVerificationService, never()).consumeBoundChallenge(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("F6: once the desk's codes are used up, a linkable and an unknown identifier get the same answer")
    void aCappedDeskGetsOneAnswerWhateverItNames() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        when(phoneVerificationService.sendCapReached(deskUserId)).thenReturn(true);

        for (String identifier : List.of("awa.nurse", "nobody")) {
            assertThatThrownBy(() -> service.sendCode(identifier, deskUserId))
                .as(identifier).isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("phoneVerification.limitReached");
        }
        verify(accountLookup, never()).find(any(), any());
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("F6: refusals count: after the hour's allowance a linkable identifier answers as the capped desk")
    void refusalsCountTowardsTheLimit() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        for (int i = 0; i < DeskAccountLookupThrottle.MAX_REFUSALS; i++) {
            assertThatThrownBy(() -> service.sendCode("nobody", deskUserId))
                .isInstanceOf(ConflictException.class).hasMessage(PatientAccountLinkGuard.EXISTING_NOT_LINKABLE_KEY);
        }
        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("phoneVerification.limitReached");
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
        verify(auditEventLogService, org.mockito.Mockito.atLeast(DeskAccountLookupThrottle.MAX_REFUSALS + 1))
            .logEvent(any());
    }

    @Test
    @DisplayName("F3: every refusal is one answer, and no code is sent for any of them")
    void everyRefusalIsOneAnswerAndNoSms() {
        String notLinkable = PatientAccountLinkGuard.EXISTING_NOT_LINKABLE_KEY;
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        User guardRefused = account("guard.refused", "+22670000001");
        doThrow(new ConflictException(notLinkable))
            .when(accountLinkGuard).requireLinkableExistingStaffAccount(guardRefused, hospitalA);
        account("sans.tel", " ");
        account("ferme", "+22670000002").setActive(false);
        User desk = account("guichet", "+22670000003");

        for (String identifier : List.of("nobody", "guard.refused", "sans.tel", "ferme", "guichet")) {
            UUID actor = "guichet".equals(identifier) ? desk.getId() : deskUserId;
            assertThatThrownBy(() -> service.sendCode(identifier, actor))
                .as(identifier).isInstanceOf(ConflictException.class).hasMessage(notLinkable);
        }
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());

        // A phone no code can be sent to (its shape, an untexted country) answers the same.
        account("abroad", "+33612345678");
        when(phoneVerificationService.requestVerification(eq("+33612345678"), any(), any(), any(), any()))
            .thenThrow(new FieldBusinessException("phoneNumber", "phoneVerification.phone.countryNotSupported"));
        assertThatThrownBy(() -> service.sendCode("abroad", deskUserId))
            .isInstanceOf(ConflictException.class).hasMessage(notLinkable);
    }

    private User account(String username, String phone) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setPhoneNumber(phone);
        user.setActive(true);
        when(accountLookup.find(eq(username), anyString())).thenReturn(Optional.of(user));
        return user;
    }

    @Test
    @DisplayName("a super-admin's global view acts at no hospital: refused")
    void aGlobalViewIsRefused() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());

        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    private ExistingAccountPatientRequestDTO request() {
        PatientRequestDTO patient = PatientRequestDTO.builder()
            .firstName("Awa").lastName("Ouedraogo").dateOfBirth(LocalDate.of(1991, 3, 4)).gender("F")
            .phoneNumberPrimary("+22670112233").city("Ouagadougou").country("Burkina Faso").build();
        return new ExistingAccountPatientRequestDTO("awa.nurse", challengeId, IdentityDocumentType.NATIONAL_ID_CARD,
            "B1234567", true, patient);
    }
}
