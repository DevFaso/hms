package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.IdentityDocumentType;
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
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.LocalDateTime;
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
            phoneVerificationService, patientService, assignmentService, assignmentRepository, roleRepository,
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
        when(assignmentService.assignRoleOnAccountCreation(any())).thenReturn(created);
        when(assignmentRepository.findById(patientAssignment.getId())).thenReturn(Optional.of(patientAssignment));
        when(phoneVerificationService.requestRegistrationVerification(nurse.getPhoneNumber(), deskUserId, hospitalA))
            .thenReturn(new PhoneVerificationService.ChallengeView(challengeId, "+226 ** ** 22 33",
                LocalDateTime.now().plusMinutes(10), false));
        when(phoneVerificationService.consumeVerifiedChallenge(challengeId, nurse.getPhoneNumber())).thenReturn(true);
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
        verify(phoneVerificationService).requestRegistrationVerification(nurse.getPhoneNumber(), deskUserId,
            hospitalA);
    }

    @Test
    @DisplayName("with the code read back: an active PATIENT role here, the record on the account, an audit row")
    void theRecordIsRegisteredOnTheAccount() {
        service.register(request(), deskUserId, Locale.FRENCH);

        ArgumentCaptor<UserRoleHospitalAssignmentRequestDTO> role =
            ArgumentCaptor.forClass(UserRoleHospitalAssignmentRequestDTO.class);
        verify(assignmentService).assignRoleOnAccountCreation(role.capture());
        assertThat(role.getValue().getUserId()).isEqualTo(nurse.getId());
        assertThat(role.getValue().getHospitalId()).isEqualTo(hospitalA);
        assertThat(role.getValue().getRoleId()).isEqualTo(patientRole.getId());
        assertThat(role.getValue().isNoInvitation()).isTrue();
        assertThat(patientAssignment.getActive()).isTrue();

        ArgumentCaptor<PatientRequestDTO> record = ArgumentCaptor.forClass(PatientRequestDTO.class);
        verify(patientService).createPatientOnConfirmedStaffAccount(record.capture(), eq(Locale.FRENCH));
        assertThat(record.getValue().getUserId()).isEqualTo(nurse.getId());
        assertThat(record.getValue().getHospitalId()).isEqualTo(hospitalA);
        verify(patientService, never()).createPatientByStaff(any(), any());

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.EXISTING_ACCOUNT_LINKED_TO_PATIENT);
        assertThat(audit.getValue().getUserId()).isEqualTo(deskUserId);
        assertThat(String.valueOf(audit.getValue().getDetails())).doesNotContain("B1234567");
    }

    @Test
    @DisplayName("a code not read back for this account's phone registers nothing")
    void withoutTheCodeNothingIsWritten() {
        when(phoneVerificationService.consumeVerifiedChallenge(challengeId, nurse.getPhoneNumber())).thenReturn(false);
        ExistingAccountPatientRequestDTO request = request();

        assertThatThrownBy(() -> service.register(request, deskUserId, Locale.FRENCH))
            .isInstanceOf(FieldBusinessException.class).hasMessageContaining("linkedAccount.codeNotConfirmed");
        verify(assignmentService, never()).assignRoleOnAccountCreation(any());
        verify(patientService, never()).createPatientOnConfirmedStaffAccount(any(), any());
    }

    @Test
    @DisplayName("the account-link rules are asked before any code is sent or anything written")
    void theLinkRulesComeFirst() {
        doThrow(new ConflictException("identifier:linkedAccount.staffHere"))
            .when(accountLinkGuard).requireLinkableExistingStaffAccount(nurse, hospitalA);
        ExistingAccountPatientRequestDTO request = request();

        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.register(request, deskUserId, Locale.FRENCH))
            .isInstanceOf(ConflictException.class);
        verify(phoneVerificationService, never()).requestRegistrationVerification(any(), any(), any());
        verify(phoneVerificationService, never()).consumeVerifiedChallenge(any(), any());
    }

    @Test
    @DisplayName("an unknown, switched-off or own account, or one with no phone, is refused")
    void unusableAccountsAreRefused() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.sendCode("nobody", deskUserId))
            .isInstanceOf(ConflictException.class).hasMessageContaining("linkedAccount.notLinkable");

        assertThatThrownBy(() -> service.sendCode("awa.nurse", nurse.getId()))
            .isInstanceOf(AccessDeniedException.class);

        nurse.setPhoneNumber(" ");
        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId))
            .isInstanceOf(ConflictException.class).hasMessageContaining("linkedAccount.noPhone");

        nurse.setPhoneNumber("+22670112233");
        nurse.setActive(false);
        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId))
            .isInstanceOf(ConflictException.class).hasMessageContaining("linkedAccount.notLinkable");
    }

    @Test
    @DisplayName("a super-admin's global view acts at no hospital: refused")
    void aGlobalViewIsRefused() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());

        assertThatThrownBy(() -> service.sendCode("awa.nurse", deskUserId)).isInstanceOf(AccessDeniedException.class);
    }

    private ExistingAccountPatientRequestDTO request() {
        PatientRequestDTO patient = PatientRequestDTO.builder()
            .firstName("Awa").lastName("Ouedraogo").dateOfBirth(LocalDate.of(1991, 3, 4)).gender("F")
            .phoneNumberPrimary("+22670112233").city("Ouagadougou").country("Burkina Faso").build();
        return new ExistingAccountPatientRequestDTO("awa.nurse", challengeId, IdentityDocumentType.NATIONAL_ID_CARD,
            "B1234567", true, patient);
    }
}
