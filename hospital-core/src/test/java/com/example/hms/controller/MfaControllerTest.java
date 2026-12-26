package com.example.hms.controller;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.TokenUserDescriptor;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import com.example.hms.service.UserCredentialLifecycleService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = MfaController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
class MfaControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private MfaService mfaService;

    @MockitoBean
    private com.example.hms.service.MfaBackupNotice backupNotice;

    @MockitoBean
    private com.example.hms.service.MfaResetService mfaResetService;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private AuditEventLogService auditEventLogService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private UserCredentialLifecycleService userCredentialLifecycleService;

    @MockitoBean
    private UserRoleHospitalAssignmentRepository assignmentRepository;

    @MockitoBean
    private com.example.hms.security.RefreshTokenCookieService refreshTokenCookieService;

    @MockitoBean
    private com.example.hms.security.IdleSessionGate idleSessionGate;

    @MockitoBean
    private com.example.hms.security.TokenBlacklistService tokenBlacklistService;

    @MockitoBean
    private com.example.hms.security.GlobalSessionRevocationService globalSessionRevocationService;

    @MockitoBean
    private com.example.hms.security.LoginAttemptService loginAttemptService;

    @MockitoBean
    private com.example.hms.security.HospitalUserDetailsService userDetailsService;

    @MockitoBean
    private com.example.hms.service.SupportImpersonationService supportImpersonationService;

    /** The user currently holds exactly these authorities (the login's source). */
    private void holds(String... authorities) {
        com.example.hms.security.HospitalUserDetails details =
                mock(com.example.hms.security.HospitalUserDetails.class);
        doReturn(AuthorityUtils.createAuthorityList(authorities)).when(details).getAuthorities();
        when(userDetailsService.loadUserByUsername(USERNAME)).thenReturn(details);
    }

    private static final UUID USER_ID = UUID.randomUUID();
    private static final String USERNAME = "doctor@hms.com";
    private User testUser;

    @BeforeEach
    void setUp() {
        // The user's wrong-code budget is not exhausted unless a test says so.
        when(mfaService.reserveCodeAttempt(any())).thenReturn(true);
        // A readable challenge carrying the one role the login decided on, and
        // the account still holding it, unless a test says so.
        when(jwtTokenProvider.mfaTokenSelectedRoles(any())).thenReturn(Optional.of(List.of("ROLE_DOCTOR")));
        holds("ROLE_DOCTOR");

        testUser = new User();
        testUser.setId(USER_ID);
        testUser.setUsername(USERNAME);

        // Set up authenticated principal
        UserDetails principal = org.springframework.security.core.userdetails.User
                .withUsername(USERNAME)
                .password("ignored")
                .authorities("ROLE_DOCTOR")
                .build();
        var auth = new UsernamePasswordAuthenticationToken(
                principal, null, AuthorityUtils.createAuthorityList("ROLE_DOCTOR"));
        SecurityContextHolder.getContext().setAuthentication(auth);

        when(userRepository.findByUsername(USERNAME)).thenReturn(Optional.of(testUser));
        when(downtimeStateService.snapshot()).thenReturn(
            com.example.hms.security.DowntimeStateService.DowntimeSnapshot.NORMAL);
    }

    // ── Read-only mode (user decision 2026-11-06) ──

    @MockitoBean
    private com.example.hms.security.DowntimeStateService downtimeStateService;

    @MockitoBean
    private com.example.hms.security.provider.ProviderMfaGate providerMfaGate;

    private void readOnly() {
        when(downtimeStateService.snapshot()).thenReturn(
            new com.example.hms.security.DowntimeStateService.DowntimeSnapshot(true, null, null));
    }

    private void challengeSession() {
        UserDetails principal = org.springframework.security.core.userdetails.User
                .withUsername(USERNAME).password("ignored")
                .authorities(com.example.hms.security.MfaChallengeScope.AUTHORITY).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null,
            AuthorityUtils.createAuthorityList(com.example.hms.security.MfaChallengeScope.AUTHORITY)));
    }

    @Test
    void readOnly_anOptionalEnrolmentIsRefusedWithTheReadOnlyAnswer() throws Exception {
        readOnly();
        mockMvc.perform(post("/auth/mfa/enroll").header("Accept-Language", "fr"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Readonly-Mode", "true"))
                .andExpect(jsonPath("$.error").value("READ_ONLY_MODE"))
                .andExpect(jsonPath("$.customMessage").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("lecture seule")));
        mockMvc.perform(post("/auth/mfa/verify-enrollment").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"123456\"}"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(mfaService);
    }

    @Test
    void readOnly_theAdministratorsOwnWordsAreSaidAsTheirs() throws Exception {
        when(downtimeStateService.snapshot()).thenReturn(
            new com.example.hms.security.DowntimeStateService.DowntimeSnapshot(true, "Maintenance 14h", null));
        mockMvc.perform(post("/auth/mfa/enroll"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Maintenance 14h"))
                .andExpect(jsonPath("$.customMessage").value(true));
    }

    @Test
    void readOnly_theLoginChallengesRequiredEnrolmentGoesThrough() throws Exception {
        readOnly();
        challengeSession();
        var result = new MfaService.MfaEnrollmentResult(UUID.randomUUID(), "S", "otpauth://x", "data:x", List.of("A"), false);
        when(mfaService.enrollTotp(any(User.class), any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(result);
        when(mfaService.verifyEnrollment(any(), any(), any())).thenReturn(true);

        var session = SecurityContextHolder.getContext().getAuthentication();
        mockMvc.perform(post("/auth/mfa/enroll").principal(session)).andExpect(status().isOk());
        mockMvc.perform(post("/auth/mfa/verify-enrollment").principal(session).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"code\":\"123456\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void readOnly_aProviderTheSecondFactorGateRefusesCanEnrol() throws Exception {
        readOnly();
        when(providerMfaGate.isProviderUser(USER_ID, USERNAME)).thenReturn(true);
        when(providerMfaGate.secondFactorPresented(any())).thenReturn(false);
        var result = new MfaService.MfaEnrollmentResult(UUID.randomUUID(), "S", "otpauth://x", "data:x", List.of("A"), false);
        when(mfaService.enrollTotp(any(User.class), any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(result);

        mockMvc.perform(post("/auth/mfa/enroll")).andExpect(status().isOk());
    }

    @Test
    void readOnly_aProviderWithTheFactorAlreadyIsNotBlocked_soItsChangeIsOptional() throws Exception {
        readOnly();
        when(providerMfaGate.isProviderUser(USER_ID, USERNAME)).thenReturn(true);
        when(providerMfaGate.secondFactorPresented(any())).thenReturn(true);

        mockMvc.perform(post("/auth/mfa/enroll")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void outsideReadOnly_nothingChanges() throws Exception {
        when(downtimeStateService.snapshot()).thenReturn(
            com.example.hms.security.DowntimeStateService.DowntimeSnapshot.NORMAL);
        var result = new MfaService.MfaEnrollmentResult(UUID.randomUUID(), "S", "otpauth://x", "data:x", List.of("A"), false);
        when(mfaService.enrollTotp(any(User.class), any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(result);

        mockMvc.perform(post("/auth/mfa/enroll")).andExpect(status().isOk());
    }

    // ── Enroll ──

    // ── QA r64: the user removes their own authenticator ──

    @Test
    void removeOwn_passesTheStepUpCodeAndAnswersInTheReadersLanguage() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/auth/mfa")
                    .header("X-Mfa-Token", "123456").header("Accept-Language", "fr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("deux étapes")));
        org.mockito.Mockito.verify(mfaResetService).removeOwn(any(User.class), any(), org.mockito.ArgumentMatchers.eq("123456"));
    }

    @Test
    void removeOwn_isRefusedInReadOnlyModeBeforeAnyCodeIsChecked() throws Exception {
        readOnly();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/auth/mfa")
                    .header("X-Mfa-Token", "123456"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(mfaResetService);
    }

    @Test
    void enroll_returnsSecretAndBackupCodes() throws Exception {
        var result = new MfaService.MfaEnrollmentResult(
                UUID.randomUUID(), "BASE32SECRET", "otpauth://totp/HMS:doctor@hms.com?secret=BASE32SECRET",
                "data:image/png;base64,fake",
                List.of("AAAA1111", "BBBB2222"), false);

        when(mfaService.enrollTotp(any(User.class), any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(result);

        mockMvc.perform(post("/auth/mfa/enroll"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value("BASE32SECRET"))
                .andExpect(jsonPath("$.otpauthUri").isNotEmpty())
                .andExpect(jsonPath("$.backupCodes").isArray())
                .andExpect(jsonPath("$.backupCodes.length()").value(2));
    }

    // ── Verify Enrollment ──

    @Test
    void verifyEnrollment_validCode_returnsSuccess() throws Exception {
        when(mfaService.verifyEnrollment(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.eq("123456"), any()))
                .thenReturn(true);

        mockMvc.perform(post("/auth/mfa/verify-enrollment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Two-step verification is set up."));
    }

    @Test
    void verifyEnrollment_aWrongCodeIsRefusedInTheReadersLanguage() throws Exception {
        // QA D911 (re-test 3): the refusal stayed "Invalid TOTP code." in every
        // language, and /profile shows it as it is.
        when(mfaService.verifyEnrollment(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.eq("000000"), any()))
                .thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify-enrollment")
                        .header("Accept-Language", "fr")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                    "Ce code n’a pas été accepté. Saisissez le code actuel de votre application d’authentification."));
    }

    @Test
    void verifyEnrollment_answersInTheReadersLanguage() throws Exception {
        // QA D911: the success message came back in English whatever the reader's language.
        when(mfaService.verifyEnrollment(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.eq("123456"), any()))
                .thenReturn(true);

        mockMvc.perform(post("/auth/mfa/verify-enrollment")
                        .header("Accept-Language", "fr")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("La vérification en deux étapes est configurée."));
    }

    @Test
    void verifyEnrollment_invalidCode_returnsBadRequest() throws Exception {
        when(mfaService.verifyEnrollment(org.mockito.ArgumentMatchers.eq(USER_ID), org.mockito.ArgumentMatchers.eq("000000"), any()))
                .thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify-enrollment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("That code was not accepted. Enter the current code from your authenticator app."));
    }

    // ── Status ──

    @Test
    void status_returnsMfaEnabled() throws Exception {
        when(mfaService.isMfaEnabled(USER_ID)).thenReturn(true);

        mockMvc.perform(get("/auth/mfa/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(true));
    }

    @Test
    void status_returnsMfaDisabled() throws Exception {
        when(mfaService.isMfaEnabled(USER_ID)).thenReturn(false);

        mockMvc.perform(get("/auth/mfa/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnabled").value(false));
    }

    // ── Verify Login (MFA challenge) ──


    /** A current TOTP code of time-step 42, which this sign-in can still claim. */
    private void currentTotp(String code) {
        when(mfaService.currentTotpStep(USER_ID, code)).thenReturn(OptionalLong.of(42L));
        when(mfaService.claimTotpStep(USER_ID, 42L)).thenReturn(true);
    }

    @Test
    void verifyMfa_validCode_returnsFullJwt() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        currentTotp("654321");
        when(assignmentRepository.findByUser_IdAndActiveTrue(USER_ID)).thenReturn(List.of());
        // The tokens minted after a verified code carry the second factor (AC-13).
        when(jwtTokenProvider.generateAccessToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("access-jwt");
        when(jwtTokenProvider.generateRefreshToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("refresh-jwt");
        when(jwtTokenProvider.resolvePreferredRole(any())).thenReturn("ROLE_DOCTOR");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access-jwt"))
                .andExpect(jsonPath("$.refreshToken").value("refresh-jwt"));
        // The sign-in is complete: the password-failure count is cleared, as without a challenge.
        verify(loginAttemptService).resetAttempts(USER_ID);
    }

    @Test
    void verifyMfa_keepsTheRolePickedAtLogin() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-pick")).thenReturn(true);
        claimable("mfa-tok-pick");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-pick")).thenReturn(USERNAME);
        when(jwtTokenProvider.mfaTokenSelectedRoles("mfa-tok-pick")).thenReturn(Optional.of(List.of("ROLE_LAB_SCIENTIST")));
        holds("ROLE_PROVIDER_ADMIN", "ROLE_LAB_SCIENTIST");
        currentTotp("654321");
        when(assignmentRepository.findByUser_IdAndActiveTrue(USER_ID))
                .thenReturn(List.of(assignment("PROVIDER_ADMIN"), assignment("LAB_SCIENTIST")));
        when(jwtTokenProvider.generateAccessToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("access-jwt");
        when(jwtTokenProvider.generateRefreshToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("refresh-jwt");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-pick\",\"code\":\"654321\"}"))
                .andExpect(status().isOk());

        var minted = org.mockito.ArgumentCaptor.forClass(TokenUserDescriptor.class);
        verify(jwtTokenProvider).generateAccessToken(minted.capture(), notNull(), any());
        org.assertj.core.api.Assertions.assertThat(minted.getValue().roles()).containsExactly("ROLE_LAB_SCIENTIST");
    }

    @Test
    void sessionRoles_aChallengeCarryingNoRole_opensNoSession() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-none")).thenReturn(true);
        claimable("mfa-tok-none");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-none")).thenReturn(USERNAME);
        when(jwtTokenProvider.mfaTokenSelectedRoles("mfa-tok-none")).thenReturn(Optional.of(List.of()));
        holds("ROLE_DOCTOR", "ROLE_HOSPITAL_ADMIN");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-none\",\"code\":\"654321\"}"))
                .andExpect(status().isForbidden());

        // Refused before any code is reserved or checked, and nothing is minted.
        verify(mfaService, never()).reserveCodeAttempt(any());
        verify(jwtTokenProvider, never()).generateAccessToken(any(TokenUserDescriptor.class), any(), any());
        verify(jwtTokenProvider, never()).generateRefreshToken(any(TokenUserDescriptor.class), any(), any());
    }

    @Test
    void verifyMfa_honoursARoleTheLoginOfferedThroughExpansion() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-sa")).thenReturn(true);
        claimable("mfa-tok-sa");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-sa")).thenReturn(USERNAME);
        when(jwtTokenProvider.mfaTokenSelectedRoles("mfa-tok-sa")).thenReturn(Optional.of(List.of("ROLE_HOSPITAL_ADMIN")));
        // Stored: super-admin only. The login offered HOSPITAL_ADMIN through RoleExpansion.
        holds("ROLE_SUPER_ADMIN");
        currentTotp("654321");
        when(jwtTokenProvider.generateAccessToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("access-jwt");
        when(jwtTokenProvider.generateRefreshToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("refresh-jwt");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-sa\",\"code\":\"654321\"}"))
                .andExpect(status().isOk());

        var minted = org.mockito.ArgumentCaptor.forClass(TokenUserDescriptor.class);
        verify(jwtTokenProvider).generateAccessToken(minted.capture(), notNull(), any());
        org.assertj.core.api.Assertions.assertThat(minted.getValue().roles()).containsExactly("ROLE_HOSPITAL_ADMIN");
    }

    @Test
    void verifyMfa_aRolePickedThenRevoked_isNotMinted() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-gone")).thenReturn(true);
        claimable("mfa-tok-gone");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-gone")).thenReturn(USERNAME);
        when(jwtTokenProvider.mfaTokenSelectedRoles("mfa-tok-gone")).thenReturn(Optional.of(List.of("ROLE_HOSPITAL_ADMIN")));
        holds("ROLE_DOCTOR");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-gone\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized());
        verify(jwtTokenProvider, never())
                .generateAccessToken(any(TokenUserDescriptor.class), any(), any());
        // Refused before anything was reserved or spent: the code stays usable after a fresh sign-in.
        verify(mfaService, never()).reserveCodeAttempt(any());
        verify(tokenBlacklistService, never()).claim(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void verifyMfa_anUnreadableChallenge_isRefusedBeforeAnythingIsSpent() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-late")).thenReturn(true);
        claimable("mfa-tok-late");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-late")).thenReturn(USERNAME);
        when(jwtTokenProvider.mfaTokenSelectedRoles("mfa-tok-late")).thenReturn(Optional.empty());

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-late\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                // an expired challenge is not reported as a revoked role
                .andExpect(jsonPath("$.message").value("This verification step has expired. Sign in again."));
        verify(mfaService, never()).reserveCodeAttempt(any());
    }

    private static com.example.hms.model.UserRoleHospitalAssignment assignment(String role) {
        com.example.hms.model.Role r = new com.example.hms.model.Role();
        r.setCode(role);
        r.setName(role);
        com.example.hms.model.UserRoleHospitalAssignment a = new com.example.hms.model.UserRoleHospitalAssignment();
        a.setRole(r);
        a.setActive(true);
        return a;
    }

    @Test
    void verifyMfa_invalidMfaToken_returns401() throws Exception {
        when(jwtTokenProvider.isMfaToken("expired-token")).thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"expired-token\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("This verification step has expired. Sign in again."));
    }

    @Test
    void verifyMfa_invalidCode_returns401() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.matchingBackupCode(USER_ID, "999999")).thenReturn(Optional.empty());

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"999999\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("That code was not accepted. Enter the current code from your authenticator app, or an unused backup code."));
    }

    @Test
    void verifyMfa_backupCode_succeeds() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        UUID backupId = UUID.randomUUID();
        when(mfaService.matchingBackupCode(USER_ID, "BACKUP01")).thenReturn(Optional.of(backupId));
        when(mfaService.spendBackupCode(backupId)).thenReturn(true);
        when(assignmentRepository.findByUser_IdAndActiveTrue(USER_ID)).thenReturn(List.of());
        // The tokens minted after a verified code carry the second factor (AC-13).
        when(jwtTokenProvider.generateAccessToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("access-jwt");
        when(jwtTokenProvider.generateRefreshToken(any(TokenUserDescriptor.class), notNull(), any())).thenReturn("refresh-jwt");
        when(jwtTokenProvider.resolvePreferredRole(any())).thenReturn("ROLE_DOCTOR");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"BACKUP01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access-jwt"));
        verify(backupNotice).notifyUsed(any(User.class));
    }

    @Test
    void verifyMfa_aSupportSessionThatCannotBeEnded_answers503_andSpendsNothing() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        UUID backupId = UUID.randomUUID();
        when(mfaService.matchingBackupCode(USER_ID, "BACKUP01")).thenReturn(Optional.of(backupId));
        when(supportImpersonationService.endForImpersonator(org.mockito.ArgumentMatchers.eq(USER_ID), any()))
                .thenThrow(new com.example.hms.exception.SupportSessionNotEndedException(
                        new IllegalStateException("blacklist store down")));

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"BACKUP01\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        // Nothing spent: the challenge, the backup code and the TOTP step are all still usable.
        verify(tokenBlacklistService, never()).claim(any(), anyLong());
        verify(mfaService, never()).spendBackupCode(any());
        verify(mfaService, never()).claimTotpStep(any(), anyLong());
        verify(userCredentialLifecycleService, never()).recordSuccessfulLogin(any());
    }

    @Test
    void verifyMfa_aRightCodeAnswered503_givesBackItsAttempt_andKeepsTheCount() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.currentTotpStep(USER_ID, "654321")).thenReturn(OptionalLong.of(42L));
        when(supportImpersonationService.endForImpersonator(org.mockito.ArgumentMatchers.eq(USER_ID), any()))
                .thenThrow(new com.example.hms.exception.SupportSessionNotEndedException(
                        new IllegalStateException("blacklist store down")));

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isServiceUnavailable());
        // The attempt reserved for this right code is given back (the counter is
        // where it was), and nothing else: earlier wrong codes still count.
        verify(mfaService).reserveCodeAttempt(USER_ID);
        verify(mfaService).releaseCodeAttempt(USER_ID);
        verify(mfaService, never()).clearCodeAttempts(any());
    }

    // ── The challenge token is single-use ──

    @Test
    void verifyMfa_spentChallenge_returns401_beforeAnyCodeIsTried() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123")).thenReturn("jti-1");
        when(tokenBlacklistService.isBlacklisted("jti-1")).thenReturn(true);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("This verification step has expired. Sign in again."));
        verifyNoInteractions(mfaService);
    }

    @Test
    void verifyMfa_challengeIssuedBeforeAForceLogout_returns401() throws Exception {
        java.util.Date issuedAt = new java.util.Date();
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getIssuedAt("mfa-tok-123")).thenReturn(issuedAt);
        when(globalSessionRevocationService.revokesFresh(issuedAt)).thenReturn(true);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(mfaService);
    }

    /** The challenge has a jti, and this verify is the one that claims it. */
    private java.util.Date claimable(String challenge) {
        java.util.Date exp = new java.util.Date(System.currentTimeMillis() + 300_000);
        when(jwtTokenProvider.getJtiFromToken(challenge)).thenReturn("jti-1");
        when(jwtTokenProvider.getExpiration(challenge)).thenReturn(exp);
        when(tokenBlacklistService.claim("jti-1", exp.getTime())).thenReturn(true);
        return exp;
    }

    @Test
    void verifyMfa_success_spendsTheChallenge() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        java.util.Date exp = claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        currentTotp("654321");
        when(assignmentRepository.findByUser_IdAndActiveTrue(USER_ID)).thenReturn(List.of());
        when(jwtTokenProvider.resolvePreferredRole(any())).thenReturn("ROLE_DOCTOR");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isOk());
        verify(tokenBlacklistService).claim("jti-1", exp.getTime());
    }

    @Test
    void verifyMfa_wrongCode_doesNotSpendTheChallenge() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123")).thenReturn("jti-1");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"999999\"}"))
                .andExpect(status().isUnauthorized());
        verify(tokenBlacklistService, never())
                .claim(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void verifyMfa_aChallengeAnotherVerifyClaimedFirst_mintsNothing() throws Exception {
        java.util.Date exp = new java.util.Date(System.currentTimeMillis() + 300_000);
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123")).thenReturn("jti-1");
        when(jwtTokenProvider.getExpiration("mfa-tok-123")).thenReturn(exp);
        when(tokenBlacklistService.claim("jti-1", exp.getTime())).thenReturn(false);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        currentTotp("654321");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized());
        verify(jwtTokenProvider, never()).generateAccessToken(any(TokenUserDescriptor.class), any(), any());
    }

    @Test
    void verifyMfa_aLostClaim_spendsNoBackupCodeAndRecordsNoTotpUse() throws Exception {
        java.util.Date exp = new java.util.Date(System.currentTimeMillis() + 300_000);
        UUID backupId = UUID.randomUUID();
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123")).thenReturn("jti-1");
        when(jwtTokenProvider.getExpiration("mfa-tok-123")).thenReturn(exp);
        when(tokenBlacklistService.claim("jti-1", exp.getTime())).thenReturn(false);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.matchingBackupCode(USER_ID, "12345678")).thenReturn(Optional.of(backupId));

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"12345678\"}"))
                .andExpect(status().isUnauthorized());

        verify(mfaService, never()).spendBackupCode(any());
        verify(mfaService, never()).claimTotpStep(any(), anyLong());
        verifyNoInteractions(backupNotice);
    }

    @Test
    void verifyMfa_aBackupCodeSpentByAnotherRequestInBetween_signsNobodyIn() throws Exception {
        UUID backupId = UUID.randomUUID();
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.matchingBackupCode(USER_ID, "12345678")).thenReturn(Optional.of(backupId));
        when(mfaService.spendBackupCode(backupId)).thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"12345678\"}"))
                .andExpect(status().isUnauthorized())
                // The challenge is spent: "invalid code" would invite a retry that cannot work.
                .andExpect(jsonPath("$.message").value("That code was just used. Sign in again."));
        verify(jwtTokenProvider, never()).generateAccessToken(any(TokenUserDescriptor.class), any(), any());
    }

    // ── Round 4: replay and the per-user budget ──

    @Test
    void verifyMfa_aTotpCodeAlreadyAccepted_signsNobodyIn() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.currentTotpStep(USER_ID, "654321")).thenReturn(OptionalLong.of(42L));
        when(mfaService.claimTotpStep(USER_ID, 42L)).thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("That code was just used. Sign in again."));
        verify(jwtTokenProvider, never()).generateAccessToken(any(TokenUserDescriptor.class), any(), any());
    }

    @Test
    void verifyMfa_theUsersWrongCodeBudgetSpent_429_beforeAnyCodeIsChecked() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        when(mfaService.reserveCodeAttempt(USER_ID)).thenReturn(false);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isTooManyRequests());
        verify(mfaService, never()).currentTotpStep(any(), any());
        verify(mfaService, never()).matchingBackupCode(any(), any());
        verify(tokenBlacklistService, never()).claim(any(), anyLong());
    }

    @Test
    void verifyMfa_success_clearsTheWrongCodeCount() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        claimable("mfa-tok-123");
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        currentTotp("654321");
        when(assignmentRepository.findByUser_IdAndActiveTrue(USER_ID)).thenReturn(List.of());
        when(jwtTokenProvider.resolvePreferredRole(any())).thenReturn("ROLE_DOCTOR");

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isOk());
        verify(mfaService).clearCodeAttempts(USER_ID);
    }

    @Test
    void verifyMfa_aWrongCode_keepsTheWrongCodeCount() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"999999\"}"))
                .andExpect(status().isUnauthorized());
        verify(mfaService).reserveCodeAttempt(USER_ID);
        verify(mfaService, never()).clearCodeAttempts(any());
    }

    @Test
    void verifyMfa_aChallengeThatExpiresWhileTheCodeIsChecked_is401_not500() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getUsernameFromJWT("mfa-tok-123")).thenReturn(USERNAME);
        currentTotp("654321");
        // isSpentOrRevoked read it fine; by the claim, it has expired.
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123"))
                .thenReturn(null)
                .thenThrow(new io.jsonwebtoken.ExpiredJwtException(null, null, "expired"));

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("This verification step has expired. Sign in again."));
    }

    @Test
    void verifyMfa_aChallengeThatExpiresBeforeTheSpentCheck_is401_not500() throws Exception {
        when(jwtTokenProvider.isMfaToken("mfa-tok-123")).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken("mfa-tok-123"))
                .thenThrow(new io.jsonwebtoken.ExpiredJwtException(null, null, "expired"));

        mockMvc.perform(post("/auth/mfa/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mfaToken\":\"mfa-tok-123\",\"code\":\"654321\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("This verification step has expired. Sign in again."));
    }
}
