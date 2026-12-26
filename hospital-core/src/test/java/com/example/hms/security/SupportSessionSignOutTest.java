package com.example.hms.security;

import com.example.hms.controller.AuthController;
import com.example.hms.controller.support.AuthControllerProperties;
import com.example.hms.controller.support.AuthNotificationFacade;
import com.example.hms.enums.AuditEventType;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.AuthBootstrapService;
import com.example.hms.service.MfaService;
import com.example.hms.service.PasswordHistoryService;
import com.example.hms.service.SupportImpersonationService;
import com.example.hms.service.UserCredentialLifecycleService;
import com.example.hms.service.UserService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Signing out and support sessions. A support session is the super admin's:
 * signing out of it ends it at that moment, under the super admin's identity,
 * and nothing of the target account is recorded as the target's act or
 * touched. A support session started from a session that signs out (or still
 * starting then) ends with it. The impersonator comes from the verified token.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = AuthController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
@Import({AuthControllerProperties.class, IdleSessionRefreshIntegrationTest.LocalIdle.class})
@TestPropertySource(properties = {
    "app.mfa.required-roles=",
    "app.frontend.base-url=https://localhost",
})
class SupportSessionSignOutTest {

    private static final String SUPPORT_TOKEN = "support.jwt";
    private static final String ADMIN_ACCESS = "admin-access.jwt";
    private static final String ADMIN_REFRESH = "admin-refresh.jwt";

    private static MessageSource previousMessageSource;

    @BeforeAll
    static void messageBundles() {
        previousMessageSource = (MessageSource)
            ReflectionTestUtils.getField(com.example.hms.utility.MessageUtil.class, "messageSource");
        var source = new ResourceBundleMessageSource();
        source.setBasenames(Arrays.stream(com.example.hms.config.MessageBundles.basenames())
            .map(b -> b.substring("classpath:".length())).toArray(String[]::new));
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        com.example.hms.utility.MessageUtil.setMessageSource(source);
    }

    @AfterAll
    static void restoreMessageSource() {
        com.example.hms.utility.MessageUtil.setMessageSource(previousMessageSource);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private IdleSessionGate idleSessionGate;

    @MockitoBean private UserRepository userRepository;
    @MockitoBean private UserRoleHospitalAssignmentRepository assignmentRepository;
    @MockitoBean private com.example.hms.repository.StaffRepository staffRepository;
    @MockitoBean private AuthenticationManager authenticationManager;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private AuthNotificationFacade authNotificationFacade;
    @MockitoBean private UserService userService;
    @MockitoBean private UserCredentialLifecycleService userCredentialLifecycleService;
    @MockitoBean private TokenBlacklistService tokenBlacklistService;
    @MockitoBean private GlobalSessionRevocationService globalSessionRevocationService;
    @MockitoBean private ImpersonationSessionTracker impersonationSessionTracker;
    @MockitoBean private LoginAttemptService loginAttemptService;
    @MockitoBean private AuditEventLogService auditEventLogService;
    @MockitoBean private PasswordHistoryService passwordHistoryService;
    @MockitoBean private MfaService mfaService;
    @MockitoBean private WsTicketService wsTicketService;
    @MockitoBean private RefreshTokenCookieService refreshTokenCookieService;
    @MockitoBean private AuthBootstrapService authBootstrapService;
    @MockitoBean private com.example.hms.security.provider.ProviderMfaGate providerMfaGate;
    @MockitoBean private SupportImpersonationService supportImpersonationService;

    private User admin;
    private User target;
    private ImpersonationContext verified;
    /** The impersonator each audit row was written under (the request-scoped context at that moment). */
    private final List<Optional<ImpersonationContext>> contextAtEachRow = new java.util.ArrayList<>();
    /** The single-use keys claimed so far: the store's {@link TokenBlacklistService#claim}. */
    private final java.util.Set<String> signedOutBefore = new java.util.HashSet<>();

    @BeforeEach
    void aSuperAdminInASupportSession() {
        contextAtEachRow.clear();
        admin = new User();
        admin.setId(UUID.randomUUID());
        admin.setUsername("root.admin");
        admin.setActive(true);
        target = new User();
        target.setId(UUID.randomUUID());
        target.setUsername("target.doctor");
        target.setActive(true);
        verified = ImpersonationContext.of(admin.getId(), admin.getUsername());

        when(userRepository.findByUsername(admin.getUsername())).thenReturn(Optional.of(admin));
        when(userRepository.findByUsername(target.getUsername())).thenReturn(Optional.of(target));
        when(userRepository.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(userRepository.findById(target.getId())).thenReturn(Optional.of(target));

        when(jwtTokenProvider.getExpiration(anyString())).thenReturn(new Date(4_102_444_800_000L));
        when(jwtTokenProvider.getRefreshTokenExpirationMs()).thenReturn(172_800_000L);

        // The support-session token: the target is its subject, the super admin its impersonator.
        when(jwtTokenProvider.getJtiFromToken(SUPPORT_TOKEN)).thenReturn("support-jti");
        when(jwtTokenProvider.getUsernameFromJWT(SUPPORT_TOKEN)).thenReturn(target.getUsername());
        when(jwtTokenProvider.extractImpersonationContext(SUPPORT_TOKEN)).thenReturn(Optional.of(verified));
        when(jwtTokenProvider.getSessionId(SUPPORT_TOKEN)).thenReturn(null);

        // The super admin's own tokens.
        when(jwtTokenProvider.getJtiFromToken(ADMIN_ACCESS)).thenReturn("admin-access-jti");
        when(jwtTokenProvider.getUsernameFromJWT(ADMIN_ACCESS)).thenReturn(admin.getUsername());
        when(jwtTokenProvider.extractImpersonationContext(ADMIN_ACCESS)).thenReturn(Optional.empty());
        when(jwtTokenProvider.getSessionId(ADMIN_ACCESS)).thenReturn("sid-admin");
        when(jwtTokenProvider.validateToken(ADMIN_REFRESH)).thenReturn(true);
        when(jwtTokenProvider.getJtiFromToken(ADMIN_REFRESH)).thenReturn("admin-refresh-jti");
        when(jwtTokenProvider.getUsernameFromJWT(ADMIN_REFRESH)).thenReturn(admin.getUsername());
        when(jwtTokenProvider.getSessionId(ADMIN_REFRESH)).thenReturn("sid-admin");
        when(refreshTokenCookieService.read(any())).thenReturn(ADMIN_REFRESH);
        signedOutBefore.clear();
        when(tokenBlacklistService.claim(anyString(), anyLong()))
            .thenAnswer(call -> signedOutBefore.add(call.getArgument(0)));

        doAnswer(call -> {
            contextAtEachRow.add(ImpersonationContextHolder.get());
            return null;
        }).when(auditEventLogService).logEvent(any());
    }

    private void signOut(String bearer) throws Exception {
        signOut(bearer, status().isOk());
    }

    private void signOut(String bearer, org.springframework.test.web.servlet.ResultMatcher answer) throws Exception {
        var request = post("/auth/logout").contentType(MediaType.APPLICATION_JSON).content("{}");
        if (bearer != null) request = request.header("Authorization", "Bearer " + bearer);
        mockMvc.perform(request).andExpect(answer);
    }

    private List<AuditEventRequestDTO> auditRows() {
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, atLeastOnce()).logEvent(rows.capture());
        return rows.getAllValues();
    }

    @Test
    @DisplayName("sign-out in a support session: the sign-out row is the super admin's, never the target's")
    void theSignOutRowBelongsToTheSuperAdmin() throws Exception {
        signOut(SUPPORT_TOKEN);

        List<AuditEventRequestDTO> rows = auditRows();
        List<AuditEventRequestDTO> signOuts = rows.stream()
            .filter(row -> row.getEventType() == AuditEventType.LOGOUT).toList();
        assertThat(signOuts).hasSize(1);
        assertThat(signOuts.getFirst().getUserId()).isEqualTo(admin.getId());
        assertThat(signOuts.getFirst().getUserName()).isEqualTo(admin.getUsername());
        // No row of this sign-out names the target as its actor.
        assertThat(rows).noneMatch(row -> target.getId().equals(row.getUserId())
            || target.getUsername().equals(row.getUserName()));
        // Every row was written under the impersonator read from the verified token.
        assertThat(contextAtEachRow).isNotEmpty().allSatisfy(context ->
            assertThat(context).contains(verified));
        assertThat(ImpersonationContextHolder.isImpersonating())
            .as("the request-scoped context does not outlive the request").isFalse();
    }

    @Test
    @DisplayName("sign-out in a support session: the support session ends at that moment, its token revoked first")
    void theSupportSessionEndsAtSignOut() throws Exception {
        signOut(SUPPORT_TOKEN);

        InOrder order = inOrder(tokenBlacklistService, supportImpersonationService, auditEventLogService);
        order.verify(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());
        order.verify(supportImpersonationService).endSignedOut(verified, target.getUsername(), "support-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
        order.verify(auditEventLogService, atLeastOnce()).logEvent(any());
    }

    @Test
    @DisplayName("sign-out in a support session: the super admin's own session is closed, the target's left alone")
    void theSuperAdminsOwnSessionIsClosedAndTheTargetsUntouched() throws Exception {
        signOut(SUPPORT_TOKEN);

        // The refresh cookie is the super admin's: revoked with its whole sign-in session.
        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
        verify(tokenBlacklistService).revokeSession(eq("sid-admin"), anyLong());
        // The target account: no device purged, no idle window read, written or cleared.
        verify(userRepository, never()).purgeMobileDevices(target.getId());
        verify(userRepository).purgeMobileDevices(admin.getId());
        assertThat(idleSessionGate.shouldReject(target.getId(), List.of()))
            .as("no window was opened for the target").isTrue();
    }

    @Test
    @DisplayName("an impersonator the token does not verify is no impersonator: nothing is ended in anybody's name")
    void aMalformedSupportTokenEndsNothing() throws Exception {
        when(jwtTokenProvider.extractImpersonationContext(SUPPORT_TOKEN))
            .thenThrow(new BadCredentialsException("Malformed support-session claims."));

        signOut(SUPPORT_TOKEN);

        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
        verify(userRepository, never()).purgeMobileDevices(target.getId());
        verify(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());
        // The token names nobody: no row of the sign-out is the target's.
        assertThat(auditRows()).noneMatch(row -> target.getId().equals(row.getUserId())
            || target.getUsername().equals(row.getUserName()));
        assertThat(ImpersonationContextHolder.isImpersonating()).isFalse();
    }

    @Test
    @DisplayName("a support token whose session already ended ends nothing again and is nobody's sign-out by itself")
    void anAlreadyEndedSupportTokenEndsNothingTwice() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti")).thenReturn(true);
        when(refreshTokenCookieService.read(any())).thenReturn(null);

        signOut(SUPPORT_TOKEN);

        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
        verify(userRepository, never()).purgeMobileDevices(any());
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeast(0)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).noneMatch(row -> row.getEventType() == AuditEventType.LOGOUT);
    }

    @Test
    @DisplayName("R116 RT1-L3: a second sign-out with a token already revoked writes no further « token revoked » row")
    void aSecondSignOutWithADeadTokenRecordsNoRevocation() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti")).thenReturn(true);
        when(tokenBlacklistService.isBlacklisted("admin-access-jti")).thenReturn(true);
        when(tokenBlacklistService.isBlacklisted("admin-refresh-jti")).thenReturn(true);
        when(tokenBlacklistService.isSessionRevoked("sid-admin")).thenReturn(true);

        signOut(SUPPORT_TOKEN);
        signOut(ADMIN_ACCESS);

        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeast(0)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).noneMatch(row -> row.getEventType() == AuditEventType.TOKEN_REVOKED);
        verify(tokenBlacklistService, never()).blacklist(eq("admin-access-jti"), anyLong());
    }

    @Test
    @DisplayName("a request value naming an impersonator is ignored: an ordinary sign-out stays the caller's own")
    void theImpersonatorIsNeverReadFromTheRequest() throws Exception {
        mockMvc.perform(post("/auth/logout").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + ADMIN_ACCESS)
                .header("X-Impersonator-User-Id", target.getId().toString())
                .param("impersonatorUserId", target.getId().toString())
                .content("{\"impersonatorUserId\":\"" + target.getId() + "\"}"))
            .andExpect(status().isOk());

        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
        assertThat(contextAtEachRow).isNotEmpty().allSatisfy(context -> assertThat(context).isEmpty());
        List<AuditEventRequestDTO> signOuts = auditRows().stream()
            .filter(row -> row.getEventType() == AuditEventType.LOGOUT).toList();
        assertThat(signOuts).hasSize(1);
        assertThat(signOuts.getFirst().getUserId()).isEqualTo(admin.getId());
    }

    @Test
    @DisplayName("an ordinary sign-out ends the support session started from that session, after revoking it")
    void anOrdinarySignOutEndsTheSupportSessionItStarted() throws Exception {
        signOut(ADMIN_ACCESS);

        InOrder order = inOrder(tokenBlacklistService, supportImpersonationService);
        order.verify(tokenBlacklistService).revokeSession(eq("sid-admin"), anyLong());
        order.verify(tokenBlacklistService).blacklist(eq("admin-access-jti"), anyLong());
        order.verify(supportImpersonationService, atLeastOnce())
            .endForOriginSession("sid-admin", SupportImpersonationService.REASON_SIGNED_OUT);
        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a sign-out with an expired bearer still ends the support session of the refresh token's session")
    void aSignOutByRefreshTokenAloneEndsTheSupportSessionToo() throws Exception {
        signOut(null);

        verify(tokenBlacklistService).revokeSession(eq("sid-admin"), anyLong());
        verify(supportImpersonationService)
            .endForOriginSession("sid-admin", SupportImpersonationService.REASON_SIGNED_OUT);
    }

    @Test
    @DisplayName("the blacklist store failing mid sign-out leaves no target identity: the super admin's refresh token is still revoked")
    void aFailingBlacklistNamesNoTarget() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(userRepository, never()).purgeMobileDevices(target.getId());
        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
        assertThat(auditRows()).noneMatch(row -> target.getId().equals(row.getUserId())
            || target.getUsername().equals(row.getUserName()));
    }

    @Test
    @DisplayName("a support-session token that cannot be revoked: the sign-out is not answered as done and no end is recorded")
    void aSupportTokenThatCannotBeRevokedIsNotSignedOut() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());

        mockMvc.perform(post("/auth/logout").contentType(MediaType.APPLICATION_JSON).content("{}")
                .header("Authorization", "Bearer " + SUPPORT_TOKEN))
            .andExpect(status().isServiceUnavailable())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.message").value("The support session could not be ended. Try again."));

        // Tried once more before giving up; the session is not recorded as ended (it stays registered).
        verify(tokenBlacklistService, times(2)).blacklist(eq("support-jti"), anyLong());
        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
        // Refused by this instance all the same, until the store takes the write.
        verify(tokenBlacklistService).holdRevocation(eq("support-jti"), anyLong());
        // Nobody's sign-out is recorded as done.
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeast(0)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).noneMatch(row -> row.getEventType() == AuditEventType.LOGOUT);
    }

    @Test
    @DisplayName("a support-session token revoked at the second try: the sign-out goes through")
    void aRevocationThatSucceedsAtTheSecondTrySignsOut() throws Exception {
        doThrow(new IllegalStateException("blacklist store hiccup")).doNothing()
            .when(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());

        signOut(SUPPORT_TOKEN);

        verify(supportImpersonationService).endSignedOut(verified, target.getUsername(), "support-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
        assertThat(auditRows()).anyMatch(row -> row.getEventType() == AuditEventType.LOGOUT);
    }

    @Test
    @DisplayName("a support-session token whose state cannot be read is not answered as signed out")
    void anUnreadableBlacklistIsNotSignedOut() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti"))
            .thenThrow(new IllegalStateException("blacklist store down"));

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
    }

    @Test
    @DisplayName("sign-out in a support session: the impersonator's refresh token that cannot be revoked is not answered as done")
    void anImpersonatorRefreshTokenThatCannotBeRevokedIsNotSignedOut() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(tokenBlacklistService, times(2)).blacklist(eq("admin-refresh-jti"), anyLong());
        verify(tokenBlacklistService).holdRevocation(eq("admin-refresh-jti"), anyLong());
        // The support token itself was revoked once, not a second time as an access token.
        verify(tokenBlacklistService, times(1)).blacklist(eq("support-jti"), anyLong());
        // Trying again needs the refresh cookie: it is kept.
        verify(refreshTokenCookieService, never()).clear(any());
        // The super admin's session that did close is recorded as signed out.
        verify(userRepository).purgeMobileDevices(admin.getId());
        assertThat(auditRows()).anyMatch(row -> row.getEventType() == AuditEventType.LOGOUT
            && admin.getUsername().equals(row.getUserName()));
    }

    @Test
    @DisplayName("S1756-3: the refresh token the store refuses does not leave its sign-in session untried")
    void theSessionIsRevokedWhenTheRefreshTokenCannotBe() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(tokenBlacklistService).holdRevocation(eq("admin-refresh-jti"), anyLong());
        verify(tokenBlacklistService).revokeSession(eq("sid-admin"), anyLong());
        verify(supportImpersonationService, atLeastOnce())
            .endForOriginSession("sid-admin", SupportImpersonationService.REASON_SIGNED_OUT);
    }

    @Test
    @DisplayName("S1756-3: a sign-in session the store refuses is held too, and not recorded as revoked")
    void aSessionThatCannotBeRevokedIsHeld() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).revokeSession(eq("sid-admin"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(tokenBlacklistService, times(2)).revokeSession(eq("sid-admin"), anyLong());
        verify(tokenBlacklistService)
            .holdRevocation(eq(TokenBlacklistService.SESSION_KEY_PREFIX + "sid-admin"), anyLong());
        verify(refreshTokenCookieService, never()).clear(any());
        assertThat(auditRows()).noneMatch(row -> row.getEventDescription() != null
            && row.getEventDescription().startsWith("Session revoked"));
    }

    @Test
    @DisplayName("S1756-1: signing out again while the revocation is held ends the session, with its audit row")
    void aRetryWhileTheRevocationIsHeldEndsTheSession() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti")).thenReturn(true);
        when(tokenBlacklistService.isRevocationHeld("support-jti")).thenReturn(true);
        when(refreshTokenCookieService.read(any())).thenReturn(null);

        signOut(SUPPORT_TOKEN);

        verify(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());
        verify(supportImpersonationService).endSignedOut(verified, target.getUsername(), "support-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
    }

    @Test
    @DisplayName("S1756-1: signing out again while the store is still away is not answered as done")
    void aRetryWhileTheStoreIsStillAwayIsNotDone() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti")).thenReturn(true);
        when(tokenBlacklistService.isRevocationHeld("support-jti")).thenReturn(true);
        when(refreshTokenCookieService.read(any())).thenReturn(null);
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(supportImpersonationService, never()).endSignedOut(any(), any(), any(), any());
    }

    @Test
    @DisplayName("S1756-1: a revoked token whose session is still registered ends it")
    void aRevokedTokenWhoseSessionIsStillRegisteredEndsIt() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti")).thenReturn(true);
        when(refreshTokenCookieService.read(any())).thenReturn(null);
        when(impersonationSessionTracker.get(admin.getId())).thenReturn(Optional.of(
            new ImpersonationSessionTracker.ImpersonationSessionInfo(admin.getId(), target.getId(), "support-jti",
                java.time.Instant.now().plusSeconds(60), "sid-admin")));

        signOut(SUPPORT_TOKEN);

        verify(supportImpersonationService).endSignedOut(verified, target.getUsername(), "support-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
    }

    @Test
    @DisplayName("S1771-3: a store that cannot be read but takes the revocation: a session still registered ends now")
    void anUnreadableStoreThatTakesTheRevocationEndsTheSession() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti"))
            .thenThrow(new IllegalStateException("blacklist store down"));
        when(refreshTokenCookieService.read(any())).thenReturn(null);
        when(impersonationSessionTracker.get(admin.getId())).thenReturn(Optional.of(
            new ImpersonationSessionTracker.ImpersonationSessionInfo(admin.getId(), target.getId(), "support-jti",
                java.time.Instant.now().plusSeconds(60), "sid-admin")));

        signOut(SUPPORT_TOKEN);

        InOrder order = inOrder(tokenBlacklistService, supportImpersonationService);
        order.verify(tokenBlacklistService, atLeastOnce()).blacklist(eq("support-jti"), anyLong());
        order.verify(supportImpersonationService).endSignedOut(verified, target.getUsername(), "support-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
    }

    @Test
    @DisplayName("a store that cannot be read: the token's revocation is held all the same")
    void anUnreadableStoreStillHoldsTheRevocation() throws Exception {
        when(tokenBlacklistService.isBlacklisted("support-jti"))
            .thenThrow(new IllegalStateException("blacklist store down"));
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("support-jti"), anyLong());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(tokenBlacklistService).holdRevocation(eq("support-jti"), anyLong());
    }

    @Test
    @DisplayName("R116-P4-L2: a sign-out sent twice for one session is one row, another session's its own")
    void aRepeatedSignOutIsOneRow() throws Exception {
        signOut(ADMIN_ACCESS);
        signOut(null);
        assertThat(auditRows().stream().filter(row -> row.getEventType() == AuditEventType.LOGOUT)).hasSize(1);

        when(jwtTokenProvider.getSessionId(ADMIN_REFRESH)).thenReturn("sid-next");
        signOut(null);
        assertThat(auditRows().stream().filter(row -> row.getEventType() == AuditEventType.LOGOUT)).hasSize(2);
    }

    @Test
    @DisplayName("R116-P4-L2: a store that cannot say whether the session signed out before still leaves a row")
    void anUnansweredClaimStillLeavesARow() throws Exception {
        when(tokenBlacklistService.claim(anyString(), anyLong()))
            .thenThrow(new IllegalStateException("blacklist store down"));

        signOut(ADMIN_ACCESS);

        assertThat(auditRows()).anyMatch(row -> row.getEventType() == AuditEventType.LOGOUT);
    }

    @Test
    @DisplayName("a support-session sign-out that failed partway is completed by its retry: the super admin's refresh token is refused")
    void aRetryCompletesASignOutThatFailedPartway() throws Exception {
        java.util.Map<String, Long> store = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.Set<String> heldHere = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.concurrent.atomic.AtomicBoolean storeDown = new java.util.concurrent.atomic.AtomicBoolean(true);
        doAnswer(call -> {
            String key = call.getArgument(0);
            // A flapping store: the support token's write goes through, then the store is down.
            if (storeDown.get() && !"support-jti".equals(key)) {
                throw new IllegalStateException("blacklist store down");
            }
            store.put(key, call.getArgument(1));
            return null;
        }).when(tokenBlacklistService).blacklist(anyString(), anyLong());
        doAnswer(call -> heldHere.add(call.getArgument(0)))
            .when(tokenBlacklistService).holdRevocation(anyString(), anyLong());
        when(tokenBlacklistService.isBlacklisted(anyString()))
            .thenAnswer(call -> store.containsKey(call.<String>getArgument(0))
                || heldHere.contains(call.<String>getArgument(0)));

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());
        // Held where it failed, and the cookie kept so the retry can revoke it.
        assertThat(heldHere).contains("admin-refresh-jti");
        verify(refreshTokenCookieService, never()).clear(any());

        // The retry lands on another instance (nothing held there), once the store is back.
        heldHere.clear();
        storeDown.set(false);
        signOut(SUPPORT_TOKEN);
        assertThat(store).containsKey("admin-refresh-jti");

        // The super admin's refresh token mints nothing.
        when(jwtTokenProvider.isRefreshToken(ADMIN_REFRESH)).thenReturn(true);
        mockMvc.perform(post("/auth/token/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + ADMIN_REFRESH + "\"}"))
            .andExpect(status().isUnauthorized());
        verify(jwtTokenProvider, never()).generateAccessToken(any(TokenUserDescriptor.class), any(), any());
    }

    @Test
    @DisplayName("sign-out in a support session whose end cannot be recorded: answered 503, the super admin's sign-out still recorded")
    void aSupportSessionWhoseEndFailsIsNotAnsweredAsDone() throws Exception {
        doThrow(new com.example.hms.exception.SupportSessionNotEndedException(
                new IllegalStateException("blacklist store down")))
            .when(supportImpersonationService).endSignedOut(any(), any(), any(), any());

        signOut(SUPPORT_TOKEN, status().isServiceUnavailable());

        verify(tokenBlacklistService, times(1)).blacklist(eq("support-jti"), anyLong());
        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
        verify(refreshTokenCookieService).clear(any());
        verify(userRepository).purgeMobileDevices(admin.getId());
    }

    @Test
    @DisplayName("a revocation row that cannot be written does not make a support-session sign-out a 503")
    void anAuditFailureIsNotASupportSessionNotEnded() throws Exception {
        doAnswer(call -> {
            AuditEventRequestDTO row = call.getArgument(0);
            if (row.getEventType() == AuditEventType.TOKEN_REVOKED) {
                throw new IllegalStateException("audit store down");
            }
            return null;
        }).when(auditEventLogService).logEvent(any());

        signOut(SUPPORT_TOKEN);

        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
        verify(refreshTokenCookieService).clear(any());
        verify(userRepository).purgeMobileDevices(admin.getId());
    }

    @Test
    @DisplayName("lock-screen lockout whose support session cannot be ended: still the locked answer")
    void aLockoutStaysLockedWhenItsSupportSessionCannotBeEnded() throws Exception {
        when(supportImpersonationService.endForOriginSession(eq("sid-admin"), anyString()))
            .thenThrow(new com.example.hms.exception.SupportSessionNotEndedException(
                new IllegalStateException("blacklist store down")));
        when(loginAttemptService.checkPassword(any(), any())).thenReturn(LoginAttemptService.PasswordCheck.LOCKED);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(admin.getUsername(),
                "jwt", org.springframework.security.core.authority.AuthorityUtils.createAuthorityList("ROLE_SUPER_ADMIN")));
        try {
            mockMvc.perform(post("/auth/verify-password").contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + ADMIN_ACCESS)
                    .content("{\"username\":\"" + admin.getUsername() + "\",\"password\":\"x\"}"))
                .andExpect(status().isLocked());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }

        verify(tokenBlacklistService).blacklist(eq("admin-access-jti"), anyLong());
        verify(supportImpersonationService, atLeastOnce()).endForOriginSession(eq("sid-admin"), anyString());
    }

    @Test
    @DisplayName("an ordinary sign-out whose support session could not be ended is not answered as done")
    void anOrdinarySignOutSaysWhenItsSupportSessionDidNotEnd() throws Exception {
        when(supportImpersonationService.endForOriginSession(eq("sid-admin"), anyString()))
            .thenThrow(new com.example.hms.exception.SupportSessionNotEndedException(
                new IllegalStateException("blacklist store down")));

        signOut(ADMIN_ACCESS, status().isServiceUnavailable());

        // Its own session was revoked all the same.
        verify(tokenBlacklistService, atLeastOnce()).revokeSession(eq("sid-admin"), anyLong());
        verify(tokenBlacklistService).blacklist(eq("admin-access-jti"), anyLong());
        // And its sign-out is recorded: the device purge and the LOGOUT row.
        verify(userRepository).purgeMobileDevices(admin.getId());
        assertThat(auditRows()).anyMatch(row -> row.getEventType() == AuditEventType.LOGOUT
            && admin.getUsername().equals(row.getUserName()));
    }

    @Test
    @DisplayName("an ordinary sign-out with no support session is answered as before when a token cannot be revoked")
    void anOrdinarySignOutIsUnchanged() throws Exception {
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("admin-access-jti"), anyLong());
        doThrow(new IllegalStateException("blacklist store down"))
            .when(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());

        signOut(ADMIN_ACCESS);

        verify(tokenBlacklistService, times(1)).blacklist(eq("admin-access-jti"), anyLong());
        verify(tokenBlacklistService, times(1)).blacklist(eq("admin-refresh-jti"), anyLong());
    }

    @Test
    @DisplayName("the impersonator lookup failing mid sign-out leaves no target identity: the super admin's refresh token is still revoked")
    void aFailingImpersonatorLookupNamesNoTarget() throws Exception {
        when(userRepository.findById(admin.getId())).thenThrow(new IllegalStateException("database down"));

        signOut(SUPPORT_TOKEN);

        verify(userRepository, never()).purgeMobileDevices(target.getId());
        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
        assertThat(auditRows()).noneMatch(row -> target.getId().equals(row.getUserId())
            || target.getUsername().equals(row.getUserName()));
    }

    @Test
    @DisplayName("a failure while recording the end of the support session never stops the sign-out")
    void aFailingEndStillSignsOut() throws Exception {
        doThrow(new IllegalStateException("audit store down"))
            .when(supportImpersonationService).endSignedOut(any(), any(), any(), any());

        signOut(SUPPORT_TOKEN);

        verify(tokenBlacklistService, atLeastOnce()).blacklist(eq("support-jti"), anyLong());
        verify(tokenBlacklistService).blacklist(eq("admin-refresh-jti"), anyLong());
    }
}
