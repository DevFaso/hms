package com.example.hms.service;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.UserRoleHospitalAssignmentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.assignment.UserRoleAssignmentPublicViewDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.UserRoleRepository;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentResponseDTO;
import com.example.hms.service.support.UserAccountAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class UserRoleHospitalAssignmentServiceImplTest {

    @Mock private SmsService smsService;
    @Mock private EmailService emailService;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private AssignmentLinkService assignmentLinkService;
    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRoleRepository userRoleRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private OrganizationRepository organizationRepository;
    @Mock private UserRoleHospitalAssignmentMapper mapper;
    @Mock private MessageSource messageSource;
    @Mock private com.example.hms.security.provider.FacilityAssignmentGuard facilityAssignmentGuard;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private com.example.hms.security.LoginAttemptService loginAttemptService;
    @Mock private com.example.hms.repository.StaffRepository staffRepository;
    @Mock private com.example.hms.repository.EncounterRepository encounterRepository;
    /** The caller rules have their own tests (UserAccountAccessTest, AssignmentGrantScopeTest); here a super-admin's scope. */
    @Mock private com.example.hms.service.support.UserAccountAccess accountAccess;
    @Mock private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Mock private com.example.hms.service.support.AssignmentReferences assignmentReferences;
    @Mock private com.example.hms.repository.PatientRepository patientRepository;
    @Mock private com.example.hms.service.support.ActivationCodeBurner activationCodeBurner;
    @Mock private org.springframework.beans.factory.ObjectProvider<org.springframework.security.crypto.password.PasswordEncoder>
        passwordEncoderProvider;

    @Mock private PasswordResetService passwordResetService;

    @InjectMocks
    private UserRoleHospitalAssignmentServiceImpl service;

    private UserRoleHospitalAssignment assignment;
    private User assignee;
    private Role role;
    private Hospital hospital;

    private static final String VALID_CODE   = "ASSIGN-001";
    private static final String VALID_PIN    = "123456";

    @BeforeEach
    void setUp() {
        assignee = new User();
        assignee.setId(UUID.randomUUID());
        assignee.setUsername("jdoe");
        assignee.setFirstName("John");
        assignee.setLastName("Doe");
        assignee.setEmail("jdoe@hospital.com");

        role = new Role();
        role.setId(UUID.randomUUID());
        role.setName("ROLE_NURSE");
        role.setCode("ROLE_NURSE");

        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Central Hospital");
        hospital.setCode("CH01");

        assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setAssignmentCode(VALID_CODE);
        assignment.setConfirmationCode(VALID_PIN);
        assignment.setUser(assignee);
        assignment.setRole(role);
        assignment.setHospital(hospital);

        // MessageSource always returns the default message in these unit tests —
        // lenient because not every test path reaches a message lookup.
        org.mockito.Mockito.lenient()
            .when(messageSource.getMessage(anyString(), any(), anyString(), any()))
            .thenAnswer(inv -> inv.getArgument(2));
        org.mockito.Mockito.lenient()
            .when(assignmentLinkService.buildProfileCompletionUrl(anyString()))
            .thenReturn("https://app/complete/" + VALID_CODE);
        org.mockito.Mockito.lenient()
            .when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(true, java.util.Set.of()));
        com.example.hms.service.support.UserAccountAccess.Grant anywhere =
            mock(com.example.hms.service.support.UserAccountAccess.Grant.class);
        org.mockito.Mockito.lenient()
            .when(accountAccess.requireMayGrant(any()))
            .thenReturn(anywhere);
        // ...and names any existing account (QA D4020; the real rule: AssignmentHolderReachTest).
        callerReach(true);
        // The first-password claim succeeds unless a test says a simultaneous activation won it.
        org.mockito.Mockito.lenient()
            .when(userRepository.claimFirstPassword(any(), any(), any())).thenReturn(1);
        org.mockito.Mockito.lenient()
            .when(userRepository.claimFirstPasswordNeverChanged(any(), any())).thenReturn(1);
        service.setPasswordResetService(passwordResetService);
    }

    // -----------------------------------------------------------------------
    // 1. Successful verification with a valid code
    // -----------------------------------------------------------------------

    @Test
    void verifyAssignmentByCode_success_returnsPublicView() {
        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        UserRoleAssignmentPublicViewDTO dto = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(dto).isNotNull();
        assertThat(dto.isConfirmationVerified()).isTrue();
        assertThat(dto.getAssignmentCode()).isEqualTo(VALID_CODE);
        verify(assignmentRepository).findByAssignmentCode(VALID_CODE);
    }

    @Test
    void verifyAssignmentByCode_verifiedButInactive_finishesTheActivation() {
        // The wedged state an older registrar confirm left behind:
        // confirmationVerifiedAt stamped, nothing activated. The idempotent
        // branch must NOT swallow this - the assignee still holds the code,
        // so verification completes the activation instead of locking the
        // account out forever.
        assignee.setActive(false);
        assignment.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(1));
        assignment.setActive(false);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(assignment.getActive()).isTrue();
        assertThat(assignee.isActive()).isTrue();
    }

    @Test
    void confirmAssignment_byRegistrar_activatesBothTheAssignmentAndTheUser() {
        // Registrar confirmation presents the same code the assignee
        // received, so it must complete verification outright: stamping only
        // confirmationVerifiedAt used to trip verifyAssignmentByCode's
        // already-verified branch, and the assignee could then never
        // activate through the advertised path.
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setUsername("registrar");
        assignment.setRegisteredBy(registrar);
        assignee.setActive(false);

        org.springframework.security.core.context.SecurityContextHolder.getContext()
            .setAuthentication(new org.springframework.security.authentication
                .UsernamePasswordAuthenticationToken("registrar", "n/a", java.util.List.of()));
        try {
            when(assignmentRepository.findById(assignment.getId()))
                .thenReturn(Optional.of(assignment));
            when(accountAccess.currentUserId()).thenReturn(Optional.of(registrar.getId()));
            when(userRepository.findById(registrar.getId())).thenReturn(Optional.of(registrar));
            when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

            service.confirmAssignment(assignment.getId(), VALID_PIN);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        assertThat(assignment.getConfirmationVerifiedAt()).isNotNull();
        assertThat(assignment.getActive()).isTrue();
        assertThat(assignee.isActive()).isTrue();
        verify(userRepository).save(assignee);
    }

    /** Registrar confirmation of a never-used account the holder can be reached at: a set-password link, no password. */
    @Test
    void confirmAssignment_ofANeverUsedAccount_sendsTheHolderASetPasswordLink() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setPasswordHash("hash-of-the-registration-password");

        UserRoleHospitalAssignmentResponseDTO dto = confirmAsRegistrar();

        assertThat(assignee.isActive()).isTrue();
        // No transaction in a unit test: the after-commit send runs inline.
        verify(passwordResetService).sendSetPasswordLink(assignee.getId(), java.util.Locale.FRENCH);
        assertThat(dto.getTemporaryPassword()).as("nothing to hand over: the holder sets their own").isNull();
        assertThat(assignee.getPasswordHash()).isEqualTo("hash-of-the-registration-password");
        verify(passwordEncoderProvider, never()).getObject();
    }

    /** Registrar confirmation of a never-used account nothing reaches: the first password, in the response only. */
    @Test
    void confirmAssignment_ofANeverUsedAccountWithNoChannel_handsTheRegistrarAFirstPassword() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setEmail(null);
        assignee.setPhoneNumber(null);
        assignee.setPasswordHash("hash-of-the-registration-password");
        org.springframework.security.crypto.password.PasswordEncoder encoder =
            mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        when(passwordEncoderProvider.getObject()).thenReturn(encoder);
        when(encoder.encode(anyString())).thenAnswer(inv -> "bcrypt(" + inv.getArgument(0) + ")");

        UserRoleHospitalAssignmentResponseDTO dto = confirmAsRegistrar();

        assertThat(dto.getTemporaryUsername()).isEqualTo("jdoe");
        assertThat(dto.getTemporaryPassword()).hasSize(14);
        assertThat(assignee.getPasswordHash()).isEqualTo("bcrypt(" + dto.getTemporaryPassword() + ")");
        assertThat(assignee.getTemporaryPasswordExpiresAt()).isNotNull();
        verify(passwordResetService, never()).sendSetPasswordLink(any(), any());
    }

    /** An account in use gets neither: its password is its holder's. */
    @Test
    void confirmAssignment_ofAnAccountInUse_touchesNoPassword() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setLastLoginAt(LocalDateTime.now().minusDays(2));

        UserRoleHospitalAssignmentResponseDTO dto = confirmAsRegistrar();

        assertThat(dto.getTemporaryPassword()).isNull();
        verify(passwordResetService, never()).sendSetPasswordLink(any(), any());
    }

    private UserRoleHospitalAssignmentResponseDTO confirmAsRegistrar() {
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setUsername("registrar");
        assignment.setRegisteredBy(registrar);
        org.springframework.security.core.context.SecurityContextHolder.getContext()
            .setAuthentication(new org.springframework.security.authentication
                .UsernamePasswordAuthenticationToken("registrar", "n/a", java.util.List.of()));
        try {
            when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
            when(accountAccess.currentUserId()).thenReturn(Optional.of(registrar.getId()));
            when(userRepository.findById(registrar.getId())).thenReturn(Optional.of(registrar));
            when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            org.mockito.Mockito.lenient().when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
            org.mockito.Mockito.lenient().when(mapper.toResponseDTO(any()))
                .thenAnswer(inv -> new UserRoleHospitalAssignmentResponseDTO());
            return service.confirmAssignment(assignment.getId(), VALID_PIN);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /**
     * The same code sent twice at once: the request that loses the claim on the
     * first password shows none and issues none, so no page shows a password
     * the other request already replaced.
     */
    @Test
    void verifyAssignmentByCode_aSimultaneousSecondRequestIssuesNoPassword() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        LocalDateTime readAt = LocalDateTime.now().minusHours(1);
        assignee.setPasswordChangedAt(readAt);
        assignee.setPasswordHash("hash-of-the-registration-password");
        when(userRepository.claimFirstPassword(eq(assignee.getId()), eq(readAt), any())).thenReturn(0);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));

        UserRoleAssignmentPublicViewDTO view = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(view.getTempPassword()).isNull();
        assertThat(assignee.getPasswordHash()).isEqualTo("hash-of-the-registration-password");
        verify(passwordEncoderProvider, never()).getObject();
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void verifyAssignmentByCode_neverSwitchesOnAnAccountAnAdministratorDisabled() {
        // V184: a super-admin disabled the invitee before their first sign-in.
        // The outstanding code is refused outright: nothing confirmed, the
        // assignment stays off, no credentials handed out.
        assignee.setActive(false);
        assignee.setDeactivatedByAdminAt(java.time.LocalDateTime.now());
        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));

        assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, VALID_PIN))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);

        assertThat(assignment.getConfirmationVerifiedAt()).isNull();
        assertThat(assignee.isActive()).isFalse();
        verify(assignmentRepository, never()).save(any());
        verify(userRepository, never()).save(assignee);
    }

    @Test
    void verifyAssignmentByCode_activatesBothTheAssignmentAndTheUser() {
        // Since option A (2026-09-02), admin-registered accounts - staff AND
        // patients - start inactive, and this call is the ONE thing that
        // makes them usable. If it stopped activating either row, every new
        // registration would be locked out with a green 200 behind it.
        assignee.setActive(false);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(assignment.getActive()).isTrue();
        assertThat(assignment.getConfirmationVerifiedAt()).isNotNull();
        assertThat(assignee.isActive()).isTrue();
        verify(userRepository).save(assignee);
        // The welcome mail hands out temp credentials, so trying them before
        // confirming this code is the expected mistake — and those refusals
        // count toward the login lockout. Without clearing the counter here
        // the holder is locked out at the moment activation succeeds.
        verify(loginAttemptService).resetAttempts(assignee.getId());
    }

    /**
     * QA r70 D3201: a staff member whose temporary password was in an e-mail that never arrived gets one at
     * activation, on the page (the patient's path), and it replaces the e-mailed one.
     */
    @Test
    void verifyAssignmentByCode_issuesAFirstPasswordToAnAccountNeverUsed() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setPasswordHash("hash-of-the-emailed-password");
        org.springframework.security.crypto.password.PasswordEncoder encoder =
            mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        when(passwordEncoderProvider.getObject()).thenReturn(encoder);
        when(encoder.encode(anyString())).thenAnswer(inv -> "bcrypt(" + inv.getArgument(0) + ")");
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserRoleAssignmentPublicViewDTO view = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(view.getTempUsername()).isEqualTo("jdoe");
        assertThat(view.getTempPassword()).hasSize(14);
        assertThat(view.isCredentialsReissued()).isTrue();
        assertThat(assignee.getPasswordHash()).isEqualTo("bcrypt(" + view.getTempPassword() + ")");
        // Still replaced at first sign-in.
        assertThat(assignee.isForcePasswordChange()).isTrue();
        assertThat(assignee.isActive()).isTrue();
    }

    @Test
    void verifyAssignmentByCode_neverResetsTheSecretOfAnAccountInUse() {
        // Active already (a second role for someone who signs in): their password is theirs.
        assignee.setActive(true);
        assignee.setForcePasswordChange(true);
        assignee.setPasswordHash("their-own");
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        UserRoleAssignmentPublicViewDTO view = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(view.getTempPassword()).isNull();
        assertThat(view.isCredentialsReissued()).isFalse();
        assertThat(assignee.getPasswordHash()).isEqualTo("their-own");
        verify(passwordEncoderProvider, never()).getObject();
    }

    @Test
    void verifyAssignmentByCode_keepsThePasswordOfAnAccountThatHasSignedInBefore() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setLastLoginAt(LocalDateTime.now().minusDays(3));
        assignee.setPasswordHash("their-own");
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserRoleAssignmentPublicViewDTO view = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(view.getTempPassword()).isNull();
        assertThat(assignee.getPasswordHash()).isEqualTo("their-own");
    }

    // -----------------------------------------------------------------------
    // 2. Wrong / incorrect confirmation PIN → BusinessException
    // -----------------------------------------------------------------------

    @Test
    void verifyAssignmentByCode_wrongPin_throwsBusinessException() {
        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));

        assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, "WRONG"))
            .isInstanceOf(BusinessException.class);

        verify(assignmentRepository, never()).save(any());
    }

    // -----------------------------------------------------------------------
    // 3. Blank / null assignment code → ResourceNotFoundException
    // -----------------------------------------------------------------------

    @Test
    void verifyAssignmentByCode_blankCode_throwsResourceNotFoundException() {
        assertThatThrownBy(() -> service.verifyAssignmentByCode("  ", VALID_PIN))
            .isInstanceOf(ResourceNotFoundException.class);

        assertThatThrownBy(() -> service.verifyAssignmentByCode(null, VALID_PIN))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // -----------------------------------------------------------------------
    // 4. Already-verified assignment → returns DTO without re-verifying
    // -----------------------------------------------------------------------

    @Test
    void verifyAssignmentByCode_alreadyVerified_returnsExistingViewWithoutSaving() {
        assignment.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(1));
        assignment.setActive(true);

        when(assignmentRepository.findByAssignmentCode(VALID_CODE))
            .thenReturn(Optional.of(assignment));

        UserRoleAssignmentPublicViewDTO dto = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(dto.isConfirmationVerified()).isTrue();
        // Must NOT save again for an already-verified assignment
        verify(assignmentRepository, never()).save(any());
    }

    // -----------------------------------------------------------------------
    // 5. A new account's first password: shown once, stored only as a hash, expiring
    // -----------------------------------------------------------------------

    @Test
    void verifyAssignmentByCode_aNewAccountGetsAFirstPasswordStoredOnlyAsAHashThatExpires() {
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        assignee.setPasswordHash("hash-of-the-registration-password");
        org.springframework.security.crypto.password.PasswordEncoder encoder =
            mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        when(passwordEncoderProvider.getObject()).thenReturn(encoder);
        when(encoder.encode(anyString())).thenAnswer(inv -> "bcrypt(" + inv.getArgument(0) + ")");
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        LocalDateTime before = LocalDateTime.now();

        UserRoleAssignmentPublicViewDTO dto = service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        // Shown once, in this response only.
        assertThat(dto.getTempUsername()).isEqualTo("jdoe");
        assertThat(dto.getTempPassword()).hasSize(14);
        // Kept as its hash, never in clear.
        assertThat(assignee.getPasswordHash()).isEqualTo("bcrypt(" + dto.getTempPassword() + ")");
        // Replaced before any other use, and expires after 72 hours.
        assertThat(assignee.isForcePasswordChange()).isTrue();
        assertThat(assignee.getTemporaryPasswordExpiresAt())
            .isBetween(before.plusHours(72), LocalDateTime.now().plusHours(72));
    }

    // ---- QA D418: anonymous re-send of a pending activation code ----

    @Test
    void resendPendingActivationCode_claimRefused_sendsNothing_D418() {
        when(assignmentRepository.claimActivationResend(any(), anyString(), any(), any(), any())).thenReturn(0);

        boolean sent = service.resendPendingActivationCode(assignment.getId(), java.time.Duration.ofMinutes(5));

        assertThat(sent).isFalse();
        verify(assignmentRepository, never()).findById(any());
        verify(smsService, never()).send(anyString(), anyString());
    }

    @Test
    void resendPendingActivationCode_claimed_sendsAFreshSixDigitCodeWithTheCooldownCutoff_D418() {
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.claimActivationResend(any(), anyString(), any(), any(), any())).thenReturn(1);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.ArgumentCaptor<String> code = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<LocalDateTime> now = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        org.mockito.ArgumentCaptor<LocalDateTime> cutoff = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);

        boolean sent = service.resendPendingActivationCode(assignment.getId(), java.time.Duration.ofMinutes(5));

        assertThat(sent).isTrue();
        verify(assignmentRepository).claimActivationResend(
            org.mockito.ArgumentMatchers.eq(assignment.getId()), code.capture(), now.capture(), cutoff.capture(),
            org.mockito.ArgumentMatchers.eq(com.example.hms.security.provider.FacilityAssignmentGuard.CLOSED_STATES));
        assertThat(code.getValue()).matches("[0-9]{6}");
        assertThat(cutoff.getValue()).isEqualTo(now.getValue().minusMinutes(5));
        // The notification went out (it reloads the row the claim updated).
        verify(assignmentRepository).findById(assignment.getId());
    }

    @Test
    void delayedRegistrationListenerDoesNotResendAnAlreadyAcceptedCode() {
        LocalDateTime issued = LocalDateTime.now().minusMinutes(1);
        assignment.setConfirmationSentAt(issued);
        assignment.setActivationSmsAcceptedAt(issued.plusSeconds(1));
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        service.sendNotifications(assignment.getId(), true);
        var order = org.mockito.Mockito.inOrder(assignmentRepository);
        order.verify(assignmentRepository).lockActivationDelivery(assignment.getId());
        order.verify(assignmentRepository).findById(assignment.getId());
        org.mockito.Mockito.verifyNoInteractions(smsService, emailService);
    }

    private UserRoleHospitalAssignmentService transactionalService(DataSourceTransactionManager manager) {
        var transactions = new TransactionInterceptor();
        transactions.setTransactionManager(manager);
        transactions.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(service);
        factory.addAdvice(transactions);
        return (UserRoleHospitalAssignmentService) factory.getProxy();
    }

    private static EmbeddedDatabase activationDatabase() {
        return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
    }

    @Test
    void notificationDeliveryUsesItsOwnTransactionAndRefusalLeavesNoCooldown() {
        EmbeddedDatabase database = activationDatabase();
        try {
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("create table delivery_attempt (assignment_id uuid)");
            var manager = new DataSourceTransactionManager(database);
            var notifications = transactionalService(manager);
            assignee.setPhoneNumber("+22670000000");
            UUID id = assignment.getId();
            when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
            when(smsService.sendTracked(anyString(), anyString())).thenAnswer(invocation -> {
                jdbc.update("insert into delivery_attempt values (?)", id);
                throw new com.example.hms.service.integration.SmsRecipientNotAllowedException();
            });
            new TransactionTemplate(manager).executeWithoutResult(outer -> {
                notifications.sendNotifications(id);
                outer.setRollbackOnly();
            });
            // The independent delivery attempt survives rollback of its caller.
            assertThat(jdbc.queryForList("select assignment_id from delivery_attempt", UUID.class))
                .containsExactly(id);
            assertThat(assignment.getActivationSmsAcceptedAt()).isNull();
        } finally {
            database.shutdown();
        }
    }

    private void acceptedActivationSms() {
        when(smsService.deliversRealSms()).thenReturn(true);
        when(smsService.sendTracked(anyString(), anyString())).thenAnswer(invocation -> {
            assertThat(assignment.getActivationSmsAcceptedAt()).isNull();
            return new SmsService.SmsSendReceipt("test", null);
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"sms.recipient.notAllowlisted", "sms.provider.rejected"})
    void deskRefusalReturnsReasonAndLeavesCooldownUnset(String key) {
        deskCaller("ROLE_RECEPTIONIST");
        EmbeddedDatabase database = activationDatabase();
        try {
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("create table claimed_activation (patient_id uuid)");
            var desk = transactionalService(new DataSourceTransactionManager(database));
            UUID patient = pendingPatientInvitation();
            assignee.setPhoneNumber("+22670000000");
            when(assignmentRepository.claimDeskActivationResend(any(), anyString(), any(), any(), any()))
                .thenAnswer(call -> jdbc.update("insert into claimed_activation values (?)", patient));
            RuntimeException failure = key.equals("sms.recipient.notAllowlisted")
                ? new com.example.hms.service.integration.SmsRecipientNotAllowedException()
                : new IllegalStateException(key);
            when(smsService.sendTracked(anyString(), anyString())).thenThrow(failure);
            UUID hospitalId = hospital.getId();
            assertThatThrownBy(() -> desk.resendPatientActivation(patient, hospitalId))
                .isInstanceOf(com.example.hms.exception.BusinessException.class).extracting("messageKey").isEqualTo(key);
            assertThat(jdbc.queryForList("select patient_id from claimed_activation", UUID.class)).isEmpty();
            assertThat(assignment.getActivationSmsAcceptedAt()).isNull();
        } finally {
            database.shutdown();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    // ---- Delivery report: the registrar must learn when nothing was sent ----

    @Test
    void sendNotifications_reportsDeadTransportsInsteadOfSilence() {
        // The dev-outage shape: MAIL_USER unset (SMTP send throws, mock
        // reports deliversRealEmail=false) and the mock SMS channel. The
        // report must say NOT_CONFIGURED / MOCKED — before this existed the
        // API returned a green 200 over a swallowed WARN log.
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));
        doThrow(new RuntimeException("SMTP auth failed"))
            .when(emailService).sendRoleAssignmentConfirmationEmail(
                any(), any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            var report = com.example.hms.utility.ActivationDeliveryTracker.close();
            assertThat(report)
                .extracting(
                    com.example.hms.payload.dto.NotificationDeliveryStatusDTO::getChannel,
                    com.example.hms.payload.dto.NotificationDeliveryStatusDTO::getOutcome)
                .containsExactlyInAnyOrder(
                    org.assertj.core.groups.Tuple.tuple("EMAIL", "NOT_CONFIGURED"),
                    org.assertj.core.groups.Tuple.tuple("SMS", "MOCKED"));
            assertThat(report)
                .as("targets are masked, never the raw address/number")
                .extracting(com.example.hms.payload.dto.NotificationDeliveryStatusDTO::getTarget)
                .containsExactlyInAnyOrder("j***@hospital.com", "+226*****56");
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    void qaD1061_aDependantWithNoPhoneAndNoEmailIsNeverReportedAsSentBySms() {
        // A child registered under a guardian's number: no login phone, no e-mail.
        assignee.setPhoneNumber(null);
        assignee.setEmail(null);
        // A new account, never used: it is owed sign-in details no channel can carry.
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(smsService.deliversRealSms()).thenReturn(true);

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            var report = com.example.hms.utility.ActivationDeliveryTracker.close();
            assertThat(report)
                .filteredOn(r -> "CREDENTIALS".equals(r.getPurpose()))
                .isNotEmpty()
                .extracting(com.example.hms.payload.dto.NotificationDeliveryStatusDTO::getOutcome)
                .doesNotContain("SENT");
            verify(smsService, never()).send(org.mockito.ArgumentMatchers.isNull(), any());
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    void sendNotifications_skipsTheAssignmentMailWhenTheWelcomeMailCarriesTheCode() {
        // D10: a new single-role staff account gets ONE mail (the welcome
        // mail with the code); the role-assignment mail must not follow it.
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));

        assignment.setConfirmationCode("602517");
        assignment.setAssignmentCode("CTO-TEST-0001");
        service.sendNotifications(assignment.getId(), true);

        verify(emailService, never()).sendRoleAssignmentConfirmationEmail(
            any(), any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void sendNotifications_stillMailsTheCodeWhenTheWelcomeMailCannotCarryIt() {
        // Without an assignment code the welcome mail has no link to carry the
        // code with and falls back to "see the other mail": that mail must
        // then still go out, or the new user never receives the code.
        assignment.setConfirmationCode("602517");
        assignment.setAssignmentCode(null);
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));

        service.sendNotifications(assignment.getId(), true);

        verify(emailService).sendRoleAssignmentConfirmationEmail(
            any(), any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void sendNotifications_reportsTheActivationMailAsQueuedNotSent() {
        // The mail goes to the outbox (V173): a normal return means QUEUED,
        // and the report must not claim the SMTP server has it yet.
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            assertThat(com.example.hms.utility.ActivationDeliveryTracker.close())
                .filteredOn(r -> "EMAIL".equals(r.getChannel()))
                .singleElement()
                .satisfies(r -> assertThat(r.getOutcome()).isEqualTo("QUEUED"));
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    void sendNotifications_reportsFailedWhenARealTransportRefused() {
        // Same throw, but the transport IS configured — the report must say
        // FAILED (retry material) rather than NOT_CONFIGURED (ops material).
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));
        when(emailService.deliversRealEmail()).thenReturn(true);
        doThrow(new RuntimeException("mailbox unavailable"))
            .when(emailService).sendRoleAssignmentConfirmationEmail(
                any(), any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            assertThat(com.example.hms.utility.ActivationDeliveryTracker.close())
                .filteredOn(r -> "EMAIL".equals(r.getChannel()))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.getOutcome()).isEqualTo("FAILED");
                    // The raw exception text must never reach the response:
                    // validateAddresses embeds the FULL unmasked address in
                    // its message, so detail is a fixed operator hint.
                    assertThat(r.getDetail()).doesNotContain("mailbox unavailable");
                });
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    void sendNotifications_assigneeSmsStillGoesOutWhenAnFyiSmsThrows() {
        // The registrar/hospital FYI messages are couriers of convenience;
        // a throwing FYI send used to abort the whole SMS block before the
        // one activation SMS that matters was even attempted.
        assignee.setPhoneNumber("+22670123456");
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setPhoneNumber("+22699999999");
        assignment.setRegisteredBy(registrar);
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));
        // One doAnswer, not doThrow(eq(...)): under STRICT_STUBS a call with
        // non-matching args to a stubbed method throws PotentialStubbingProblem,
        // which the production catch would record as a FAILED assignee send.
        doAnswer(inv -> {
            if ("+22699999999".equals(inv.getArgument(0))) {
                throw new RuntimeException("gateway down");
            }
            return null;
        }).when(smsService).send(any(), any());

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            assertThat(com.example.hms.utility.ActivationDeliveryTracker.close())
                .filteredOn(r -> "SMS".equals(r.getChannel())
                    && "ACTIVATION".equals(r.getPurpose()))
                .singleElement()
                .satisfies(r -> assertThat(r.getOutcome()).isEqualTo("MOCKED"));
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    void sendNotifications_recordsNothingWhenNoControllerArmedTheTracker() {
        // Bulk import and background flows never arm collection; a pooled
        // thread must not accumulate outcomes for a later request to drain.
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));

        service.sendNotifications(assignment.getId());

        assertThat(com.example.hms.utility.ActivationDeliveryTracker.close()).isEmpty();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("K4: the registrar's and the hospital's copies say where the code went (masked), never the code")
    void k4_theRegistrarsAndTheHospitalsCopiesCarryNoCode() {
        role.setName("ROLE_PATIENT");
        role.setCode("ROLE_PATIENT");
        assignee.setPhoneNumber("+22670123456");
        hospital.setPhoneNumber("+22625300000");
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setPhoneNumber("+22699999999");
        assignment.setRegisteredBy(registrar);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));

        service.sendNotifications(assignment.getId());

        // The person activated gets the code; the two copies get the masked number it went to.
        org.mockito.ArgumentCaptor<Object[]> own = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(messageSource).getMessage(eq("sms.activation.patient"), own.capture(), anyString(), any());
        assertThat(own.getValue()).contains(VALID_PIN);
        for (String copy : java.util.List.of("sms.activation.registrar", "sms.activation.hospital")) {
            org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
            verify(messageSource).getMessage(eq(copy), args.capture(), anyString(), any());
            assertThat(args.getValue()).as(copy).doesNotContain(VALID_PIN).contains("+226*****56");
            assertThat(java.util.Arrays.toString(args.getValue())).as(copy)
                .doesNotContain(VALID_PIN, "+22670123456", "Doe");
        }
        verify(smsService).send("+22699999999", "sms.activation.registrar");
        verify(smsService).send("+22625300000", "sms.activation.hospital");
    }

    private void registrarAndHospitalNumbers() {
        hospital.setPhoneNumber("+22625300000");
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setPhoneNumber("+22699999999");
        assignment.setRegisteredBy(registrar);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a refused SMS and no e-mail: the copies say NOT sent, never « sent »")
    void r117_theCopiesSayNotSentWhenNothingWentOut() {
        assignee.setPhoneNumber("+22670123456");
        assignee.setEmail(null);
        registrarAndHospitalNumbers();
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId());

        verify(smsService).send("+22699999999", "sms.activation.registrar.notSent");
        verify(smsService).send("+22625300000", "sms.activation.hospital.notSent");
        verify(smsService, never()).send("+22699999999", "sms.activation.registrar");
        verify(smsService, never()).send("+22625300000", "sms.activation.hospital");
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(messageSource).getMessage(eq("sms.activation.registrar.notSent"), args.capture(), anyString(), any());
        assertThat(args.getValue()).contains("+226*****56").doesNotContain(VALID_PIN, "+22670123456");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a refused SMS with a queued e-mail: the copies name the e-mail, masked, as on its way")
    void r117_theCopiesNameTheQueuedEmailWhenTheSmsIsRefused() {
        assignee.setPhoneNumber("+22670123456");
        registrarAndHospitalNumbers();
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId());

        verify(smsService).send("+22699999999", "sms.activation.registrar.byEmail");
        verify(smsService).send("+22625300000", "sms.activation.hospital.byEmail");
        verify(smsService, never()).send("+22699999999", "sms.activation.registrar");
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(messageSource).getMessage(eq("sms.activation.registrar.byEmail"), args.capture(), anyString(), any());
        assertThat(java.util.Arrays.toString(args.getValue()))
            .doesNotContain(VALID_PIN, "jdoe@hospital.com", "+226*****56");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a refused SMS and a failed e-mail: the copies say NOT sent")
    void r117_theCopiesSayNotSentWhenTheEmailFailsToo() {
        assignee.setPhoneNumber("+22670123456");
        registrarAndHospitalNumbers();
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());
        doThrow(new IllegalStateException("smtp")).when(emailService).sendRoleAssignmentConfirmationEmail(
            anyString(), anyString(), anyString(), any(), anyString(), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean());

        service.sendNotifications(assignment.getId());

        verify(smsService).send("+22699999999", "sms.activation.registrar.notSent");
        verify(smsService).send("+22625300000", "sms.activation.hospital.notSent");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a provider that never answered: the copies say the send is not confirmed")
    void r117_theCopiesSayUnconfirmedWhenTheProviderNeverAnswered() {
        assignee.setPhoneNumber("+22670123456");
        registrarAndHospitalNumbers();
        doThrow(new IllegalStateException(com.example.hms.service.integration.SmsFailureKeys.UNKNOWN_OUTCOME))
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId());

        verify(smsService).send("+22699999999", "sms.activation.registrar.unconfirmed");
        verify(smsService).send("+22625300000", "sms.activation.hospital.unconfirmed");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: an accepted SMS: the copies still say sent, to the masked number")
    void r117_theCopiesSaySentWhenTheProviderTookTheSms() {
        assignee.setPhoneNumber("+22670123456");
        registrarAndHospitalNumbers();
        when(smsService.deliversRealSms()).thenReturn(true);
        when(smsService.sendTracked(anyString(), anyString()))
            .thenReturn(new SmsService.SmsSendReceipt("test", null));

        service.sendNotifications(assignment.getId());

        verify(smsService).send("+22699999999", "sms.activation.registrar");
        verify(smsService).send("+22625300000", "sms.activation.hospital");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a desk re-send whose SMS goes out sends the copies once, as sent")
    void r117_aDeskResendSendsTheCopiesWithTheRealOutcome() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            assignee.setPhoneNumber("+22670123456");
            registrarAndHospitalNumbers();
            when(assignmentRepository.claimDeskActivationResend(any(), anyString(), any(), any(), any())).thenReturn(1);
            when(smsService.deliversRealSms()).thenReturn(true);
            when(smsService.sendTracked(anyString(), anyString()))
                .thenReturn(new SmsService.SmsSendReceipt("test", null));

            service.resendNotifications(assignment.getId());

            verify(smsService, times(1)).send("+22699999999", "sms.activation.registrar");
            verify(smsService, times(1)).send("+22625300000", "sms.activation.hospital");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a desk re-send the gateway refuses sends NO copy to the registrar or the hospital")
    void r117_aRefusedDeskResendSendsNoCopy() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            assignee.setPhoneNumber("+22670123456");
            registrarAndHospitalNumbers();
            when(assignmentRepository.claimDeskActivationResend(any(), anyString(), any(), any(), any())).thenReturn(1);
            doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
                .when(smsService).sendTracked(eq("+22670123456"), anyString());
            UUID id = assignment.getId();

            assertThatThrownBy(() -> service.resendNotifications(id)).isInstanceOf(BusinessException.class);

            verify(smsService, never()).send(anyString(), anyString());
            // Refused before the e-mail: nothing is mailed either.
            verify(emailService, never()).sendRoleAssignmentConfirmationEmail(any(), any(), any(), any(), any(),
                any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: a desk re-send the provider never answered says so in the copies")
    void r117_anUnconfirmedDeskResendSaysSoInTheCopies() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            assignee.setPhoneNumber("+22670123456");
            registrarAndHospitalNumbers();
            when(assignmentRepository.claimDeskActivationResend(any(), anyString(), any(), any(), any())).thenReturn(1);
            doThrow(new IllegalStateException(com.example.hms.service.integration.SmsFailureKeys.UNKNOWN_OUTCOME))
                .when(smsService).sendTracked(eq("+22670123456"), anyString());
            UUID id = assignment.getId();

            assertThatThrownBy(() -> service.resendNotifications(id)).isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("sms.provider.unknownOutcome");

            verify(smsService).send("+22699999999", "sms.activation.registrar.unconfirmed");
            verify(smsService).send("+22625300000", "sms.activation.hospital.unconfirmed");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /** A brand-new staff invitation whose e-mail is the welcome mail: both codes, a number, copies to send. */
    private void welcomeCoveredInvitation() {
        assignment.setConfirmationCode("602517");
        assignment.setAssignmentCode("CTO-TEST-0001");
        assignee.setPhoneNumber("+22670123456");
        registrarAndHospitalNumbers();
    }

    /** The welcome mail's row in the ledger, as the registration's after-commit step left it. */
    private void welcomeMailRecorded(String storedOutcome) {
        var ledger = ledger();
        when(ledger.latestFor(any())).thenReturn(java.util.Map.of(assignment.getId(), List.of(
            com.example.hms.payload.dto.ActivationDeliveryStateDTO.builder()
                .channel(com.example.hms.payload.dto.NotificationDeliveryStatusDTO.CHANNEL_SMS)
                .outcome(com.example.hms.model.ActivationDeliveryState.OUTCOME_QUEUED).build(),
            com.example.hms.payload.dto.ActivationDeliveryStateDTO.builder()
                .channel(com.example.hms.payload.dto.NotificationDeliveryStatusDTO.CHANNEL_EMAIL)
                .outcome(storedOutcome).build())));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, SMS refused and no welcome-mail row (or no ledger): the copies say NOT sent")
    void r117_welcomePath_smsRefusedAndNoMailRecorded_saysNotSent() {
        welcomeCoveredInvitation();
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId(), true);

        verify(smsService).send("+22699999999", "sms.activation.registrar.notSent");
        verify(smsService).send("+22625300000", "sms.activation.hospital.notSent");
        verify(smsService, never()).send("+22699999999", "sms.activation.registrar.byEmail");
        // The deployment sending mail in general proves nothing about THIS mail.
        verify(emailService, never()).deliversRealEmail();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, SMS refused and the welcome mail recorded as failed: the copies say NOT sent")
    void r117_welcomePath_smsRefusedAndWelcomeFailed_saysNotSent() {
        welcomeCoveredInvitation();
        welcomeMailRecorded(com.example.hms.model.ActivationDeliveryState.OUTCOME_FAILED);
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId(), true);

        verify(smsService).send("+22699999999", "sms.activation.registrar.notSent");
        verify(smsService).send("+22625300000", "sms.activation.hospital.notSent");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, SMS refused and the welcome mail recorded as queued: the copies say by e-mail")
    void r117_welcomePath_smsRefusedAndWelcomeQueued_saysByEmail() {
        welcomeCoveredInvitation();
        // The SMS row of the same invitation, also « queued », is not the mail.
        welcomeMailRecorded(com.example.hms.model.ActivationDeliveryState.OUTCOME_QUEUED);
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId(), true);

        verify(smsService).send("+22699999999", "sms.activation.registrar.byEmail");
        verify(smsService).send("+22625300000", "sms.activation.hospital.byEmail");
        verify(emailService, never()).sendRoleAssignmentConfirmationEmail(
            any(), any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, the ledger cannot be read: the person's SMS still goes and the copies say NOT sent")
    void r117_welcomePath_ledgerReadFails_theSmsStillGoesAndTheCopiesSayNotSent() {
        welcomeCoveredInvitation();
        var ledger = ledger();
        when(ledger.latestFor(any())).thenThrow(new org.springframework.dao.QueryTimeoutException("ledger"));
        // The real helper, on a transaction manager that does nothing: it owns the failure of the read.
        service.setIsolatedReads(new com.example.hms.service.support.IsolatedReads(
            mock(org.springframework.transaction.PlatformTransactionManager.class)));
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId(), true);

        verify(ledger).latestFor(Set.of(assignment.getId()));
        verify(smsService).sendTracked(eq("+22670123456"), anyString());
        verify(smsService).send("+22699999999", "sms.activation.registrar.notSent");
        verify(smsService).send("+22625300000", "sms.activation.hospital.notSent");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, read through the isolated helper: a queued mail still makes the copies say by e-mail")
    void r117_welcomePath_isolatedRead_seesTheQueuedMail() {
        welcomeCoveredInvitation();
        welcomeMailRecorded(com.example.hms.model.ActivationDeliveryState.OUTCOME_QUEUED);
        service.setIsolatedReads(new com.example.hms.service.support.IsolatedReads(
            mock(org.springframework.transaction.PlatformTransactionManager.class)));
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        service.sendNotifications(assignment.getId(), true);

        verify(smsService).send("+22699999999", "sms.activation.registrar.byEmail");
        verify(smsService).send("+22625300000", "sms.activation.hospital.byEmail");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"QUEUED", "FAILED"})
    @org.junit.jupiter.api.DisplayName("QA r117: welcome path, SMS accepted: the copies say sent, once, whatever became of the mail")
    void r117_welcomePath_smsAccepted_saysSent(String mailOutcome) {
        welcomeCoveredInvitation();
        welcomeMailRecorded(mailOutcome);
        when(smsService.deliversRealSms()).thenReturn(true);
        when(smsService.sendTracked(anyString(), anyString()))
            .thenReturn(new SmsService.SmsSendReceipt("test", null));

        service.sendNotifications(assignment.getId(), true);

        verify(smsService, times(1)).send("+22699999999", "sms.activation.registrar");
        verify(smsService, times(1)).send("+22625300000", "sms.activation.hospital");
    }

    /**
     * QA r117 (H1): the REAL order of a registration's two after-commit steps, on a real transaction
     * manager. The welcome mail's step is a {@code TransactionCallbacks.afterCommit}; the invitation's
     * SMS step is the real {@code AssignmentCreatedEventListener}, dispatched by Spring's own
     * transactional-event machinery, which runs AFTER_COMMIT listeners once every afterCommit()
     * callback has returned, although the event is published first. The mail's result is written to
     * a ledger table in its own committed transaction, as ActivationDeliveryLedger.record does, and
     * the SMS step reads it from another connection: an uncommitted or later row would not be seen.
     */
    @org.junit.jupiter.params.ParameterizedTest(name = "SMS accepted={0}, welcome mail recorded as {1}: copies end in «{2}»")
    @org.junit.jupiter.params.provider.CsvSource(value = {
        "true,  QUEUED, ''",
        "false, QUEUED, .byEmail",
        "false, FAILED, .notSent",
    })
    void r117_welcomePath_realAfterCommitOrder_theCopiesGoOnceWithTheMailsRecordedResult(
            boolean smsAccepted, String mailOutcome, String suffix) {
        EmbeddedDatabase database = activationDatabase();
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        try {
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("create table delivery_ledger (assignment_id uuid, channel varchar(16), outcome varchar(16))");
            var manager = new DataSourceTransactionManager(database);
            var ownTransaction = new TransactionTemplate(manager);
            ownTransaction.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);

            // The ledger keeps its real contract: record commits on its own, latestFor reads what is committed.
            var ledger = ledger();
            org.mockito.Mockito.doAnswer(call -> {
                ownTransaction.executeWithoutResult(own -> jdbc.update(
                    "insert into delivery_ledger values (?, ?, ?)", call.getArgument(0), call.getArgument(3),
                    com.example.hms.service.activation.ActivationDeliveryLedger
                        .map(call.getArgument(4), call.getArgument(5)).outcome()));
                return null;
            }).when(ledger).record(any(), any(), any(), any(), any(), any(), any());
            when(ledger.latestFor(any())).thenAnswer(call -> {
                java.util.Map<UUID, List<com.example.hms.payload.dto.ActivationDeliveryStateDTO>> rows =
                    new java.util.HashMap<>();
                jdbc.query("select assignment_id, channel, outcome from delivery_ledger", row -> {
                    rows.computeIfAbsent(row.getObject(1, UUID.class), id -> new java.util.ArrayList<>())
                        .add(com.example.hms.payload.dto.ActivationDeliveryStateDTO.builder()
                            .channel(row.getString(2)).outcome(row.getString(3)).build());
                });
                return rows;
            });

            welcomeCoveredInvitation();
            if (smsAccepted) {
                when(smsService.deliversRealSms()).thenReturn(true);
                when(smsService.sendTracked(anyString(), anyString()))
                    .thenReturn(new SmsService.SmsSendReceipt("test", null));
            } else {
                doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
                    .when(smsService).sendTracked(eq("+22670123456"), anyString());
            }
            UUID id = assignment.getId();
            var notifications = transactionalService(manager);
            context.registerBean(org.springframework.transaction.event.TransactionalEventListenerFactory.class);
            context.registerBean(com.example.hms.event.AssignmentCreatedEventListener.class,
                () -> new com.example.hms.event.AssignmentCreatedEventListener(notifications));
            context.refresh();
            List<String> steps = new java.util.ArrayList<>();
            org.mockito.Mockito.doAnswer(call -> {
                steps.add("copy");
                return null;
            }).when(smsService).send(anyString(), anyString());

            new TransactionTemplate(manager).executeWithoutResult(registration -> {
                // As in a registration: the invitation's event is published first (the role is
                // assigned), the welcome mail's callback is registered afterwards.
                context.publishEvent(new com.example.hms.event.AssignmentCreatedEvent(id, true));
                com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
                    steps.add("welcome mail");
                    ledger.record(id, null, null,
                        com.example.hms.payload.dto.NotificationDeliveryStatusDTO.CHANNEL_EMAIL,
                        mailOutcome, null, "a***@hospital.bf");
                });
                steps.add("commit");
                // Nothing leaves before the commit.
                verify(smsService, never()).sendTracked(anyString(), anyString());
                verify(smsService, never()).send(anyString(), anyString());
            });

            assertThat(steps).containsExactly("commit", "welcome mail", "copy", "copy");
            verify(smsService, times(1)).sendTracked(eq("+22670123456"), anyString());
            verify(smsService, times(1)).send("+22699999999", "sms.activation.registrar" + suffix);
            verify(smsService, times(1)).send("+22625300000", "sms.activation.hospital" + suffix);
            verify(smsService, times(2)).send(anyString(), anyString());
        } finally {
            context.close();
            database.shutdown();
        }
    }

    @Test
    void qaD1840_aPlatformWideAssignmentIsWordedAsSuchNeverAsTheScopeCode() {
        // A super-admin's assignment has no hospital: the mail and both SMS name
        // the platform, and no message is composed with the scope code GLOBAL.
        assignment.setHospital(null);
        assignee.setPhoneNumber("+22670123456");
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setPhoneNumber("+22699999999");
        assignment.setRegisteredBy(registrar);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));

        service.sendNotifications(assignment.getId());

        // The mocked bundle answers each lookup with its key (the default).
        verify(smsService).sendTracked("+22670123456", "sms.activation.staff.platform");
        verify(smsService).send("+22699999999", "sms.activation.registrar.platform");
        verify(emailService).sendRoleAssignmentConfirmationEmail(eq("jdoe@hospital.com"), anyString(), anyString(),
            org.mockito.ArgumentMatchers.isNull(), anyString(), anyString(), any(),
            org.mockito.ArgumentMatchers.anyBoolean());
        org.mockito.ArgumentCaptor<Object[]> args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(messageSource, org.mockito.Mockito.atLeastOnce()).getMessage(anyString(), args.capture(), any(), any());
        assertThat(args.getAllValues()).filteredOn(java.util.Objects::nonNull)
            .flatExtracting(java.util.Arrays::asList).doesNotContain("GLOBAL");
    }

    @Test
    void qaD1842_aRecipientRefusedByTheAllowlistIsNotReportedAsATransportFailure() {
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        doThrow(new com.example.hms.service.integration.SmsRecipientNotAllowedException())
            .when(smsService).sendTracked(eq("+22670123456"), anyString());

        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            assertThat(com.example.hms.utility.ActivationDeliveryTracker.close())
                .filteredOn(r -> "SMS".equals(r.getChannel()) && "ACTIVATION".equals(r.getPurpose()))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.getOutcome()).isEqualTo("RECIPIENT_NOT_ALLOWED");
                    assertThat(r.getDetail()).contains("allowlist").doesNotContain("transport error");
                    assertThat(r.getTarget()).isEqualTo("+226*****56");
                });
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    // ---- Tenant isolation: GET /assignments listing ----

    @Test
    void getAllAssignments_scopedAdminNeverGetsTheUnfilteredListing() {
        UUID ownHospital = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(ownHospital);
        when(assignmentRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
                any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of()));

        // Caller probes another hospital explicitly — the scope must win.
        com.example.hms.payload.dto.assignment.AssignmentSearchCriteria criteria =
            com.example.hms.payload.dto.assignment.AssignmentSearchCriteria.builder()
                .hospitalId(UUID.randomUUID().toString())
                .build();

        service.getAllAssignments(org.springframework.data.domain.PageRequest.of(0, 10), criteria);

        // Filtered (Specification) path taken; the unscoped findAll(pageable) never runs.
        verify(assignmentRepository).findAll(
            org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
            any(org.springframework.data.domain.Pageable.class));
        verify(assignmentRepository, never()).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void getAllAssignments_scopedAdminWithNoFiltersIsStillScoped() {
        UUID ownHospital = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(ownHospital);
        when(assignmentRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
                any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of()));

        service.getAllAssignments(org.springframework.data.domain.PageRequest.of(0, 10));

        verify(assignmentRepository, never()).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void getAllAssignments_superAdminWithoutFiltersGetsTheFullListing() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null); // super-admin
        when(assignmentRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of()));

        service.getAllAssignments(org.springframework.data.domain.PageRequest.of(0, 10), null);

        verify(assignmentRepository).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    // -- Assignments are soft-deleted (V175): clinical history keeps its assignment --

    @Test
    void removingAUsersAssignmentsDeactivatesThemAndDeletesNothing() {
        UserRoleHospitalAssignment active = UserRoleHospitalAssignment.builder().active(true).build();
        active.setId(UUID.randomUUID());
        UserRoleHospitalAssignment retiredEarlier = UserRoleHospitalAssignment.builder().active(false).build();
        retiredEarlier.setId(UUID.randomUUID());
        when(assignmentRepository.findByUserId(assignee.getId()))
            .thenReturn(java.util.List.of(active, retiredEarlier));

        service.deleteAllAssignmentsForUser(assignee.getId());

        assertThat(active.getActive()).isFalse();
        assertThat(retiredEarlier.getActive()).isFalse();
        verify(assignmentRepository).saveAll(java.util.List.of(active));
        verify(assignmentRepository, never()).deleteAll(any());
        verify(assignmentRepository, never()).deleteById(any());
    }

    @Test
    void aRetiredAssignmentCannotBeSwitchedBackOnWithItsOldCode() {
        // A pending invitation (never active, code still valid) for a user who
        // is then removed: the invitee's code used to re-enable the
        // assignment and the account through the public code-entry endpoint.
        assignment.setActive(false);
        assignee.setActive(false);
        assignee.setForcePasswordChange(true);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(java.util.List.of(assignment));
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));

        service.deleteAllAssignmentsForUser(assignee.getId());

        assertThat(assignment.getConfirmationCode()).isNull();
        verify(assignmentRepository).saveAll(java.util.List.of(assignment));
        assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, VALID_PIN))
            .isInstanceOf(BusinessException.class);
        assertThat(assignment.getActive()).isFalse();
        assertThat(assignee.isActive()).isFalse();
        verify(userRepository, never()).save(any());
    }

    @Test
    void deactivatingAPendingInvitationRevokesItsCode() {
        UUID id = assignment.getId();
        assignment.setActive(false);
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));

        service.deactivateAssignment(id);

        assertThat(assignment.getConfirmationCode()).isNull();
        verify(assignmentRepository).save(assignment);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r111 P3-01 (review): retiring an assignment hands its staff record's future work over")
    void retiringAnAssignmentHandsItsStaffWorkOver() {
        com.example.hms.service.StaffDeactivationEffects effects = mock(com.example.hms.service.StaffDeactivationEffects.class);
        service.setDeactivationEffects(effects);
        UUID id = assignment.getId();
        assignment.setActive(true);
        com.example.hms.model.Staff linked = new com.example.hms.model.Staff();
        linked.setId(UUID.randomUUID());
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(staffRepository.findByAssignment_Id(id)).thenReturn(java.util.List.of(linked));

        service.deactivateAssignment(id);

        verify(effects).applyToNoLongerActive(java.util.List.of(linked));
    }

    /** A provider admin of {@code hospital}: the general scope covers nothing, the provider staff scope the facility. */
    private void signedInAsProviderAdminHere() {
        // Lenient: the provider staff paths must never read the general scope.
        lenient().when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of()));
        lenient().when(accountAccess.providerStaffScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(hospital.getId())));
    }

    @Test
    void providerStaffDeactivationChecksEveryRowBeforeChangingAny() {
        signedInAsProviderAdminHere();
        UUID id = assignment.getId();
        UUID outOfScope = UUID.randomUUID();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.findById(outOfScope)).thenReturn(Optional.empty());

        List<UUID> oneOutOfScope = List.of(id, outOfScope);
        assertThatThrownBy(() -> service.deactivateProviderStaffAssignments(oneOutOfScope))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());

        service.deactivateProviderStaffAssignments(List.of(id));
        assertThat(assignment.getActive()).isFalse();
        assertThat(assignment.getConfirmationCode()).isNull();
        verify(assignmentRepository).saveAll(List.of(assignment));
        verify(accountAccess, never()).assignmentScope();
    }

    @Test
    void providerStaffCodeReissueReadsTheProviderScopeOnceAndIssuesANewCode() {
        signedInAsProviderAdminHere();
        UUID id = assignment.getId();
        assignment.setActive(false);
        assignment.setConfirmationCode(null);
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(assignment)).thenReturn(assignment);

        service.regenerateProviderStaffAssignmentCodes(List.of(id, id), false);

        assertThat(assignment.getConfirmationCode()).isNotBlank();
        assertThat(assignment.getActive()).isFalse();
        verify(accountAccess, times(1)).providerStaffScope();
        verify(accountAccess, never()).assignmentScope();
        verify(assignmentRepository, times(1)).save(assignment);
    }

    @Test
    @SuppressWarnings("deprecation") // deleteAssignment is deprecated, and still reachable: it must refuse too
    void aProviderAdminGetsNotFoundFromEveryGeneralAssignmentPathAtItsOwnFacility() {
        signedInAsProviderAdminHere();
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));

        assertThatThrownBy(() -> service.getAssignmentById(id)).isInstanceOf(ResourceNotFoundException.class);
        UserRoleHospitalAssignmentRequestDTO change = new UserRoleHospitalAssignmentRequestDTO();
        assertThatThrownBy(() -> service.updateAssignment(id, change))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.deleteAssignment(id)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.deactivateAssignment(id)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.regenerateAssignmentCode(id, false))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.resendNotifications(id)).isInstanceOf(ResourceNotFoundException.class);
        verify(assignmentRepository, never()).save(any());
        verify(assignmentRepository, never()).deleteById(any());
        verify(assignmentRepository, never()).delete(any(UserRoleHospitalAssignment.class));
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));
        when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
        service.retireAssignmentsForUserWithinCallerScope(assignee.getId());
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
        // ...while the provider staff page's own path still reaches the row.
        service.deactivateProviderStaffAssignments(List.of(id));
        assertThat(assignment.getActive()).isFalse();
    }

    @Test
    void reassigningARetiredRoleSaysToReactivateIt() {
        UserRoleHospitalAssignment retired = UserRoleHospitalAssignment.builder().active(false).build();
        retired.setId(UUID.randomUUID());
        when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
        when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
        when(hospitalRepository.findById(hospital.getId())).thenReturn(Optional.of(hospital));
        when(assignmentRepository.existsByUserIdAndHospitalIdAndRoleId(assignee.getId(), hospital.getId(), role.getId()))
            .thenReturn(true);
        when(assignmentRepository.findByUserIdAndHospitalIdAndRoleId(assignee.getId(), hospital.getId(), role.getId()))
            .thenReturn(Optional.of(retired));
        com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
            new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
        dto.setUserId(assignee.getId());
        dto.setRoleId(role.getId());
        dto.setHospitalId(hospital.getId());
        dto.setActive(false);

        assertThatThrownBy(() -> service.assignRole(dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("Reactivate that assignment");
    }

    /**
     * QA D772 replay: SUPER_ADMIN POSTs /assignments twice with the same
     * {userId, hospitalId, roleName: ROLE_NURSE, active: true} and
     * Accept-Language: fr. The 409 resolved its message in the JVM default
     * locale (Locale.getDefault()), so it read in English.
     */
    @Test
    void qaD772_duplicateAssignmentConflictSpeaksTheRequestLanguage() {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            UserRoleHospitalAssignment existing = UserRoleHospitalAssignment.builder().active(true).build();
            existing.setId(UUID.randomUUID());
            when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
            when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
            when(hospitalRepository.findById(hospital.getId())).thenReturn(Optional.of(hospital));
            when(assignmentRepository.existsByUserIdAndHospitalIdAndRoleId(assignee.getId(), hospital.getId(), role.getId()))
                .thenReturn(true);
            org.mockito.Mockito.lenient().when(assignmentRepository.findByUserIdAndHospitalIdAndRoleId(assignee.getId(), hospital.getId(), role.getId()))
                .thenReturn(Optional.of(existing));
            when(messageSource.getMessage(eq("assignment.conflict"), any(), anyString(), eq(java.util.Locale.FRENCH)))
                .thenReturn("Rôle déjà affecté à cet utilisateur pour cet hôpital.");
            com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
                new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
            dto.setUserId(assignee.getId());
            dto.setRoleId(role.getId());
            dto.setHospitalId(hospital.getId());
            dto.setActive(true);

            assertThatThrownBy(() -> service.assignRole(dto))
                .isInstanceOf(com.example.hms.exception.ConflictException.class)
                .hasMessage("Rôle déjà affecté à cet utilisateur pour cet hôpital.");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    /**
     * QA D626/D664 replay: HOSPITAL_ADMIN_A POSTs /assignments
     * {userId: NURSE2_A, hospitalId: A, roleName: 'ROLE_PATIENT'}; the grant
     * check lets a hospital admin grant non-admin roles, so the row used to be
     * saved (200, a pending patient assignment). Now the same 400 as admin-register.
     */
    @Test
    void qaD664_postAssignmentsWithRolePatient_isRefusedAndSavesNothing() {
        Role patient = new Role();
        patient.setId(UUID.randomUUID());
        patient.setName("ROLE_PATIENT");
        patient.setCode("ROLE_PATIENT");
        when(roleRepository.findByNameIgnoreCase("ROLE_PATIENT")).thenReturn(Optional.of(patient));
        com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
            new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
        dto.setUserId(assignee.getId());
        dto.setHospitalId(hospital.getId());
        dto.setRoleName("ROLE_PATIENT");

        assertThatThrownBy(() -> service.assignRole(dto))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("Register the patient from the patient form");
        verify(assignmentRepository, never()).save(any());
    }

    /** QA D664, the update sibling: PUT /assignments/{id} turning a nurse row into a patient row. */
    @Test
    void qaD664_putAssignmentChangingTheRoleToPatient_isRefused() {
        Role patient = new Role();
        patient.setId(UUID.randomUUID());
        patient.setName("ROLE_PATIENT");
        patient.setCode("ROLE_PATIENT");
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(roleRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        org.mockito.Mockito.lenient().when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
            new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
        dto.setRoleId(patient.getId());

        assertThatThrownBy(() -> service.updateAssignment(assignment.getId(), dto))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("Register the patient from the patient form");
        verify(assignmentRepository, never()).save(any());
    }

    /** QA D521: hospital admin A asks for a role it may not grant; the FAILURE row reaches A's audit log. */
    @Test
    void d521_aRefusedGrantIsAnchoredAtTheActingHospital() {
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .activeHospitalId(hospital.getId())
                .permittedHospitalIds(java.util.Set.of(hospital.getId()))
                .build());
        try {
            org.mockito.Mockito.lenient().when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
            when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
            org.mockito.Mockito.lenient().when(hospitalRepository.findById(hospital.getId())).thenReturn(Optional.of(hospital));
            when(accountAccess.requireMayGrant(any()))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("no"));
            com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
                new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
            dto.setUserId(assignee.getId());
            dto.setRoleId(role.getId());
            dto.setHospitalId(hospital.getId());

            assertThatThrownBy(() -> service.assignRole(dto))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.ROLE_ASSIGNED);
            assertThat(audit.getValue().getHospitalId()).isEqualTo(hospital.getId());
        } finally {
            com.example.hms.security.context.HospitalContextHolder.clear();
        }
    }

    /**
     * QA D773 replay: HOSPITAL_ADMIN_A grants a role; the ROLE_ASSIGNED row used
     * to carry the GRANTED role as roleName, which is the actor's role column,
     * so the audit page read "Millogo, Patient(e)". The emitter no longer names
     * a role: the audit service files it under the registrar's own role, and
     * the granted role travels in the details.
     */
    @Test
    void qaD773_roleAssignedAuditNeverStoresTheGrantedRoleAsTheActorRole() {
        Role patient = new Role();
        patient.setId(UUID.randomUUID());
        patient.setName("ROLE_PATIENT");
        patient.setCode("ROLE_PATIENT");
        assignment.setRole(patient);
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setUsername("admin-a");
        assignment.setRegisteredBy(registrar);

        org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "recordAssignmentAudit", assignment);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        com.example.hms.payload.dto.AuditEventRequestDTO row = audit.getValue();
        assertThat(row.getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.ROLE_ASSIGNED);
        assertThat(row.getUserId()).isEqualTo(registrar.getId());
        assertThat(row.getRoleName()).isNull();
        assertThat(row.getHospitalId()).isEqualTo(hospital.getId());
        assertThat(row.getDetails().toString()).contains("assignedRole").contains("ROLE_PATIENT");
    }

    /** QA D773 sibling: ASSIGNMENT_CONFIRMED by an administrator is filed under the actor's role too. */
    @Test
    void qaD773_assignmentConfirmedAuditNeverStoresTheConfirmedRoleAsTheActorRole() {
        User admin = new User();
        admin.setId(UUID.randomUUID());
        admin.setUsername("admin-a");

        org.springframework.test.util.ReflectionTestUtils.invokeMethod(
            service, "recordAssignmentConfirmationAudit", assignment, admin);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getRoleName()).isNull();
        assertThat(audit.getValue().getUserId()).isEqualTo(admin.getId());
    }

    /**
     * QA D671 replay: HOSPITAL_ADMIN_A, Accept-Language fr, POSTs
     * /api/assignments/bulk-import with a row granting ROLE_SUPER_ADMIN. The
     * grant check refuses it with its internal "Access denied", which used to
     * be copied verbatim into results[0].message; the row now says it in the
     * request's language.
     */
    @Test
    void qaD671_bulkImportRowTheCallerMayNotGrantIsRefusedInTheRequestLanguage() {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            org.mockito.Mockito.lenient().when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
            org.mockito.Mockito.lenient().when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
            org.mockito.Mockito.lenient().when(hospitalRepository.findById(hospital.getId())).thenReturn(Optional.of(hospital));
            when(accountAccess.requireMayGrant(any()))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("Access denied"));
            when(messageSource.getMessage(eq("error.access.denied"), any(), anyString(), eq(java.util.Locale.FRENCH)))
                .thenReturn("Accès refusé");
            String csv = "user_id,role_id,hospital_id\n"
                + assignee.getId() + "," + role.getId() + "," + hospital.getId() + "\n";

            com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportResponseDTO result =
                service.bulkImportAssignments(com.example.hms.payload.dto.assignment.UserRoleAssignmentBulkImportRequestDTO.builder()
                    .csvContent(csv).delimiter(",").skipConflicts(true).build());

            assertThat(result.getFailed()).isEqualTo(1);
            assertThat(result.getResults().get(0).getMessage()).isEqualTo("Accès refusé");
            verify(assignmentRepository, never()).save(any());
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void anAssignmentAnEncounterWasRecordedUnderCannotBeHardDeleted() {
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(staffRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(encounterRepository.existsByAssignment_Id(id)).thenReturn(true);

        assertThatThrownBy(() -> service.deleteAssignment(id))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("encounters were recorded under it");
        verify(assignmentRepository, never()).deleteById(any());
    }

    @Test
    void anAssignmentADepartmentStillNamesIsRefusedInWordsNotAtTheForeignKey() {
        // QA round 14: the department's fk_department_assignment came back as a 500.
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(assignmentReferences.referencingEntities(id))
            .thenReturn(java.util.List.of("Department", "DepartmentTranslation"));

        assertThatThrownBy(() -> service.deleteAssignment(id))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("still used by departments, department translations");
        verify(assignmentRepository, never()).deleteById(any());
    }

    @Test
    void aKeyThePreCheckCannotSeeIsStillRefusedAsAConflict() {
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        doThrow(new org.springframework.dao.DataIntegrityViolationException("fk"))
            .when(assignmentRepository).flush();

        assertThatThrownBy(() -> service.deleteAssignment(id))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("still used by other records");
        verify(userRepository, never()).save(any());
    }

    @Test
    void anUnreferencedAssignmentIsStillHardDeleted() {
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(staffRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(encounterRepository.existsByAssignment_Id(id)).thenReturn(false);

        service.deleteAssignment(id);

        verify(assignmentRepository).deleteById(id);
    }

    @Test
    void deletingTheLastAssignmentOfARoleDropsItsUserLevelLink() {
        // QA D132: deleting the stray patient assignment left the user_roles
        // link behind, which then counted as a global role at sign-in.
        UUID id = assignment.getId();
        assignee.addRole(role);
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(staffRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(encounterRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(assignmentRepository.findAllByUserId(assignee.getId())).thenReturn(java.util.List.of(assignment));

        service.deleteAssignment(id);

        assertThat(assignee.getUserRoles()).isEmpty();
        verify(userRepository).save(assignee);
    }

    @Test
    void deletingOneOfTwoAssignmentsOfARoleKeepsItsUserLevelLink() {
        UUID id = assignment.getId();
        assignee.addRole(role);
        UserRoleHospitalAssignment sibling = new UserRoleHospitalAssignment();
        sibling.setId(UUID.randomUUID());
        sibling.setUser(assignee);
        sibling.setRole(role);
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(staffRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(encounterRepository.existsByAssignment_Id(id)).thenReturn(false);
        when(assignmentRepository.findAllByUserId(assignee.getId())).thenReturn(java.util.List.of(assignment, sibling));

        service.deleteAssignment(id);

        assertThat(assignee.getUserRoles()).hasSize(1);
        verify(userRepository, never()).save(assignee);
    }

    @Test
    void anActivePatientAssignmentIsRefusedWithATranslatedKey() {
        // QA D194: the refusal was an English sentence.
        com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO dto =
            new com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(Boolean.TRUE);

        assertThatThrownBy(() -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                service, "enforceRoleScopeConstraints", dto, "ROLE_PATIENT", false))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting(e -> ((com.example.hms.exception.BusinessException) e).getMessageKey())
            .isEqualTo("assignment.patient.mustStartInactive");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("D21: a restored invitee's unconfirmed invitations get fresh codes, mailed; confirmed rows are left alone")
    void reissuesOnlyTheUnconfirmedInvitations() {
        assignment.setActive(false);
        assignment.setConfirmationCode(null); // revoked by the delete
        assignment.setConfirmationVerifiedAt(null);
        assignment.setConfirmationSentAt(java.time.LocalDateTime.now().minusDays(1));
        UserRoleHospitalAssignment linkOnly = new UserRoleHospitalAssignment();
        linkOnly.setId(UUID.randomUUID());
        linkOnly.setUser(assignee);
        linkOnly.setHospital(hospital);
        linkOnly.setConfirmationSentAt(null); // a patient row activated by the e-mail link
        UserRoleHospitalAssignment confirmed = new UserRoleHospitalAssignment();
        confirmed.setId(UUID.randomUUID());
        confirmed.setUser(assignee);
        confirmed.setHospital(hospital);
        confirmed.setConfirmationVerifiedAt(java.time.LocalDateTime.now().minusDays(5));
        confirmed.setConfirmationCode(null);
        when(assignmentRepository.findByUserId(assignee.getId()))
            .thenReturn(java.util.List.of(assignment, linkOnly, confirmed));
        when(assignmentRepository.save(org.mockito.ArgumentMatchers.any(UserRoleHospitalAssignment.class)))
            .thenAnswer(inv -> inv.getArgument(0));

        int reissued = service.reissuePendingInvitationsForRestoredUser(assignee.getId());

        org.assertj.core.api.Assertions.assertThat(reissued).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(assignment.getConfirmationCode()).isNotBlank();
        org.assertj.core.api.Assertions.assertThat(assignment.getActive()).isFalse();
        org.assertj.core.api.Assertions.assertThat(confirmed.getConfirmationCode()).isNull();
        org.assertj.core.api.Assertions.assertThat(linkOnly.getConfirmationCode()).isNull();
        verify(eventPublisher)
            .publishEvent(org.mockito.ArgumentMatchers.any(com.example.hms.event.AssignmentCreatedEvent.class));
    }

    // -----------------------------------------------------------------------
    // QA D902: never your own assignment, never the last live super-admin's
    // -----------------------------------------------------------------------

    /** The fixture row, turned into the platform's global super-admin assignment. */
    private void makeItTheSuperAdminRow() {
        Role superAdmin = new Role();
        superAdmin.setId(UUID.randomUUID());
        superAdmin.setName("SUPER_ADMIN");
        superAdmin.setCode("ROLE_SUPER_ADMIN");
        assignment.setRole(superAdmin);
        assignment.setHospital(null);
        assignment.setActive(true);
        org.mockito.Mockito.lenient().when(assignmentRepository.findById(assignment.getId()))
            .thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
    }

    @Test
    void qaD902_switchingOffTheLastSuperAdminRowThroughPutIsRefused() {
        makeItTheSuperAdminRow();
        when(assignmentRepository.findLiveAssignmentsWithRoleCodes(any())).thenReturn(List.of(assignment));
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(false);

        assertThatThrownBy(() -> service.updateAssignment(assignment.getId(), dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("no active super administrator");
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).save(any());
        // #968 review: the one lock every removal takes comes before the count.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(roleRepository, assignmentRepository);
        order.verify(roleRepository).lockRolesWithCodes(Set.of("ROLE_SUPER_ADMIN", "SUPER_ADMIN"));
        order.verify(assignmentRepository).findLiveAssignmentsWithRoleCodes(any());
    }

    @Test
    void qaD902_aScopedRetireCountsTheRowsBeforeSwitchingThemOff() {
        // #968 review: the check ran on the rows after retire() had switched
        // them off, so none read as a live super-admin and it never refused.
        makeItTheSuperAdminRow();
        UserAccountAccess.AssignmentScope scope = mock(UserAccountAccess.AssignmentScope.class);
        when(scope.everywhere()).thenReturn(false);
        when(scope.shields(any(), any())).thenReturn(false);
        when(scope.mayChange(any())).thenReturn(true);
        when(accountAccess.assignmentScope()).thenReturn(scope);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));
        when(userRepository.findById(assignee.getId())).thenReturn(Optional.of(assignee));
        when(assignmentRepository.findLiveAssignmentsWithRoleCodes(any())).thenReturn(List.of(assignment));

        UUID assigneeId = assignee.getId();
        assertThatThrownBy(() -> service.retireAssignmentsForUserWithinCallerScope(assigneeId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("no active super administrator");
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
    }

    @Test
    void qaD902_reRolingYourOwnRowThroughPutIsRefused() {
        makeItTheSuperAdminRow();
        when(accountAccess.isSelf(assignee)).thenReturn(true);
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(false);

        assertThatThrownBy(() -> service.updateAssignment(assignment.getId(), dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own assignment");
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void qaD902_anEditThatKeepsTheGrantIsNotCheckedAtAll() {
        makeItTheSuperAdminRow();
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(true);

        service.updateAssignment(assignment.getId(), dto);

        verify(assignmentRepository, never()).findLiveAssignmentsWithRoleCodes(any());
    }

    @Test
    void qaD902_anotherLiveSuperAdminLetsTheRowGo() {
        makeItTheSuperAdminRow();
        UserRoleHospitalAssignment other = new UserRoleHospitalAssignment();
        other.setId(UUID.randomUUID());
        when(assignmentRepository.findLiveAssignmentsWithRoleCodes(any())).thenReturn(List.of(assignment, other));

        service.deactivateAssignment(assignment.getId());

        assertThat(assignment.getActive()).isFalse();
    }

    @Test
    void qaD902_theBulkProviderDeactivationRefusesTheCallersOwnRowBeforeChangingAny() {
        signedInAsProviderAdminHere();
        UUID id = assignment.getId();
        when(assignmentRepository.findById(id)).thenReturn(Optional.of(assignment));
        when(accountAccess.isSelf(assignee)).thenReturn(true);

        assertThatThrownBy(() -> service.deactivateProviderStaffAssignments(List.of(id)))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(assignmentRepository, never()).saveAll(any());
    }

    // -----------------------------------------------------------------------
    // QA D907: deactivating a staff record ends the access it stood for there
    // -----------------------------------------------------------------------

    private UserRoleHospitalAssignment rowFor(String roleCode, Hospital at, boolean active, String code) {
        Role r = new Role();
        r.setId(UUID.randomUUID());
        r.setCode(roleCode);
        r.setName(roleCode);
        UserRoleHospitalAssignment row = new UserRoleHospitalAssignment();
        row.setId(UUID.randomUUID());
        row.setUser(assignee);
        row.setRole(r);
        row.setHospital(at);
        row.setActive(active);
        row.setConfirmationCode(code);
        return row;
    }

    @Test
    void qaD907_theStaffRolesAtThatHospitalGoOffAndTheAccountStaysOn() {
        assignee.setActive(true);
        assignment.setActive(true);
        assignment.setConfirmationCode(null);
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        elsewhere.setName("Other Hospital");
        UserRoleHospitalAssignment pendingHere = rowFor("ROLE_LAB_TECHNICIAN", hospital, false, "654321");
        UserRoleHospitalAssignment patientHere = rowFor("ROLE_PATIENT", hospital, true, null);
        UserRoleHospitalAssignment doctorElsewhere = rowFor("ROLE_DOCTOR", elsewhere, true, null);
        when(assignmentRepository.findByUserId(assignee.getId()))
            .thenReturn(List.of(assignment, pendingHere, patientHere, doctorElsewhere));
        User admin = new User();
        admin.setId(UUID.randomUUID());
        admin.setFirstName("Ada");
        admin.setLastName("Admin");
        when(accountAccess.currentUserId()).thenReturn(Optional.of(admin.getId()));
        when(userRepository.findById(admin.getId())).thenReturn(Optional.of(admin));

        int retired = service.retireStaffAccessAtHospital(assignee.getId(), hospital.getId(), assignment.getId());

        assertThat(retired).isEqualTo(2);
        assertThat(assignment.getActive()).isFalse();
        assertThat(pendingHere.getActive()).isFalse();
        assertThat(pendingHere.getConfirmationCode()).as("its code can no longer switch it on").isNull();
        assertThat(patientHere.getActive()).as("their own care is not a job").isTrue();
        assertThat(doctorElsewhere.getActive()).as("a role at another hospital is not touched").isTrue();
        assertThat(assignee.isActive()).as("the account stays on").isTrue();
        verify(assignmentRepository).saveAll(List.of(assignment, pendingHere));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<com.example.hms.payload.dto.AuditEventRequestDTO>> audit =
            org.mockito.ArgumentCaptor.forClass(List.class);
        verify(auditEventLogService).logEvents(audit.capture());
        List<com.example.hms.payload.dto.AuditEventRequestDTO> rows = audit.getValue();
        assertThat(rows).hasSize(2)
            .extracting(com.example.hms.payload.dto.AuditEventRequestDTO::getEventType)
            .containsOnly(com.example.hms.enums.AuditEventType.ROLE_REVOKED);
        assertThat(rows.get(0).getEventDescription())
            .isEqualTo("Revoked role 'ROLE_NURSE' from {subject-user}: staff record deactivated");
        assertThat(rows.get(0).getSubjectUserId()).isEqualTo(assignee.getId());
        assertThat(rows.get(0).getUserId()).isEqualTo(admin.getId());
        assertThat(rows.get(0).getHospitalId()).isEqualTo(hospital.getId());
    }

    @Test
    void qaD907_nobodyCutsTheirOwnAccess() {
        assignment.setActive(true);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(assignee.getId()));
        UUID userId = assignee.getId();
        UUID hospitalId = hospital.getId();
        UUID assignmentId = assignment.getId();

        assertThatThrownBy(() -> service.retireStaffAccessAtHospital(userId, hospitalId, assignmentId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own assignment");
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
        verify(auditEventLogService, never()).logEvents(any());
    }

    @Test
    void qaD907_anAdministratorRoleOutOfReachRefusesTheWholeDeactivation() {
        assignment.setActive(true);
        UserRoleHospitalAssignment adminHere = rowFor("ROLE_HOSPITAL_ADMIN", hospital, true, null);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment, adminHere));
        UserAccountAccess.AssignmentScope scope = mock(UserAccountAccess.AssignmentScope.class);
        when(scope.everywhere()).thenReturn(false);
        when(scope.shields(any(), any())).thenReturn(false);
        when(scope.mayChange(assignment)).thenReturn(true);
        when(scope.mayChange(adminHere)).thenReturn(false);
        when(scope.hospitalIds()).thenReturn(Set.of(hospital.getId()));
        when(accountAccess.assignmentScope()).thenReturn(scope);
        UUID userId = assignee.getId();
        UUID hospitalId = hospital.getId();
        UUID assignmentId = assignment.getId();

        assertThatThrownBy(() -> service.retireStaffAccessAtHospital(userId, hospitalId, assignmentId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("super administrator must end that access");
        assertThat(assignment.getActive()).isTrue();
        assertThat(adminHere.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
    }

    @Test
    void qaD907_aHospitalAdminSwitchesOffANurseAtTheHospitalTheyAdminister() {
        assignment.setActive(true);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(hospital.getId())));

        assertThat(service.retireStaffAccessAtHospital(assignee.getId(), hospital.getId(), assignment.getId()))
            .isEqualTo(1);
        assertThat(assignment.getActive()).isFalse();
    }

    @Test
    void qaD907_aRoleHeldThereIsNotAdministeringThatHospital() {
        // #968 review: an administrator of A who is a nurse at B could switch
        // off B's staff, whose record they can see.
        assignment.setActive(true);
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(UUID.randomUUID())));
        UUID userId = assignee.getId();
        UUID hospitalId = hospital.getId();
        UUID assignmentId = assignment.getId();

        assertThatThrownBy(() -> service.retireStaffAccessAtHospital(userId, hospitalId, assignmentId))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
    }

    @Test
    void qaD907_theLastSuperAdminKeepsTheirRole() {
        makeItTheSuperAdminRow();
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));
        when(assignmentRepository.findLiveAssignmentsWithRoleCodes(any())).thenReturn(List.of(assignment));
        UUID userId = assignee.getId();
        UUID hospitalId = hospital.getId();
        UUID assignmentId = assignment.getId();

        assertThatThrownBy(() -> service.retireStaffAccessAtHospital(userId, hospitalId, assignmentId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("no active super administrator");
        assertThat(assignment.getActive()).isTrue();
        verify(assignmentRepository, never()).saveAll(any());
    }

    @Test
    void qaD907_nothingLeftToSwitchOffChangesNothing() {
        assignment.setActive(false);
        assignment.setConfirmationCode(null);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));

        assertThat(service.retireStaffAccessAtHospital(assignee.getId(), hospital.getId(), assignment.getId()))
            .isZero();
        verify(assignmentRepository, never()).saveAll(any());
        verify(auditEventLogService, never()).logEvents(any());
    }

    @Test
    void qaD907_accessBackThroughTheCodeBringsTheStaffRecordBack() {
        assignee.setActive(true);
        assignment.setActive(false);
        com.example.hms.model.Staff retiredStaff = new com.example.hms.model.Staff();
        retiredStaff.setActive(false);
        retiredStaff.setAssignment(assignment);
        retiredStaff.setHospital(hospital);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(staffRepository.findByAssignment_Id(assignment.getId())).thenReturn(List.of(retiredStaff));

        service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(assignment.getActive()).isTrue();
        assertThat(retiredStaff.isActive()).isTrue();
        verify(staffRepository).saveAll(List.of(retiredStaff));
    }

    @Test
    void qaD907_aSuperAdminSwitchingTheRowBackOnBringsTheStaffRecordBack() {
        assignment.setActive(false);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        doAnswer(inv -> {
            UserRoleHospitalAssignment target = inv.getArgument(0);
            UserRoleHospitalAssignmentRequestDTO request = inv.getArgument(1);
            target.setActive(request.getActive());
            return null;
        }).when(mapper).updateEntity(any(), any(), any(), any());
        com.example.hms.model.Staff retiredStaff = new com.example.hms.model.Staff();
        retiredStaff.setActive(false);
        retiredStaff.setHospital(hospital);
        when(staffRepository.findByAssignment_Id(assignment.getId())).thenReturn(List.of(retiredStaff));
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(true);

        service.updateAssignment(assignment.getId(), dto);

        assertThat(retiredStaff.isActive()).isTrue();
    }

    @Test
    void qaD907_aRowMovedToAnotherHospitalNeverRevivesTheOldHospitalsStaffRecord() {
        // #968 review: a super-admin moved the row from A to B; B's admin
        // re-invited it, and the code switched A's deactivated record back on.
        Hospital previous = new Hospital();
        previous.setId(UUID.randomUUID());
        assignee.setActive(true);
        assignment.setActive(false);
        com.example.hms.model.Staff atPrevious = new com.example.hms.model.Staff();
        atPrevious.setActive(false);
        atPrevious.setHospital(previous);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(staffRepository.findByAssignment_Id(assignment.getId())).thenReturn(List.of(atPrevious));

        service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        assertThat(assignment.getActive()).isTrue();
        assertThat(atPrevious.isActive()).isFalse();
        verify(staffRepository, never()).saveAll(any());
    }

    @Test
    void qaD907_theRecordsOwnRowAtAnotherHospitalIsThatHospitalsBusiness() {
        // Pins isStaffAccessAt: the staff record's own row counts only when it
        // is platform-wide, never when it sits at another hospital.
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        UserRoleHospitalAssignment ownRowElsewhere = rowFor("ROLE_NURSE", elsewhere, true, null);
        assignment.setActive(true);
        assignment.setConfirmationCode(null);
        when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment, ownRowElsewhere));

        int retired = service.retireStaffAccessAtHospital(assignee.getId(), hospital.getId(), ownRowElsewhere.getId());

        assertThat(retired).isEqualTo(1);
        assertThat(assignment.getActive()).isFalse();
        assertThat(ownRowElsewhere.getActive()).isTrue();
        verify(assignmentRepository).saveAll(List.of(assignment));
    }

    @Test
    void qaD915_aHospitalAdminSwitchingARowOnIsToldWhyInTheirLanguage() {
        // QA D915: the refusal was a hard-coded English sentence in every language.
        assignment.setActive(false);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(true);
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        UUID id = assignment.getId();
        try {
            assertThatThrownBy(() -> service.updateAssignment(id, dto))
                .isInstanceOf(BusinessException.class)
                .hasMessageStartingWith("Seul un super administrateur peut activer directement une affectation.");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
        assertThat(assignment.getActive()).isFalse();
        verify(assignmentRepository, never()).save(any());
    }

    // -----------------------------------------------------------------------
    // QA r65 D2764 / D2772: the activation code handed over in person
    // -----------------------------------------------------------------------

    private User actAsRegistrar(boolean callerIsTheRegistrar) {
        User registrar = new User();
        registrar.setId(UUID.randomUUID());
        registrar.setUsername("registrar");
        assignment.setRegisteredBy(registrar);
        User caller = registrar;
        if (!callerIsTheRegistrar) {
            caller = new User();
            caller.setId(UUID.randomUUID());
            caller.setUsername("another-admin");
        }
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(accountAccess.currentUserId()).thenReturn(Optional.of(caller.getId()));
        org.mockito.Mockito.lenient().when(userRepository.findById(caller.getId())).thenReturn(Optional.of(caller));
        return registrar;
    }

    @Test
    void revealActivationCode_showsTheRegistrarTheCodeAndItsExpiry_andAuditsWithoutTheCode() {
        assignment.setActive(false);
        actAsRegistrar(true);
        LocalDateTime sentAt = LocalDateTime.now().minusHours(1);
        assignment.setConfirmationSentAt(sentAt);

        com.example.hms.payload.dto.AssignmentActivationCodeDTO shown =
            service.revealActivationCode(assignment.getId());

        assertThat(shown.confirmationCode()).isEqualTo(VALID_PIN);
        assertThat(shown.expiresAt()).isEqualTo(sentAt.plusHours(48));
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.DATA_ACCESS);
        assertThat(audit.getValue().getEventDescription()).isEqualTo("Activation code shown to the registrar");
        // The reveal is on the trail; the code is not.
        assertThat(String.valueOf(audit.getValue().getDetails())).doesNotContain(VALID_PIN);
        assertThat(audit.getValue().getEventDescription()).doesNotContain(VALID_PIN);
        // Showing the code changes nothing on the row.
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void revealActivationCode_isRefusedToAnyoneButTheRegistrar_evenAnAdminWhoMayChangeTheRow() {
        assignment.setActive(false);
        actAsRegistrar(false);
        assignment.setConfirmationSentAt(LocalDateTime.now());

        assertThatThrownBy(() -> service.revealActivationCode(assignment.getId()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageNotContaining(VALID_PIN);
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void revealActivationCode_answersARowOutsideTheCallersScopeAsAMissingOne() {
        assignment.setActive(false);
        actAsRegistrar(true);
        // A hospital admin of another hospital: the row is not theirs to change.
        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(
                false, java.util.Set.of(UUID.randomUUID())));

        assertThatThrownBy(() -> service.revealActivationCode(assignment.getId()))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void revealActivationCode_isRefusedOnceTheAssignmentIsVerified() {
        assignment.setActive(false);
        actAsRegistrar(true);
        assignment.setConfirmationSentAt(LocalDateTime.now());
        assignment.setConfirmationVerifiedAt(LocalDateTime.now());

        assertThatThrownBy(() -> service.revealActivationCode(assignment.getId()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void revealActivationCode_refusesAnExpiredCode_soADeadCodeIsNeverHandedOver() {
        assignment.setActive(false);
        actAsRegistrar(true);
        assignment.setConfirmationSentAt(LocalDateTime.now().minusHours(49));

        assertThatThrownBy(() -> service.revealActivationCode(assignment.getId()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageContaining("expired");
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    void confirmAssignment_auditNeverCarriesTheConfirmationCode() {
        // QA r65 D2772: 61 ASSIGNMENT_CONFIRMED rows held the 6-digit code in their details.
        User registrar = actAsRegistrar(true);
        assignee.setActive(false);
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        service.confirmAssignment(assignment.getId(), VALID_PIN);

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(audit.capture());
        assertThat(audit.getAllValues())
            .filteredOn(event -> event.getEventType() == com.example.hms.enums.AuditEventType.ASSIGNMENT_CONFIRMED)
            .isNotEmpty()
            .allSatisfy(event -> {
                assertThat(String.valueOf(event.getDetails())).doesNotContain("confirmationCode");
                assertThat(String.valueOf(event.getDetails())).doesNotContain(VALID_PIN);
            });
        assertThat(registrar.getId()).isNotNull();
    }

    // -- Platform admin rules 2026-11-20, rule 1c: no administrator grants a role to their own account --

    private UserRoleHospitalAssignmentRequestDTO grantOf(User holder) {
        org.mockito.Mockito.lenient().when(userRepository.findById(holder.getId())).thenReturn(Optional.of(holder));
        org.mockito.Mockito.lenient().when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
        org.mockito.Mockito.lenient().when(hospitalRepository.findById(hospital.getId()))
            .thenReturn(Optional.of(hospital));
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setUserId(holder.getId());
        dto.setRoleId(role.getId());
        dto.setHospitalId(hospital.getId());
        return dto;
    }

    @Test
    void rule1c_anAdminNeverGrantsARoleToTheirOwnAccount() {
        // Whatever the caller is: the fixture scope is a super-admin's, and it is refused all the same.
        when(accountAccess.isSelf(assignee)).thenReturn(true);
        UserRoleHospitalAssignmentRequestDTO dto = grantOf(assignee);

        assertThatThrownBy(() -> service.assignRole(dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own account");
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void rule1c_theSameGrantToSomeoneElseIsNotRefusedByThisRule() {
        when(accountAccess.isSelf(assignee)).thenReturn(false);
        UserRoleHospitalAssignmentRequestDTO dto = grantOf(assignee);

        // The fixture stubs no further than this rule: whatever stops the grant after it is not this rule.
        Throwable later = org.assertj.core.api.Assertions.catchThrowable(() -> service.assignRole(dto));

        assertThat(later == null ? "" : String.valueOf(later.getMessage())).doesNotContain("your own account");
        verify(accountAccess).isSelf(assignee);
    }

    @Test
    void rule1c_anEditNeverSwitchesTheCallersOwnRowBackOn() {
        assignment.setActive(false);
        assignment.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(accountAccess.isSelf(assignee)).thenReturn(true);
        // Only a super-admin switches a row on directly: even that caller may not switch on its own.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(true);

        UUID ownRow = assignment.getId();
        assertThatThrownBy(() -> service.updateAssignment(ownRow, dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own account");
        assertThat(assignment.getActive()).isFalse();
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void rule1c_anEditNeverMovesTheCallersOwnRowToAnotherHospital() {
        assignment.setActive(true);
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        elsewhere.setName("Other Hospital");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        org.mockito.Mockito.lenient().when(hospitalRepository.findById(elsewhere.getId()))
            .thenReturn(Optional.of(elsewhere));
        when(accountAccess.isSelf(assignee)).thenReturn(true);
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setHospitalId(elsewhere.getId());

        UUID ownRow = assignment.getId();
        assertThatThrownBy(() -> service.updateAssignment(ownRow, dto))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own account");
        assertThat(assignment.getHospital()).isSameAs(hospital);
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void rule1c_nobodySendsThemselvesAFreshActivationCode() {
        // The other way a switched-off row comes back on: a new code, confirmed by its holder.
        assignment.setActive(false);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(accountAccess.isSelf(assignee)).thenReturn(true);

        UUID ownRow = assignment.getId();
        assertThatThrownBy(() -> service.regenerateAssignmentCode(ownRow, true))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessageContaining("your own account");
        assertThat(assignment.getAssignmentCode()).isEqualTo(VALID_CODE);
        verify(assignmentRepository, never()).save(any());
    }

    // -- Rule 1a: an organisation admin lists its organisation's assignments, and no other --

    private static final org.springframework.data.domain.Pageable FIRST_TEN =
        org.springframework.data.domain.PageRequest.of(0, 10);

    private void listingAnswersAnEmptyPage() {
        when(assignmentRepository.findAll(
                org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
                any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of()));
    }

    private static com.example.hms.payload.dto.assignment.AssignmentSearchCriteria naming(UUID hospitalId) {
        return com.example.hms.payload.dto.assignment.AssignmentSearchCriteria.builder()
            .hospitalId(hospitalId.toString()).build();
    }

    @Test
    void rule1a_anOrganisationAdminListsEveryHospitalOfItsOrganisationAndNeverTheUnfilteredListing() {
        UUID acting = UUID.randomUUID();
        UUID sister = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(acting);
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(), Set.of(acting, sister)));
        listingAnswersAnEmptyPage();

        // A hospital outside the organisation, named by the request: it never widens the listing.
        service.getAllAssignments(FIRST_TEN, naming(UUID.randomUUID()));

        verify(assignmentRepository, never()).findAll(any(org.springframework.data.domain.Pageable.class));
        jakarta.persistence.criteria.Root<UserRoleHospitalAssignment> root = listedWith();
        // The whole organisation and nothing else; staff rows only (rule 1b: no patient list).
        verify(root.join("hospital", jakarta.persistence.criteria.JoinType.LEFT).get("id"))
            .in((java.util.Collection<UUID>) Set.of(acting, sister));
        verify(root).join("role", jakarta.persistence.criteria.JoinType.LEFT);
    }

    @Test
    void rule1a_aHospitalOfTheOrganisationNamedByTheRequestNarrowsTheListingToIt() {
        UUID acting = UUID.randomUUID();
        UUID sister = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(acting);
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(), Set.of(acting, sister)));
        listingAnswersAnEmptyPage();

        service.getAllAssignments(FIRST_TEN, naming(sister));

        jakarta.persistence.criteria.Root<UserRoleHospitalAssignment> root = listedWith();
        verify(root.join("hospital", jakarta.persistence.criteria.JoinType.LEFT).get("id"))
            .in((java.util.Collection<UUID>) Set.of(sister));
        verify(root).join("role", jakarta.persistence.criteria.JoinType.LEFT);
    }

    // -- Review of #1246, item 5: the listing is bound to the caller's assignment scope --

    @Test
    void review5_aCallerWhoseScopeReachesNothingGetsAnEmptyPageAndNoQuery() {
        // An ADMIN whose organisation scope is empty (its assignment is at a pharmacy), or a hospital
        // admin of A signed in at B as a nurse: the endpoint admits the role, the scope reaches nothing.
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(), Set.of()));

        assertThat(service.getAllAssignments(FIRST_TEN, null).getContent()).isEmpty();

        verify(assignmentRepository, never()).findAll(
            org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
            any(org.springframework.data.domain.Pageable.class));
        verify(assignmentRepository, never()).findAll(any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void review5_aHospitalAdminActingWhereItAdministersNothingGetsAnEmptyPage() {
        UUID administered = UUID.randomUUID();
        UUID actingElsewhere = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(actingElsewhere);
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(administered), Set.of()));

        assertThat(service.getAllAssignments(FIRST_TEN, null).getContent()).isEmpty();

        verify(assignmentRepository, never()).findAll(
            org.mockito.ArgumentMatchers.<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>>any(),
            any(org.springframework.data.domain.Pageable.class));
    }

    @Test
    void review5_aHospitalAdminListsTheStaffRowsOfTheHospitalItAdministers() {
        UUID administered = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(administered);
        when(accountAccess.assignmentScope())
            .thenReturn(new UserAccountAccess.AssignmentScope(false, Set.of(administered), Set.of()));
        listingAnswersAnEmptyPage();

        service.getAllAssignments(FIRST_TEN, null);

        jakarta.persistence.criteria.Root<UserRoleHospitalAssignment> root = listedWith();
        verify(root.join("hospital", jakarta.persistence.criteria.JoinType.LEFT).get("id"))
            .in((java.util.Collection<UUID>) Set.of(administered));
        // QA r112 R112-05: staff rows only. Its patients were listed here too (as on its Users page); they are
        // found on the patient pages.
        verify(root).join("role", jakarta.persistence.criteria.JoinType.LEFT);
    }

    // -- Review of #1246, item 2: who an organisation-only caller may name as the holder --

    private UserRoleHospitalAssignmentRequestDTO grantByIdentifier(User holder, String identifier) {
        org.mockito.Mockito.lenient().when(userRepository.findByUsername(identifier)).thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(userRepository.findByEmail(identifier)).thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(userRepository.findByPhoneNumber(identifier))
            .thenReturn(Optional.ofNullable(holder));
        org.mockito.Mockito.lenient().when(roleRepository.findById(role.getId())).thenReturn(Optional.of(role));
        org.mockito.Mockito.lenient().when(hospitalRepository.findById(hospital.getId()))
            .thenReturn(Optional.of(hospital));
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setUserIdentifier(identifier);
        dto.setRoleId(role.getId());
        dto.setHospitalId(hospital.getId());
        return dto;
    }

    /** What the caller's holder reach (QA D4020) says of every existing account and pending row. */
    private void callerReach(boolean mayName) {
        com.example.hms.service.support.UserAccountAccess.HolderReach reach =
            mock(com.example.hms.service.support.UserAccountAccess.HolderReach.class);
        org.mockito.Mockito.lenient().when(reach.everywhere()).thenReturn(mayName);
        org.mockito.Mockito.lenient().when(reach.mayName(any())).thenReturn(mayName);
        org.mockito.Mockito.lenient().when(reach.knowsHolderOf(any(), any())).thenReturn(mayName);
        org.mockito.Mockito.lenient().when(accountAccess.holderReach()).thenReturn(reach);
    }

    @Test
    void review2_aPatientFoundByPhoneAnswersExactlyAsAnUnknownNumber() {
        // The number belongs to a patient of this very hospital: not staff the caller may name.
        callerReach(false);
        UserRoleHospitalAssignmentRequestDTO known = grantByIdentifier(assignee, "+22670000001");
        UserRoleHospitalAssignmentRequestDTO unknown = grantByIdentifier(null, "+22670000002");

        Throwable aPatient = org.assertj.core.api.Assertions.catchThrowable(() -> service.assignRole(known));
        Throwable nobody = org.assertj.core.api.Assertions.catchThrowable(() -> service.assignRole(unknown));

        assertThat(aPatient).isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(nobody).isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        // QA D4020: the same sentence, and the number typed is not echoed in either.
        assertThat(aPatient.getMessage()).isEqualTo(nobody.getMessage())
            .doesNotContain("22670000001").doesNotContain("22670000002");
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void review2_staffOfAnotherOrganisationAnswersAsUnknown() {
        callerReach(false);
        UserRoleHospitalAssignmentRequestDTO dto = grantByIdentifier(assignee, "+22670000003");

        assertThatThrownBy(() -> service.assignRole(dto))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(assignmentRepository, never()).save(any());
    }

    @Test
    void review2_staffTheCallerMayNameIsAcceptedPendingInvitationIncluded() {
        callerReach(true);
        UserRoleHospitalAssignmentRequestDTO dto = grantByIdentifier(assignee, "+22670000004");

        // The fixture stubs no further than this rule: whatever stops the grant after it is not this rule.
        Throwable later = org.assertj.core.api.Assertions.catchThrowable(() -> service.assignRole(dto));

        assertThat(later).isNotInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(accountAccess).isSelf(assignee);
    }

    @Test
    void d4020_aPatientOnlyAccountIsRefusedEvenWhenTheReachWouldNameIt() {
        callerReach(true);
        when(accountAccess.isPatientOnly(org.mockito.ArgumentMatchers.eq(assignee), any())).thenReturn(true);
        UserRoleHospitalAssignmentRequestDTO dto = grantByIdentifier(assignee, "+22670000005");

        assertThatThrownBy(() -> service.assignRole(dto))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(assignmentRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    /** Runs the specification the listing was asked with against a recording criteria root. */
    @SuppressWarnings("unchecked")
    private jakarta.persistence.criteria.Root<UserRoleHospitalAssignment> listedWith() {
        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification<UserRoleHospitalAssignment>> asked =
            org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);
        verify(assignmentRepository).findAll(asked.capture(), any(org.springframework.data.domain.Pageable.class));
        jakarta.persistence.criteria.Root<UserRoleHospitalAssignment> root =
            mock(jakarta.persistence.criteria.Root.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaQuery<?> query =
            mock(jakarta.persistence.criteria.CriteriaQuery.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaBuilder builder =
            mock(jakarta.persistence.criteria.CriteriaBuilder.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        asked.getValue().toPredicate(root, query, builder);
        return root;
    }

    @Test
    void rule1a_aSuperAdminInGlobalViewStillGetsTheWholeListing() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(assignmentRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of()));

        service.getAllAssignments(FIRST_TEN, null);

        verify(assignmentRepository).findAll(any(org.springframework.data.domain.Pageable.class));
        verify(accountAccess, never()).organisationHospitalIds();
    }

    // -----------------------------------------------------------------------
    // QA r70 D3206: the desk hands over a patient's portal activation code
    // -----------------------------------------------------------------------

    private User deskCaller(String role) {
        User caller = new User();
        caller.setId(UUID.randomUUID());
        caller.setUsername("desk");
        lenient().when(accountAccess.currentUserId()).thenReturn(Optional.of(caller.getId()));
        lenient().when(userRepository.findById(caller.getId())).thenReturn(Optional.of(caller));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("desk", "x",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(role))));
        return caller;
    }

    /** The patient record of the assignee, whose PATIENT invitation sits at {@code hospital}. */
    private UUID pendingPatientInvitation() {
        Role patientRole = new Role();
        patientRole.setId(UUID.randomUUID());
        patientRole.setName("ROLE_PATIENT");
        patientRole.setCode("ROLE_PATIENT");
        assignment.setRole(patientRole);
        assignment.setActive(false);
        assignment.setConfirmationSentAt(LocalDateTime.now().minusHours(1));
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        patient.setUser(assignee);
        lenient().when(patientRepository.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        lenient().when(assignmentRepository.findByUserId(assignee.getId())).thenReturn(List.of(assignment));
        return patient.getId();
    }

    @Test
    void revealPatientActivationCode_showsTheDeskOfThePatientsHospitalTheCode_andAuditsWithoutIt() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();

            com.example.hms.payload.dto.AssignmentActivationCodeDTO shown =
                service.revealPatientActivationCode(patientId, hospital.getId());

            assertThat(shown.confirmationCode()).isEqualTo(VALID_PIN);
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.DATA_ACCESS);
            assertThat(audit.getValue().getHospitalId()).isEqualTo(hospital.getId());
            assertThat(String.valueOf(audit.getValue().getDetails())).doesNotContain(VALID_PIN);
            assertThat(audit.getValue().getEventDescription()).doesNotContain(VALID_PIN);
            verify(assignmentRepository, never()).save(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void revealPatientActivationCode_answersAnotherHospitalsPatientAsAMissingInvitation() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            UUID elsewhere = UUID.randomUUID();

            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, elsewhere))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageNotContaining(VALID_PIN);
            verify(auditEventLogService, never()).logEvent(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void revealPatientActivationCode_isNotAClinicianSurface() {
        try {
            deskCaller("ROLE_NURSE");
            UUID patientId = pendingPatientInvitation();
            UUID hospitalId = hospital.getId();

            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospitalId))
                .isInstanceOf(ResourceNotFoundException.class);
            verify(auditEventLogService, never()).logEvent(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void revealPatientActivationCode_onlyForAPatientInvitation_neverAStaffRole() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            assignment.setRole(role); // ROLE_NURSE: a staff invitation is the administrators' (#1246)
            UUID hospitalId = hospital.getId();

            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospitalId))
                .isInstanceOf(ResourceNotFoundException.class);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void revealPatientActivationCode_refusesAVerifiedOrExpiredInvitation() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            UUID hospitalId = hospital.getId();
            assignment.setConfirmationSentAt(LocalDateTime.now().minusHours(49));
            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospitalId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("expired");

            assignment.setConfirmationSentAt(LocalDateTime.now());
            assignment.setConfirmationVerifiedAt(LocalDateTime.now());
            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospitalId))
                .isInstanceOf(BusinessException.class);
            verify(auditEventLogService, never()).logEvent(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true, timeout", "true, 503", "false, timeout", "false, 503", "true, mock", "false, mock"})
    void resendKeepsPotentiallyDeliveredCodeAndMockEmail(boolean patientDesk, String outcome) {
        boolean uncertain = !"mock".equals(outcome);
        EmbeddedDatabase database = activationDatabase();
        deskCaller("ROLE_RECEPTIONIST");
        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("create table reissued_code (code varchar(6))");
            var desk = transactionalService(new DataSourceTransactionManager(database));
            UUID patient = patientDesk ? pendingPatientInvitation() : null;
            if (!patientDesk) {
                when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
            }
            assignee.setPhoneNumber("+22670000000");
            when(assignmentRepository.claimDeskActivationResend(any(), anyString(), any(), any(), any())).thenAnswer(call -> jdbc.update("insert into reissued_code values (?)", (String) call.getArgument(1)));
            if (uncertain) {
                when(smsService.sendTracked(anyString(), anyString())).thenThrow(
                    "503".equals(outcome)
                        ? new com.example.hms.service.integration.SmsFailureKeys.ProviderFailure("sms.provider.unknownOutcome", 503)
                        : new IllegalStateException("sms.provider.unknownOutcome"));
            }
            UUID hospitalId = hospital.getId();
            Runnable resend = patientDesk ? () -> desk.resendPatientActivation(patient, hospitalId)
                : () -> desk.resendNotifications(assignment.getId());
            if (uncertain) {
                assertThatThrownBy(resend::run)
                    .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("sms.provider.unknownOutcome");
            } else {
                resend.run();
            }
            assertThat(jdbc.queryForList("select code from reissued_code", String.class)).singleElement()
                .matches(code -> code.matches("[0-9]{6}"));
            var report = com.example.hms.utility.ActivationDeliveryTracker.close();
            assertThat(report).extracting("outcome").contains("QUEUED", uncertain ? "UNKNOWN" : "MOCKED");
            if (uncertain) {
                assertThat(assignment.getActivationSmsAcceptedAt()).isNotNull();
                assertThat(report).filteredOn(r -> "UNKNOWN".equals(r.getOutcome())).singleElement()
                    .satisfies(r -> assertThat(r.getDetail()).isNotBlank());
            } else {
                assertThat(assignment.getActivationSmsAcceptedAt()).isNull();
            }
        } finally {
            database.shutdown();
            com.example.hms.utility.ActivationDeliveryTracker.close();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void activeStaffAssignmentReportsItsStateWhenResendCannotClaimIt() {
        assignment.setActive(true);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        UUID id = assignment.getId();
        assertThatThrownBy(() -> service.resendNotifications(id))
            .isInstanceOf(com.example.hms.exception.ConflictException.class)
            .hasMessage("assignment.resend.alreadyActive");
    }

    /** QA r70 review: the desk's re-send claims the public path's cooldown, in the database. */
    @Test
    void resendPatientActivation_isRefusedInsideTheCooldown_andSendsNothing() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            UUID hospitalId = hospital.getId();
            when(assignmentRepository.claimDeskActivationResend(eq(assignment.getId()), anyString(), any(), any(), any()))
                .thenReturn(0);

            assertThatThrownBy(() -> service.resendPatientActivation(patientId, hospitalId))
                .isInstanceOf(BusinessException.class);
            org.mockito.Mockito.verifyNoInteractions(smsService, emailService);
            verify(auditEventLogService, never()).logEvent(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void resendPatientActivation_claimsWithTheCooldown_andTextsThePatientOnly() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            User registrar = new User();
            registrar.setId(UUID.randomUUID());
            registrar.setPhoneNumber("+22670000001");
            assignment.setRegisteredBy(registrar);
            hospital.setPhoneNumber("+22670000002");
            assignee.setPhoneNumber("+22670000003");
            acceptedActivationSms();
            org.mockito.ArgumentCaptor<LocalDateTime> now = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
            org.mockito.ArgumentCaptor<LocalDateTime> cutoff = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
            when(assignmentRepository.claimDeskActivationResend(eq(assignment.getId()), anyString(), now.capture(),
                cutoff.capture(), any())).thenReturn(1);
            service.resendPatientActivation(patientId, hospital.getId());
            assertThat(assignment.getActivationSmsAcceptedAt()).isNotNull();

            // The cooldown: the claim refuses a code sent less than five minutes before now.
            assertThat(cutoff.getValue().plusMinutes(5)).isEqualTo(now.getValue());
            org.mockito.ArgumentCaptor<String> to = org.mockito.ArgumentCaptor.forClass(String.class);
            verify(smsService).sendTracked(to.capture(), anyString());
            assertThat(to.getAllValues()).containsExactly("+22670000003");
            verify(smsService, never()).send(anyString(), anyString());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D4712: an accepted activation SMS is tracked by ids, with the number masked")
    void qaD4712_anAcceptedActivationSmsIsTracked() {
        com.example.hms.service.sms.SmsDeliveryReceiptService receipts =
            org.mockito.Mockito.mock(com.example.hms.service.sms.SmsDeliveryReceiptService.class);
        service.setSmsDeliveryReceipts(receipts);
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(smsService.deliversRealSms()).thenReturn(true);
        when(smsService.sendTracked(eq("+22670123456"), anyString()))
            .thenReturn(new SmsService.SmsSendReceipt("orange", "abc-1"));

        service.sendNotifications(assignment.getId());

        verify(receipts).recordAccepted("orange", "abc-1", "ACTIVATION", hospital.getId(), assignment.getId(),
            "+226*****56");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D4712: the mock transport tracks nothing, and a tracking failure never fails the send")
    void qaD4712_noTrackingOverTheMock_andTrackingNeverBreaksTheSend() {
        com.example.hms.service.sms.SmsDeliveryReceiptService receipts =
            org.mockito.Mockito.mock(com.example.hms.service.sms.SmsDeliveryReceiptService.class);
        service.setSmsDeliveryReceipts(receipts);
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(smsService.sendTracked(eq("+22670123456"), anyString()))
            .thenReturn(new SmsService.SmsSendReceipt("orange", "abc-1"));

        // The mock: nothing real went out, so nothing is tracked.
        when(smsService.deliversRealSms()).thenReturn(false);
        service.sendNotifications(assignment.getId());
        org.mockito.Mockito.verifyNoInteractions(receipts);

        // A real send whose tracking fails is still reported SENT.
        when(smsService.deliversRealSms()).thenReturn(true);
        doThrow(new IllegalStateException("db down")).when(receipts)
            .recordAccepted(any(), any(), any(), any(), any(), any());
        com.example.hms.utility.ActivationDeliveryTracker.open();
        try {
            service.sendNotifications(assignment.getId());
            assertThat(com.example.hms.utility.ActivationDeliveryTracker.close())
                .filteredOn(r -> "SMS".equals(r.getChannel()) && "ACTIVATION".equals(r.getPurpose()))
                .singleElement()
                .satisfies(r -> assertThat(r.getOutcome()).isEqualTo("SENT"));
        } finally {
            com.example.hms.utility.ActivationDeliveryTracker.close();
        }
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA D4712: the desk reads the SMS state of its own hospital's invitation only")
    void qaD4712_theDeskReadsTheSmsStateOfItsOwnInvitation() {
        com.example.hms.service.sms.SmsDeliveryReceiptService receipts =
            org.mockito.Mockito.mock(com.example.hms.service.sms.SmsDeliveryReceiptService.class);
        service.setSmsDeliveryReceipts(receipts);
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            com.example.hms.payload.dto.PortalActivationSmsStatusDTO status =
                new com.example.hms.payload.dto.PortalActivationSmsStatusDTO("NO_RECEIPT", LocalDateTime.now(),
                    "+226*****56", false, true, false);
            when(receipts.latestActivationSms(assignment.getId(), hospital.getId())).thenReturn(Optional.of(status));

            assertThat(service.patientActivationSmsStatus(patientId, hospital.getId())).contains(status);
            // Another hospital finds no invitation: refused as missing, nothing read.
            UUID elsewhere = UUID.randomUUID();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> service.patientActivationSmsStatus(patientId, elsewhere))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
            verify(receipts, never()).latestActivationSms(any(), eq(elsewhere));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void confirmedPatientInvitationStillHasReadableSmsStatusWithoutSending() {
        var receipts = org.mockito.Mockito.mock(com.example.hms.service.sms.SmsDeliveryReceiptService.class);
        service.setSmsDeliveryReceipts(receipts);
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            assignment.setActive(true);
            assertThat(service.patientActivationSmsStatus(patientId, hospital.getId()).orElseThrow().invitationConfirmed()).isTrue();
            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospital.getId()))
                .isInstanceOf(BusinessException.class);
            assignment.setActive(false);
            assignment.setConfirmationVerifiedAt(LocalDateTime.now());
            var status = new com.example.hms.payload.dto.PortalActivationSmsStatusDTO(
                "ACCEPTED", LocalDateTime.now(), "masked", true, false, true);
            when(receipts.latestActivationSms(assignment.getId(), hospital.getId())).thenReturn(Optional.of(status));

            assertThat(service.patientActivationSmsStatus(patientId, hospital.getId())).contains(status.confirmed());
            verify(smsService, never()).sendTracked(any(), any());
            verify(smsService, never()).send(any(), any());
            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospital.getId()))
                .isInstanceOf(BusinessException.class);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void revealPatientActivationCode_isRefusedForAPatientRecordedAsDeceased() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            patientRepository.findByIdUnscoped(patientId).orElseThrow().setDeceasedAt(LocalDateTime.now().minusDays(1));
            UUID hospitalId = hospital.getId();

            assertThatThrownBy(() -> service.revealPatientActivationCode(patientId, hospitalId))
                .isInstanceOf(BusinessException.class);
            verify(auditEventLogService, never()).logEvent(any());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /** QA r70 review: each invitation code takes 5 wrong codes; the 5th burns it, and any code then reads alike. */
    @Test
    void verifyAssignmentByCode_burnsTheCodeAfterFiveWrongTries() {
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        assignment.setConfirmationSentAt(LocalDateTime.now());
        Throwable firstWrong = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.verifyAssignmentByCode(VALID_CODE, "000000"));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, "000000"))
                .isInstanceOf(BusinessException.class)
                .hasMessage(firstWrong.getMessage());
        }
        assertThat(assignment.getConfirmationCode()).isEqualTo(VALID_PIN);
        Throwable fifth = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.verifyAssignmentByCode(VALID_CODE, "000000"));
        assertThat(fifth).isInstanceOf(BusinessException.class);
        assertThat(fifth.getMessage()).isNotEqualTo(firstWrong.getMessage());
        // The burn runs in its own transaction (ActivationCodeBurner), so the refusal cannot roll it back.
        verify(activationCodeBurner).burn(assignment.getId());
        // Burned: even the right code no longer works.
        assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, VALID_PIN))
            .isInstanceOf(BusinessException.class)
            .hasMessage(fifth.getMessage());
        assertThat(assignment.getConfirmationVerifiedAt()).isNull();
    }

    @Test
    void verifyAssignmentByCode_anUnknownCodeAnswersExactlyAsAWrongOne() {
        when(assignmentRepository.findByAssignmentCode("NO-SUCH")).thenReturn(Optional.empty());
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        assignment.setConfirmationSentAt(LocalDateTime.now());

        Throwable unknown = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.verifyAssignmentByCode("NO-SUCH", "000000"));
        Throwable wrong = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.verifyAssignmentByCode(VALID_CODE, "000000"));

        assertThat(unknown).isExactlyInstanceOf(wrong.getClass()).hasMessage(wrong.getMessage());
    }

    @Test
    void getAssignmentPublicView_answersTheSameForAnUnknownAndARealCode() {
        lenient().when(assignmentRepository.findByAssignmentCode(any())).thenReturn(Optional.of(assignment));

        UserRoleAssignmentPublicViewDTO real = service.getAssignmentPublicView(VALID_CODE);
        UserRoleAssignmentPublicViewDTO unknown = service.getAssignmentPublicView("NO-SUCH");

        assertThat(real.getAssigneeName()).isNull();
        assertThat(real.getRoleName()).isNull();
        assertThat(real.getHospitalName()).isNull();
        assertThat(real.isConfirmationVerified()).isFalse();
        assertThat(unknown).usingRecursiveComparison().ignoringFields("assignmentCode").isEqualTo(real);
        verify(assignmentRepository, never()).findByAssignmentCode(any());
    }

    // ---- QA D4269: no portal account of their own for a child under 13

    private com.example.hms.model.Patient patientInvitationBorn(java.time.LocalDate dateOfBirth) {
        UUID patientId = pendingPatientInvitation();
        com.example.hms.model.Patient patient = patientRepository.findByIdUnscoped(patientId).orElseThrow();
        patient.setDateOfBirth(dateOfBirth);
        lenient().when(patientRepository.findIdsByUserId(assignee.getId())).thenReturn(List.of(patientId));
        service.setMinorPortalRights(new com.example.hms.service.recordaccess.MinorPortalRightsGuard(
            auditEventLogService, java.time.Clock.systemDefaultZone()));
        return patient;
    }

    @Test
    void verifyAssignmentByCode_doesNotActivateAChildUnder13sOwnAccount_D4269() {
        patientInvitationBorn(java.time.LocalDate.now().minusYears(9));
        assignment.setActive(false);
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));

        assertThatThrownBy(() -> service.verifyAssignmentByCode(VALID_CODE, VALID_PIN))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");

        assertThat(assignment.getActive()).isFalse();
        assertThat(assignment.getConfirmationVerifiedAt()).isNull();
        verify(assignmentRepository, never()).save(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void verifyAssignmentByCode_activatesFrom13_D4269() {
        patientInvitationBorn(java.time.LocalDate.now().minusYears(13));
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.verifyAssignmentByCode(VALID_CODE, VALID_PIN).isConfirmationVerified()).isTrue();
    }

    @Test
    void theDeskIsShownNoCodeAndResendsNoneForAChildUnder13_D4269() {
        try {
            deskCaller("ROLE_RECEPTIONIST");
            com.example.hms.model.Patient child = patientInvitationBorn(java.time.LocalDate.now().minusYears(9));
            UUID childId = child.getId();

            assertThatThrownBy(() -> service.revealPatientActivationCode(childId, hospital.getId()))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");
            assertThatThrownBy(() -> service.resendPatientActivation(childId, hospital.getId()))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void theGenericAssignmentPathsShowRegenerateAndResendNoCodeForAChildUnder13_D4804() {
        patientInvitationBorn(java.time.LocalDate.now().minusYears(8));
        actAsRegistrar(true);
        UUID id = assignment.getId();

        assertThatThrownBy(() -> service.revealActivationCode(id))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessageNotContaining(VALID_PIN)
            .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");
        assertThatThrownBy(() -> service.regenerateAssignmentCode(id, true))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");
        assertThatThrownBy(() -> service.resendNotifications(id))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("portal.minor.noAccountUnder13");

        assertThat(assignment.getConfirmationCode()).isEqualTo(VALID_PIN);
        verify(assignmentRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void theGenericRevealStillShowsTheRegistrarACodeFrom13_D4804() {
        patientInvitationBorn(java.time.LocalDate.now().minusYears(13));
        actAsRegistrar(true);

        assertThat(service.revealActivationCode(assignment.getId()).confirmationCode()).isEqualTo(VALID_PIN);
    }

    // -----------------------------------------------------------------------
    // R112-K3-02: the activation outcome is kept for the administrator (V716)
    // -----------------------------------------------------------------------

    private com.example.hms.service.activation.ActivationDeliveryLedger ledger() {
        var ledger = mock(com.example.hms.service.activation.ActivationDeliveryLedger.class);
        service.setActivationDeliveryLedger(ledger);
        return ledger;
    }

    /** Every String handed to the ledger: none may carry the full number or address. */
    private static void assertNoFullContact(com.example.hms.service.activation.ActivationDeliveryLedger ledger,
                                            String... fullContacts) {
        org.mockito.ArgumentCaptor<String> strings = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ledger, org.mockito.Mockito.atLeastOnce()).record(any(), any(), any(), strings.capture(),
            strings.capture(), strings.capture(), strings.capture());
        for (String full : fullContacts) {
            assertThat(strings.getAllValues()).filteredOn(java.util.Objects::nonNull)
                .noneMatch(value -> value.contains(full));
        }
    }

    @Test
    void r112K3_registrationKeepsEachChannelsOutcomeForTheAdministrator() {
        var ledger = ledger();
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(smsService.sendTracked(eq("+22670123456"), anyString()))
            .thenThrow(new IllegalStateException("sms.provider.unreachable"));

        service.sendNotifications(assignment.getId());

        verify(ledger).record(assignment.getId(), hospital.getId(), assignee.getId(), "SMS", "FAILED",
            "sms.provider.unreachable", "+226*****56");
        verify(ledger).record(assignment.getId(), hospital.getId(), assignee.getId(), "EMAIL", "QUEUED",
            null, "j***@hospital.com");
        assertNoFullContact(ledger, "70123456", "jdoe@hospital.com");
    }

    @Test
    void r112K3_aLedgerFailureNeverStopsTheSend() {
        var ledger = ledger();
        assignee.setPhoneNumber("+22670123456");
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        doThrow(new IllegalStateException("database down")).when(ledger)
            .record(any(), any(), any(), anyString(), anyString(), any(), any());

        service.sendNotifications(assignment.getId());

        verify(smsService).sendTracked(eq("+22670123456"), anyString());
        verify(emailService).sendRoleAssignmentConfirmationEmail(eq("jdoe@hospital.com"), anyString(), anyString(),
            anyString(), anyString(), anyString(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void r112K3_aRefusedDeskResendIsKeptAlthoughTheResendFails() {
        try {
            var ledger = ledger();
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            assignee.setPhoneNumber("+22670000003");
            when(assignmentRepository.claimDeskActivationResend(eq(assignment.getId()), anyString(), any(), any(),
                any())).thenReturn(1);
            when(smsService.sendTracked(anyString(), anyString()))
                .thenThrow(new IllegalStateException("sms.provider.rejected"));
            UUID hospitalId = hospital.getId();

            assertThatThrownBy(() -> service.resendPatientActivation(patientId, hospitalId))
                .isInstanceOf(BusinessException.class);

            verify(ledger).record(assignment.getId(), hospital.getId(), assignee.getId(), "SMS", "FAILED",
                "sms.provider.rejected", "+226*****03");
            assertNoFullContact(ledger, "70000003");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void r112K3_aSuccessfulResendIsKeptAndSupersedesTheFailure() {
        try {
            var ledger = ledger();
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();
            assignee.setPhoneNumber("+22670000003");
            acceptedActivationSms();
            when(assignmentRepository.claimDeskActivationResend(eq(assignment.getId()), anyString(), any(), any(),
                any())).thenReturn(1);

            service.resendPatientActivation(patientId, hospital.getId());

            verify(ledger).record(assignment.getId(), hospital.getId(), assignee.getId(), "SMS", "SENT", null,
                "+226*****03");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void r112K3_showingTheCodeInPersonResolvesTheDeliveryProblem() {
        try {
            var ledger = ledger();
            deskCaller("ROLE_RECEPTIONIST");
            UUID patientId = pendingPatientInvitation();

            service.revealPatientActivationCode(patientId, hospital.getId());

            verify(ledger).resolve(assignment.getId(), "CODE_SHOWN");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void r112K3_enteringTheCodeResolvesTheDeliveryProblem() {
        var ledger = ledger();
        when(assignmentRepository.findByAssignmentCode(VALID_CODE)).thenReturn(Optional.of(assignment));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.verifyAssignmentByCode(VALID_CODE, VALID_PIN);

        verify(ledger).resolve(assignment.getId(), "ACTIVATED");
    }

    @Test
    void r112K3_theListingShowsTheLastOutcomeOfPendingInvitationsOnly() {
        var ledger = ledger();
        when(roleValidator.requireActiveHospitalId()).thenReturn(null); // super-admin: the plain page
        UserRoleHospitalAssignment done = new UserRoleHospitalAssignment();
        done.setId(UUID.randomUUID());
        done.setActive(true);
        done.setRole(role);
        done.setUser(assignee);
        done.setHospital(hospital);
        assignment.setActive(false);
        when(assignmentRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(assignment, done)));
        when(mapper.toResponseDTO(any(UserRoleHospitalAssignment.class))).thenAnswer(inv -> {
            UserRoleHospitalAssignment row = inv.getArgument(0);
            UserRoleHospitalAssignmentResponseDTO dto = new UserRoleHospitalAssignmentResponseDTO();
            dto.setId(row.getId());
            dto.setUserName("John Doe");
            return dto;
        });
        var failed = com.example.hms.payload.dto.ActivationDeliveryStateDTO.builder()
            .channel("SMS").outcome("SKIPPED").reasonCode("RECIPIENT_NOT_ALLOWED").target("+226*****56")
            .attemptCount(1).needsAttention(true).build();
        when(ledger.latestFor(java.util.Set.of(assignment.getId())))
            .thenReturn(java.util.Map.of(assignment.getId(), List.of(failed)));

        var page = service.getAllAssignments(org.springframework.data.domain.PageRequest.of(0, 10), null);

        assertThat(page.getContent()).filteredOn(dto -> assignment.getId().equals(dto.getId())).singleElement()
            .satisfies(dto -> assertThat(dto.getLastActivationDelivery()).singleElement()
                .satisfies(d -> assertThat(d.getTarget()).isEqualTo("+226*****56")));
        assertThat(page.getContent()).filteredOn(dto -> done.getId().equals(dto.getId())).singleElement()
            .satisfies(dto -> assertThat(dto.getLastActivationDelivery()).isNull());
    }

    @Test
    void r112K3_aHolderTheCallerMayNotNameShowsNoContactEvenMasked() {
        var ledger = ledger();
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        assignment.setActive(false);
        when(assignmentRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(assignment)));
        // The holder's name and e-mail were taken away (showHolderOnlyIfKnown): the row names no one.
        when(mapper.toResponseDTO(any(UserRoleHospitalAssignment.class))).thenAnswer(inv -> {
            UserRoleHospitalAssignmentResponseDTO dto = new UserRoleHospitalAssignmentResponseDTO();
            dto.setId(assignment.getId());
            return dto;
        });
        when(ledger.latestFor(java.util.Set.of(assignment.getId()))).thenReturn(java.util.Map.of(assignment.getId(),
            List.of(com.example.hms.payload.dto.ActivationDeliveryStateDTO.builder().channel("SMS")
                .outcome("FAILED").reasonCode("PROVIDER_UNREACHABLE").target("+226*****56").attemptCount(1)
                .needsAttention(true).build())));

        var page = service.getAllAssignments(org.springframework.data.domain.PageRequest.of(0, 10), null);

        assertThat(page.getContent()).singleElement()
            .satisfies(dto -> assertThat(dto.getLastActivationDelivery()).singleElement()
                .satisfies(d -> {
                    assertThat(d.getOutcome()).isEqualTo("FAILED");
                    assertThat(d.getTarget()).isNull();
                }));
    }
}
