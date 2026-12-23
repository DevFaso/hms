package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.MfaStepUpRefusedException;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationActiveResponseDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationStartRequestDTO;
import com.example.hms.payload.dto.superadmin.ImpersonationStartResponseDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.ImpersonationSessionTracker;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.security.TokenUserDescriptor;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.exception.UnauthorizedException;
import com.example.hms.service.SupportImpersonationService;
import com.example.hms.security.context.ImpersonationContext;
import com.example.hms.security.context.ImpersonationContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("SupportImpersonationServiceImpl")
class SupportImpersonationServiceImplTest {

    private UserRepository userRepository;
    private TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;
    private JwtTokenProvider tokenProvider;
    private MfaService mfaService;
    private AuditEventLogService auditEventLogService;
    private TokenBlacklistService tokenBlacklistService;
    private ImpersonationSessionTracker sessionTracker;
    private SupportImpersonationServiceImpl service;

    private User actor;
    private User target;
    private UUID actorId;
    private UUID targetId;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        tenantRoleAssignmentAccessor = mock(TenantRoleAssignmentAccessor.class);
        tokenProvider = mock(JwtTokenProvider.class);
        mfaService = mock(MfaService.class);
        auditEventLogService = mock(AuditEventLogService.class);
        tokenBlacklistService = mock(TokenBlacklistService.class);
        sessionTracker = new ImpersonationSessionTracker();
        service = new SupportImpersonationServiceImpl(
            userRepository, tenantRoleAssignmentAccessor, tokenProvider,
            mfaService, auditEventLogService, tokenBlacklistService, sessionTracker);
        ReflectionTestUtils.setField(service, "impersonationTtlMs", 1_800_000L);
        ReflectionTestUtils.setField(service, "requireMfaStrict", false);

        actorId = UUID.randomUUID();
        targetId = UUID.randomUUID();
        actor = new User();
        actor.setId(actorId);
        actor.setUsername("super.admin");
        target = new User();
        target.setId(targetId);
        target.setUsername("nurse.alice");

        when(userRepository.findByUsername("super.admin")).thenReturn(Optional.of(actor));
        when(userRepository.findById(targetId)).thenReturn(Optional.of(target));
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId))
            .thenReturn(List.of(assignment("NURSE", "Nurse", true)));
        when(tokenProvider.generateImpersonationAccessToken(any(TokenUserDescriptor.class),
            eq(actorId), eq("super.admin"), anyLong(), any())).thenReturn("impersonation.jwt");
        when(tokenProvider.getJtiFromToken("impersonation.jwt")).thenReturn("imp-jti");
        when(tokenProvider.getJtiFromToken("original.super-admin.jwt")).thenReturn("orig-jti");
        when(tokenProvider.getExpiration("original.super-admin.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));

        // The store's single-use keys, and an audit trail that takes its rows.
        java.util.Set<String> claimed = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        when(tokenBlacklistService.claim(any(), anyLong())).thenAnswer(call -> claimed.add(call.getArgument(0)));
        when(tokenBlacklistService.isBlacklisted(any())).thenAnswer(call -> claimed.contains(call.<String>getArgument(0)));
        when(auditEventLogService.logEvent(any())).thenReturn(new AuditEventLogResponseDTO());

        authenticateSuperAdmin();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
        ImpersonationContextHolder.clear();
    }

    @Test
    @DisplayName("happy path: mints a token and emits IMPERSONATION_STARTED")
    void startMintsTokenAndAudits() {
        when(mfaService.requireStepUp(actorId, "123456", "impersonation start", false)).thenReturn(true);

        ImpersonationStartResponseDTO response = service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("Patient cannot reach their refill queue, validating fix.")
                .build(),
            "123456",
            "original.super-admin.jwt");

        assertThat(response.getAccessToken()).isEqualTo("impersonation.jwt");
        assertThat(response.getImpersonatorUserId()).isEqualTo(actorId);
        assertThat(response.getTargetUsername()).isEqualTo("nurse.alice");
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(1)).logEvent(captor.capture());
        AuditEventRequestDTO event = captor.getValue();
        assertThat(event.getEventType()).isEqualTo(AuditEventType.IMPERSONATION_STARTED);
        assertThat(event.getImpersonatorUserId()).isEqualTo(actorId);
        // The row refers to the account; its sign-in name is read when the row is shown.
        assertThat(event.getSubjectUserId()).isEqualTo(event.getResourceId() == null
            ? null : java.util.UUID.fromString(event.getResourceId()));
        assertThat(event.getResourceName()).isEqualTo(com.example.hms.security.audit.AuditSubjectRef.USERNAME);
        assertThat(event.getEventDescription()).startsWith("Started impersonating {subject-username}. Reason: ")
            .doesNotContain("nurse.alice");
        assertThat(event.getEventDescription()).contains("Patient cannot reach");

        // Closes Copilot review #2: original super-admin token blacklisted.
        verify(tokenBlacklistService, times(1)).blacklist(eq("orig-jti"), anyLong());
        // Closes Copilot review #4: tracker registered so refresh is now blocked.
        assertThat(sessionTracker.hasActive(actorId)).isTrue();
        // The verified TOTP step-up is the second factor the token carries (AC-13).
        verify(tokenProvider).generateImpersonationAccessToken(any(TokenUserDescriptor.class),
            eq(actorId), eq("super.admin"), anyLong(), notNull());
    }

    @Test
    @DisplayName("a target with no active role is refused before the step-up can spend a backup code")
    void targetWithoutRolesRefusedBeforeTheStepUp() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId))
            .thenReturn(List.of(assignment("NURSE", "Nurse", false)));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("debug")
                .build(),
            "12345678",
            "original.super-admin.jwt"))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("support.target.noActiveRole"));
        verify(mfaService, never()).requireStepUp(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @DisplayName("self-impersonation is rejected")
    void selfImpersonationBlocked() {
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(actorId))
            .thenReturn(List.of(assignment("NURSE", "Nurse", true)));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(actorId)
                .reason("oops")
                .build(),
            "irrelevant",
            "original.super-admin.jwt"))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("impersonation.notYourself");
        verify(tokenProvider, never()).generateImpersonationAccessToken(any(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("impersonating another super admin is rejected (anti-collusion)")
    void targetSuperAdminBlocked() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId))
            .thenReturn(List.of(assignment("SUPER_ADMIN", "Super Admin", true)));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("debug")
                .build(),
            "irrelevant",
            "original.super-admin.jwt"))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("support.target.superAdmin"));
        verify(tokenProvider, never()).generateImpersonationAccessToken(any(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("nested impersonation (context already set) is rejected")
    void nestedImpersonationBlocked() {
        ImpersonationContextHolder.set(ImpersonationContext.of(
            UUID.randomUUID(), "another.admin"));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("debug")
                .build(),
            "irrelevant",
            "original.super-admin.jwt"))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("support.session.nested"));
    }

    @Test
    @DisplayName("MFA required when enrolled — the shared step-up refuses (403 + reason), nothing is minted")
    void mfaRequiredWhenEnrolled() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false))
            .thenThrow(new MfaStepUpRefusedException(MfaStepUpRefusedException.Reason.REQUIRED));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("debug")
                .build(),
            null,
            "original.super-admin.jwt"))
            .isInstanceOfSatisfying(MfaStepUpRefusedException.class,
                ex -> assertThat(ex.getCode()).isEqualTo("mfa.stepup.required"));
        // #851's five-argument form (the second-factor instant).
        verify(tokenProvider, never()).generateImpersonationAccessToken(any(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("non-strict mode: unenrolled actor passes through but MFA-bypass is audited")
    void unenrolledNonStrictAuditsBypass() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);

        service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId)
                .reason("emergency support")
                .build(),
            null,
            "original.super-admin.jwt");

        // Two audits: SECURITY_ALERT_TRIGGERED (bypass) + IMPERSONATION_STARTED (boundary)
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(2)).logEvent(captor.capture());
        assertThat(captor.getAllValues())
            .extracting(AuditEventRequestDTO::getEventType)
            .containsExactlyInAnyOrder(
                AuditEventType.SECURITY_ALERT_TRIGGERED,
                AuditEventType.IMPERSONATION_STARTED);
        // No step-up, so no second factor on the token (AC-13).
        verify(tokenProvider).generateImpersonationAccessToken(any(TokenUserDescriptor.class),
            eq(actorId), eq("super.admin"), anyLong(), isNull());
    }

    @Test
    @DisplayName("stop() emits IMPERSONATION_ENDED and reports !impersonating")
    void stopEmitsBoundaryAudit() {
        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        // Active session: subject = target, so emulate that.
        SecurityContextHolder.clearContext();
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("nurse.alice", "n/a"));
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));

        // Pre-condition: tracker has the actor's session registered (start
        // would have done this; we register manually for this isolated stop test).
        sessionTracker.register(actorId, targetId, "imp-jti",
            java.time.Instant.now().plusSeconds(60));
        when(tokenProvider.getExpiration("impersonation.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));

        ImpersonationActiveResponseDTO response = service.stop("impersonation.jwt");

        assertThat(response.isImpersonating()).isFalse();
        assertThat(response.getTargetUsername()).isEqualTo("nurse.alice");
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(1)).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);

        // Closes Copilot review #6: impersonation token blacklisted on stop.
        verify(tokenBlacklistService, times(1)).blacklist(eq("imp-jti"), anyLong());
        // Tracker entry cleared so the original super admin can refresh again.
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("getActive() reflects the holder state")
    void getActiveReflectsHolder() {
        assertThat(service.getActive().isImpersonating()).isFalse();

        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        SecurityContextHolder.clearContext();
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("nurse.alice", "n/a"));
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));

        ImpersonationActiveResponseDTO active = service.getActive();
        assertThat(active.isImpersonating()).isTrue();
        assertThat(active.getImpersonatorUsername()).isEqualTo("super.admin");
        assertThat(active.getTargetUsername()).isEqualTo("nurse.alice");
    }

    @Test
    @DisplayName("start() rejects when actor already has an active session in the cross-process tracker")
    void startRejectsWhenTrackerHasActive() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);
        // First start succeeds.
        service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId).reason("first session").build(),
            null,
            "original.super-admin.jwt");
        assertThat(sessionTracker.hasActive(actorId)).isTrue();

        // Second start (same actor, ImpersonationContextHolder still empty
        // because this is a fresh request) is refused by the tracker check.
        UUID secondTargetId = UUID.randomUUID();
        User secondTarget = new User();
        secondTarget.setId(secondTargetId);
        secondTarget.setUsername("nurse.bob");
        when(userRepository.findById(secondTargetId)).thenReturn(Optional.of(secondTarget));
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(secondTargetId))
            .thenReturn(List.of(assignment("NURSE", "Nurse", true)));

        assertThatThrownBy(() -> service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(secondTargetId).reason("second session attempt").build(),
            null,
            "original.super-admin.jwt"))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("support.session.active"));
    }

    @Test
    @DisplayName("start() with null bearer skips blacklist gracefully (test-call path)")
    void startSwallowsNullBearer() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);

        service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId).reason("test path with no bearer").build(),
            null,
            null);

        // No blacklist call attempted with a null bearer; tracker still
        // registers the session so refresh-blocking behaviour is unchanged.
        verify(tokenBlacklistService, never()).blacklist(any(), anyLong());
        assertThat(sessionTracker.hasActive(actorId)).isTrue();
    }

    @Test
    @DisplayName("start(): the super admin's own token that the store will not take is tried again, then held, and the start goes on")
    void startHoldsTheOriginalTokenWhenTheStoreFails() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);
        doThrow(new IllegalStateException("store down"))
            .when(tokenBlacklistService).blacklist(eq("orig-jti"), anyLong());

        ImpersonationStartResponseDTO response = service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId).reason("store outage").build(),
            null,
            "original.super-admin.jwt");

        assertThat(response.getAccessToken()).isEqualTo("impersonation.jwt");
        verify(tokenBlacklistService, times(2)).blacklist(eq("orig-jti"), anyLong());
        verify(tokenBlacklistService).holdRevocation(eq("orig-jti"), anyLong());
    }

    @Test
    @DisplayName("start(): the super admin's own token revoked at the second try is not held")
    void startRevokesTheOriginalTokenAtTheSecondTry() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);
        doThrow(new IllegalStateException("store hiccup")).doNothing()
            .when(tokenBlacklistService).blacklist(eq("orig-jti"), anyLong());

        service.start(ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId).reason("store hiccup").build(),
            null, "original.super-admin.jwt");

        verify(tokenBlacklistService, times(2)).blacklist(eq("orig-jti"), anyLong());
        verify(tokenBlacklistService, never()).holdRevocation(any(), anyLong());
    }

    @Test
    @DisplayName("start() blacklist failure is swallowed — boundary action still succeeds")
    void startBlacklistFailureSwallowed() {
        when(mfaService.requireStepUp(actorId, null, "impersonation start", false)).thenReturn(false);
        when(tokenProvider.getJtiFromToken("original.super-admin.jwt"))
            .thenThrow(new RuntimeException("token corrupt"));

        ImpersonationStartResponseDTO response = service.start(
            ImpersonationStartRequestDTO.builder()
                .targetUserId(targetId).reason("blacklist fault tolerance").build(),
            null,
            "original.super-admin.jwt");

        // Boundary still succeeds + tracker still registers — a transient
        // blacklist issue must not block a legitimate impersonation.
        assertThat(response.getAccessToken()).isEqualTo("impersonation.jwt");
        assertThat(sessionTracker.hasActive(actorId)).isTrue();
    }

    @Test
    @DisplayName("stop() with null context throws BusinessException")
    void stopWithoutContextRejects() {
        // No ImpersonationContextHolder set — calling stop is a no-op error.
        assertThatThrownBy(() -> service.stop("any-bearer"))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("support.session.missing"));
    }

    @Test
    @DisplayName("endForImpersonator(): ends a tracked session without its token — audited, token blacklisted, entry removed")
    void endForImpersonatorEndsTheTrackedSession() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt);

        assertThat(service.endForImpersonator(actorId, "the portal was reloaded")).isTrue();

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(audit.getValue().getUserId()).isEqualTo(actorId);
        assertThat(audit.getValue().getResourceId()).isEqualTo(targetId.toString());
        assertThat(audit.getValue().getEventDescription()).contains("the portal was reloaded");
        verify(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("endForImpersonator(): an unresolved target is not audited, but the session still ends")
    void endForImpersonatorWithAnUnresolvedTargetStillEnds() {
        UUID goneId = UUID.randomUUID();
        when(userRepository.findById(goneId)).thenReturn(Optional.empty());
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, goneId, "imp-jti", expiresAt);

        assertThat(service.endForImpersonator(actorId, "the portal was reloaded")).isTrue();

        verify(auditEventLogService, never()).logEvent(any());
        verify(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("endForImpersonator(): a token that cannot be revoked — the session is not ended, stays registered, and the caller is told")
    void endForImpersonatorWhenTheBlacklistFails() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt);
        doThrow(new IllegalStateException("store down"))
            .when(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());

        assertThatThrownBy(() -> service.endForImpersonator(actorId, "the super admin signed in again"))
            .isInstanceOf(com.example.hms.exception.SupportSessionNotEndedException.class);

        // Tried once more before giving up.
        verify(tokenBlacklistService, times(2)).blacklist("imp-jti", expiresAt.toEpochMilli());
        verify(auditEventLogService, never()).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).as("the session stays registered").isTrue();
        // The token is refused by this instance until the store takes the write.
        verify(tokenBlacklistService).holdRevocation("imp-jti", expiresAt.toEpochMilli());
    }

    @Test
    @DisplayName("endForImpersonator(): a revocation that succeeds at the second try ends the session")
    void endForImpersonatorWhenTheBlacklistFailsOnce() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt);
        doThrow(new IllegalStateException("store hiccup")).doNothing()
            .when(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());

        assertThat(service.endForImpersonator(actorId, "the super admin signed in again")).isTrue();

        verify(tokenBlacklistService, times(2)).blacklist("imp-jti", expiresAt.toEpochMilli());
        verify(auditEventLogService).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(tokenBlacklistService, never()).holdRevocation(any(), anyLong());
    }

    @Test
    @DisplayName("every way of ending a tracked session is refused alike when its token cannot be revoked")
    void noTrackedEndSucceedsWhenTheBlacklistFails() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt, "sid-origin");
        doThrow(new IllegalStateException("store down"))
            .when(tokenBlacklistService).blacklist(eq("imp-jti"), anyLong());
        ImpersonationContext verified = ImpersonationContext.of(actorId, "super.admin");

        assertThatThrownBy(() -> service.endForImpersonatorToken(actorId, "imp-jti", "dropped"))
            .isInstanceOf(com.example.hms.exception.SupportSessionNotEndedException.class);
        assertThatThrownBy(() -> service.endForOriginSession("sid-origin", "signed out"))
            .isInstanceOf(com.example.hms.exception.SupportSessionNotEndedException.class);

        verify(auditEventLogService, never()).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).isTrue();
        // Refused by this instance all the same until the store takes the write.
        verify(tokenBlacklistService, times(2)).holdRevocation(eq("imp-jti"), anyLong());

        // The sign-out revoked the token it was handed before calling: not revoked a second time,
        // so the end is recorded whatever the store does now.
        service.endSignedOut(verified, "nurse.alice", "imp-jti", "signed out");
        verify(tokenBlacklistService, times(4)).blacklist(eq("imp-jti"), anyLong());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(auditEventLogService, times(1)).logEvent(any());
    }

    @Test
    @DisplayName("stop(): a token that cannot be revoked — no end is recorded, the session stays registered, the caller is told")
    void stopWhenTheBlacklistFails() {
        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        SecurityContextHolder.clearContext();
        SecurityContextHolder.getContext().setAuthentication(
            new TestingAuthenticationToken("nurse.alice", "n/a"));
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(60));
        when(tokenProvider.getJtiFromToken("impersonation.jwt")).thenReturn("imp-jti");
        when(tokenProvider.getExpiration("impersonation.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));
        doThrow(new IllegalStateException("store down"))
            .when(tokenBlacklistService).blacklist(eq("imp-jti"), anyLong());

        assertThatThrownBy(() -> service.stop("impersonation.jwt"))
            .isInstanceOf(com.example.hms.exception.SupportSessionNotEndedException.class);

        verify(tokenBlacklistService, times(2)).blacklist(eq("imp-jti"), anyLong());
        verify(auditEventLogService, never()).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).as("the session stays registered").isTrue();
        verify(tokenBlacklistService).holdRevocation(eq("imp-jti"), anyLong());
    }

    @Test
    @DisplayName("endForImpersonator(): no recorded token id → nothing to blacklist, the session still ends")
    void endForImpersonatorWithoutAJti() {
        sessionTracker.register(actorId, targetId, " ", java.time.Instant.now().plusSeconds(900));

        assertThat(service.endForImpersonator(actorId, "the portal was reloaded")).isTrue();

        verify(tokenBlacklistService, never()).blacklist(any(), anyLong());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("endForImpersonator(): nothing tracked → false, no audit, no blacklist")
    void endForImpersonatorWithoutSessionIsANoOp() {
        assertThat(service.endForImpersonator(actorId, "the super admin signed in again")).isFalse();
        verify(auditEventLogService, never()).logEvent(any());
        verify(tokenBlacklistService, never()).blacklist(any(), anyLong());
    }

    private void authenticateSuperAdmin() {
        TestingAuthenticationToken auth = new TestingAuthenticationToken(
            "super.admin", "n/a", List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private TenantRoleAssignment assignment(String code, String name, boolean active) {
        return new TenantRoleAssignment(null, null, code, name, active, null);
    }

    // ── The session's one role, chosen as at sign-in ──

    private ImpersonationStartRequestDTO request(String role) {
        return ImpersonationStartRequestDTO.builder()
            .targetUserId(targetId)
            .reason("Reproducing a reported screen issue")
            .role(role)
            .build();
    }

    private TokenUserDescriptor minted() {
        ArgumentCaptor<TokenUserDescriptor> descriptor = ArgumentCaptor.forClass(TokenUserDescriptor.class);
        verify(tokenProvider).generateImpersonationAccessToken(descriptor.capture(),
            eq(actorId), eq("super.admin"), anyLong(), any());
        return descriptor.getValue();
    }

    @Test
    @DisplayName("a target with several roles: the session carries the ONE role chosen, never all of them")
    void severalRolesTheChosenOne() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId)).thenReturn(List.of(
            assignment("ROLE_DOCTOR", "ROLE_DOCTOR", true), assignment("ROLE_NURSE", "ROLE_NURSE", true)));

        ImpersonationStartResponseDTO response = service.start(request("role_nurse"), null, "original.super-admin.jwt");

        assertThat(minted().roles()).containsExactly("ROLE_NURSE");
        assertThat(response.getRole()).isEqualTo("ROLE_NURSE");
    }

    @Test
    @DisplayName("a target with several roles and no choice is refused on the role field, before the step-up")
    void severalRolesNoChoiceRefused() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId)).thenReturn(List.of(
            assignment("ROLE_DOCTOR", "ROLE_DOCTOR", true), assignment("ROLE_NURSE", "ROLE_NURSE", true)));

        assertThatThrownBy(() -> service.start(request(null), "123456", "original.super-admin.jwt"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("impersonation.roleRequired");
        verify(mfaService, never()).requireStepUp(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(tokenProvider, never()).generateImpersonationAccessToken(any(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("a role the target cannot sign in with is refused")
    void aRoleNotHeldRefused() {
        assertThatThrownBy(() -> service.start(request("ROLE_HOSPITAL_ADMIN"), "123456", "original.super-admin.jwt"))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("impersonation.roleNotHeld");
        verify(tokenProvider, never()).generateImpersonationAccessToken(any(), any(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("single-role target: no choice needed; the session carries that role, as a code")
    void singleRoleNeedsNoChoice() {
        service.start(request(null), null, "original.super-admin.jwt");

        assertThat(minted().roles()).containsExactly("ROLE_NURSE");
    }

    @Test
    @DisplayName("the roles offered are those the target is offered at sign-in (a surgeon may act as doctor)")
    void selectableRolesAsAtSignIn() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId)).thenReturn(List.of(
            assignment("ROLE_SURGEON", "ROLE_SURGEON", true), assignment("ROLE_PATIENT", "ROLE_PATIENT", true),
            assignment("ROLE_NURSE", "ROLE_NURSE", false)));

        assertThat(service.selectableRoles(targetId))
            .containsExactlyInAnyOrder("ROLE_SURGEON", "ROLE_DOCTOR", "ROLE_PATIENT");
    }

    @Test
    @DisplayName("no roles are offered for a super admin")
    void noRolesForASuperAdmin() {
        when(tenantRoleAssignmentAccessor.findAssignmentsForUser(targetId))
            .thenReturn(List.of(assignment("SUPER_ADMIN", "Super Admin", true)));

        assertThatThrownBy(() -> service.selectableRoles(targetId))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("support.target.superAdmin");
    }

    // ── R115: a support session never outlives the session it was started from ──

    private ImpersonationStartRequestDTO startRequest() {
        return ImpersonationStartRequestDTO.builder().targetUserId(targetId).reason("Checking a reported fault.").build();
    }

    @Test
    @DisplayName("start remembers the sign-in session it was started from")
    void startRegistersTheOriginSession() {
        when(tokenProvider.getSessionId("original.super-admin.jwt")).thenReturn("sid-admin");

        service.start(startRequest(), null, "original.super-admin.jwt");

        assertThat(sessionTracker.findByOriginSession("sid-admin")).get()
            .satisfies(info -> {
                assertThat(info.impersonatorUserId()).isEqualTo(actorId);
                assertThat(info.targetUserId()).isEqualTo(targetId);
                assertThat(info.impersonationTokenJti()).isEqualTo("imp-jti");
            });
    }

    @Test
    @DisplayName("a start that completes after the super admin signed out opens nothing")
    void startAfterTheOriginSessionEndedIsRefused() {
        when(tokenProvider.getSessionId("original.super-admin.jwt")).thenReturn("sid-admin");
        when(tokenBlacklistService.isSessionRevoked("sid-admin")).thenReturn(true);

        var request = startRequest();
        assertThatThrownBy(() -> service.start(request, null, "original.super-admin.jwt"))
            .isInstanceOf(UnauthorizedException.class);

        assertThat(sessionTracker.hasActive(actorId)).as("no support session is left open").isFalse();
        assertThat(sessionTracker.findByOriginSession("sid-admin")).isEmpty();
        verify(auditEventLogService, never()).logEvent(org.mockito.ArgumentMatchers.argThat(
            row -> row.getEventType() == AuditEventType.IMPERSONATION_STARTED));
        verify(tokenBlacklistService, never()).blacklist(any(), anyLong());
    }

    @Test
    @DisplayName("a start whose own token was revoked meanwhile opens nothing either (a session without an id)")
    void startAfterTheOriginTokenWasRevokedIsRefused() {
        when(tokenBlacklistService.isBlacklisted("orig-jti")).thenReturn(true);

        var request = startRequest();
        assertThatThrownBy(() -> service.start(request, null, "original.super-admin.jwt"))
            .isInstanceOf(UnauthorizedException.class);

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("the origin session ending ends the support session: audited, token revoked, registry cleared")
    void endForOriginSessionEndsTheSupportSession() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt, "sid-admin");

        assertThat(service.endForOriginSession("sid-admin", SupportImpersonationService.REASON_SIGNED_OUT)).isTrue();

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(captor.getValue().getImpersonatorUserId()).isEqualTo(actorId);
        assertThat(captor.getValue().getUserId()).isEqualTo(actorId);
        assertThat(captor.getValue().getSubjectUserId()).isEqualTo(targetId);
        assertThat(captor.getValue().getEventDescription()).endsWith("(the super admin signed out)");
    }

    @Test
    @DisplayName("another session ending leaves the support session alone")
    void endForOriginSessionOfAnotherSessionIsANoOp() {
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        assertThat(service.endForOriginSession("sid-somebody-else", "x")).isFalse();
        assertThat(service.endForOriginSession(null, "x")).isFalse();

        assertThat(sessionTracker.hasActive(actorId)).isTrue();
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("sign-out with the support token: the tracked session ends once, under the super admin's identity")
    void endSignedOutEndsTheTrackedSession() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt, "sid-admin");

        service.endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "imp-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(1)).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(captor.getValue().getUserId()).isEqualTo(actorId);
        assertThat(captor.getValue().getImpersonatorUserId()).isEqualTo(actorId);
        assertThat(captor.getValue().getSubjectUserId()).isEqualTo(targetId);
    }

    @Test
    @DisplayName("sign-out with a support token the registry no longer holds: still audited, a newer session untouched")
    void endSignedOutOfAnUntrackedSessionIsStillAudited() {
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        // A newer support session of the same super admin, with another token.
        sessionTracker.register(actorId, targetId, "newer-jti", java.time.Instant.now().plusSeconds(900), "sid-new");

        service.endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "stale-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);

        assertThat(sessionTracker.hasActive(actorId)).as("the newer session is not ended by a stale token").isTrue();
        verify(tokenBlacklistService, never()).blacklist(eq("newer-jti"), anyLong());
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(1)).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(captor.getValue().getSubjectUserId()).isEqualTo(targetId);
    }

    @Test
    @DisplayName("sign-out without a verified impersonator ends nothing")
    void endSignedOutWithoutAnImpersonatorIsANoOp() {
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        service.endSignedOut(null, "nurse.alice", "imp-jti", "x");

        assertThat(sessionTracker.hasActive(actorId)).isTrue();
        verify(auditEventLogService, never()).logEvent(any());
    }

    // ── A session replaced between the lookup and the act (review of #1753) ──

    /**
     * A registry in which, right after a lookup hands a session back, that session is ended
     * elsewhere and a replacement is registered for the same super admin: the interleaving a
     * lookup-then-act has to survive.
     */
    private final class ReplacingTracker extends ImpersonationSessionTracker {
        private boolean armed = true;

        @Override
        public Optional<ImpersonationSessionInfo> findByOriginSession(String originSessionId) {
            return replaced(super.findByOriginSession(originSessionId));
        }

        @Override
        public Optional<ImpersonationSessionInfo> get(UUID userId) {
            return replaced(super.get(userId));
        }

        private Optional<ImpersonationSessionInfo> replaced(Optional<ImpersonationSessionInfo> found) {
            if (armed && found.isPresent()) {
                armed = false;
                super.unregister(actorId, found.get());
                super.register(actorId, targetId, "replacement-jti", java.time.Instant.now().plusSeconds(900), "sid-new");
            }
            return found;
        }

        boolean holdsTheReplacement() {
            armed = false;
            return super.get(actorId).map(info -> "replacement-jti".equals(info.impersonationTokenJti())).orElse(false);
        }
    }

    private SupportImpersonationServiceImpl serviceOver(ImpersonationSessionTracker registry) {
        SupportImpersonationServiceImpl built = new SupportImpersonationServiceImpl(
            userRepository, tenantRoleAssignmentAccessor, tokenProvider,
            mfaService, auditEventLogService, tokenBlacklistService, registry);
        ReflectionTestUtils.setField(built, "impersonationTtlMs", 1_800_000L);
        ReflectionTestUtils.setField(built, "requireMfaStrict", false);
        return built;
    }

    private void assertTheReplacementIsUntouched(ReplacingTracker registry) {
        assertThat(registry.holdsTheReplacement()).as("the replacement session is still registered").isTrue();
        verify(tokenBlacklistService, never()).blacklist(eq("replacement-jti"), anyLong());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("origin session ended, session replaced meanwhile: the replacement is neither revoked nor removed")
    void endForOriginSessionNeverEndsAReplacement() {
        ReplacingTracker registry = new ReplacingTracker();
        registry.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        registry.armed = true;

        boolean ended = serviceOver(registry).endForOriginSession("sid-admin", SupportImpersonationService.REASON_SIGNED_OUT);

        assertThat(ended).as("the matched session was already ended elsewhere").isFalse();
        assertTheReplacementIsUntouched(registry);
    }

    @Test
    @DisplayName("sign-out with the support token, session replaced meanwhile: the replacement is left alone")
    void endSignedOutNeverEndsAReplacement() {
        ReplacingTracker registry = new ReplacingTracker();
        registry.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        registry.armed = true;

        serviceOver(registry).endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "imp-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);

        assertTheReplacementIsUntouched(registry);
    }

    @Test
    @DisplayName("a session ended for its super admin, replaced meanwhile: the replacement is left alone")
    void endForImpersonatorNeverEndsAReplacement() {
        ReplacingTracker registry = new ReplacingTracker();
        registry.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        registry.armed = true;

        assertThat(serviceOver(registry).endForImpersonator(actorId, SupportImpersonationService.REASON_INTERRUPTED))
            .isFalse();

        assertTheReplacementIsUntouched(registry);
    }

    @Test
    @DisplayName("stop with an earlier session's token leaves the session registered since")
    void stopNeverRemovesAReplacement() {
        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        SecurityContextHolder.clearContext();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("nurse.alice", "n/a"));
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        when(tokenProvider.getExpiration("impersonation.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));
        // The session of "impersonation.jwt" (imp-jti) ended elsewhere; this one was started since.
        sessionTracker.register(actorId, targetId, "replacement-jti", java.time.Instant.now().plusSeconds(900), "sid-new");

        service.stop("impersonation.jwt");

        assertThat(sessionTracker.get(actorId).orElseThrow().impersonationTokenJti()).isEqualTo("replacement-jti");
        verify(tokenBlacklistService, never()).blacklist(eq("replacement-jti"), anyLong());
        // The token presented is still revoked: its own session is over.
        verify(tokenBlacklistService).blacklist(eq("imp-jti"), anyLong());
    }

    // ── The portal dropped a support session and names it by its token (review of #1753) ──

    @Test
    @DisplayName("a dropped session named by its token ends: audited, token revoked, registry cleared")
    void endForImpersonatorTokenEndsTheNamedSession() {
        java.time.Instant expiresAt = java.time.Instant.now().plusSeconds(900);
        sessionTracker.register(actorId, targetId, "imp-jti", expiresAt, "sid-admin");

        assertThat(service.endForImpersonatorToken(actorId, "imp-jti", SupportImpersonationService.REASON_INTERRUPTED))
            .isTrue();

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(tokenBlacklistService).blacklist("imp-jti", expiresAt.toEpochMilli());
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(captor.getValue().getEventDescription()).endsWith("(the support session was interrupted)");
    }

    @Test
    @DisplayName("S1756-1: once a held revocation is written, its session ends with one audit row")
    void aWrittenHeldRevocationEndsItsSession() {
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        service.endOnceItsRevocationIsWritten(new TokenBlacklistService.HeldRevocationWritten("other-jti"));
        assertThat(sessionTracker.hasActive(actorId)).isTrue();

        service.endOnceItsRevocationIsWritten(new TokenBlacklistService.HeldRevocationWritten("imp-jti"));
        service.endOnceItsRevocationIsWritten(new TokenBlacklistService.HeldRevocationWritten("imp-jti"));

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(tokenBlacklistService, never()).blacklist(any(), anyLong());
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo(AuditEventType.IMPERSONATION_ENDED);
        assertThat(captor.getValue().getUserId()).isEqualTo(actorId);
    }

    @Test
    @DisplayName("S1771-1: a session ended by the writer while its sign-out was on its way leaves one row")
    void aSignOutThatCrossesTheWriterLeavesOneRow() {
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        service.endOnceItsRevocationIsWritten(new TokenBlacklistService.HeldRevocationWritten("imp-jti"));
        // Decided to end it before the writer did: the registry no longer holds it.
        service.endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "imp-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);

        verify(auditEventLogService, times(1)).logEvent(any());
        // Another support session's end is its own row.
        service.endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "other-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
        verify(auditEventLogService, times(2)).logEvent(any());
    }

    @Test
    @DisplayName("S1771-1: stopping a session whose end is recorded already leaves one row")
    void aStopThatCrossesAnotherEndLeavesOneRow() {
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        when(tokenProvider.getExpiration("impersonation.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        service.endForImpersonator(actorId, SupportImpersonationService.REASON_INTERRUPTED);
        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("nurse.alice", "n/a"));

        service.stop("impersonation.jwt");

        verify(auditEventLogService, times(1)).logEvent(any());
    }

    @Test
    @DisplayName("S1771-1: a store that cannot say whether the end is recorded still leaves a row")
    void anUnansweredStoreStillRecordsTheEnd() {
        when(tokenBlacklistService.isBlacklisted(any())).thenThrow(new IllegalStateException("store down"));
        when(tokenBlacklistService.claim(any(), anyLong())).thenThrow(new IllegalStateException("store down"));
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        assertThat(service.endForImpersonator(actorId, SupportImpersonationService.REASON_INTERRUPTED)).isTrue();

        verify(auditEventLogService).logEvent(any());
    }

    @Test
    @DisplayName("S1771-2: an end whose row cannot be written keeps the session, and the next try records it")
    void anUnrecordedEndIsTriedAgain() {
        when(auditEventLogService.logEvent(any()))
            .thenReturn(null)
            .thenThrow(new IllegalStateException("database down"))
            .thenReturn(new AuditEventLogResponseDTO());
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        var written = new TokenBlacklistService.HeldRevocationWritten("imp-jti");

        assertThatThrownBy(() -> service.endOnceItsRevocationIsWritten(written))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.endOnceItsRevocationIsWritten(written))
            .isInstanceOf(IllegalStateException.class);
        assertThat(sessionTracker.hasActive(actorId)).isTrue();

        service.endOnceItsRevocationIsWritten(written);
        service.endOnceItsRevocationIsWritten(written);

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(auditEventLogService, times(3)).logEvent(any());
    }

    @Test
    @DisplayName("S1771-2: a row that fails while the token store fails too is still written by the next try")
    void aRowThatFailsWithTheStoreAwayIsWrittenByTheNextTry() {
        // Every store call of the first try fails, as does its row.
        when(tokenBlacklistService.isBlacklisted(any())).thenThrow(new IllegalStateException("store down")).thenReturn(false);
        when(auditEventLogService.logEvent(any())).thenReturn(null).thenReturn(new AuditEventLogResponseDTO());
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        var written = new TokenBlacklistService.HeldRevocationWritten("imp-jti");

        assertThatThrownBy(() -> service.endOnceItsRevocationIsWritten(written))
            .isInstanceOf(IllegalStateException.class);
        // Nothing says it is recorded before its row is written.
        verify(tokenBlacklistService, never()).claim(any(), anyLong());
        service.endOnceItsRevocationIsWritten(written);

        verify(auditEventLogService, times(2)).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("S1771-2: a sign-out whose row fails leaves the session to the writer that is to try it again")
    void aSignOutWhoseRowFailsLeavesTheSessionToTheWriter() {
        when(tokenBlacklistService.isRevocationHeld("imp-jti")).thenReturn(true);
        when(auditEventLogService.logEvent(any())).thenReturn(null).thenReturn(new AuditEventLogResponseDTO());
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        service.endSignedOut(ImpersonationContext.of(actorId, "super.admin"), "nurse.alice", "imp-jti",
            SupportImpersonationService.REASON_SIGNED_OUT);
        assertThat(sessionTracker.hasActive(actorId)).isTrue();

        service.endOnceItsRevocationIsWritten(new TokenBlacklistService.HeldRevocationWritten("imp-jti"));
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
        verify(auditEventLogService, times(2)).logEvent(any());
    }

    @Test
    @DisplayName("S1771-2: a stop whose row fails leaves the session to the writer; with no writer to try again it is withdrawn")
    void aStopWhoseRowFailsLeavesTheSessionToTheWriter() {
        when(userRepository.findByUsername("nurse.alice")).thenReturn(Optional.of(target));
        when(tokenProvider.getExpiration("impersonation.jwt"))
            .thenReturn(new java.util.Date(System.currentTimeMillis() + 600_000L));
        when(auditEventLogService.logEvent(any())).thenReturn(null);
        when(tokenBlacklistService.isRevocationHeld("imp-jti")).thenReturn(true, false);
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        ImpersonationContextHolder.set(ImpersonationContext.of(actorId, "super.admin"));
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("nurse.alice", "n/a"));

        service.stop("impersonation.jwt");
        assertThat(sessionTracker.hasActive(actorId)).isTrue();

        service.stop("impersonation.jwt");
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("an end whose row fails with no writer to try it again still withdraws the session")
    void anUnrecordedEndNobodyTriesAgainIsWithdrawn() {
        when(auditEventLogService.logEvent(any())).thenReturn(null);
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");

        assertThat(service.endForImpersonator(actorId, SupportImpersonationService.REASON_INTERRUPTED)).isTrue();

        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("S1771-1: a sign-out while the writer is writing the row waits for it, and leaves no second one")
    void aSignOutDuringTheWritersRowWaitsForIt() throws Exception {
        var writing = new java.util.concurrent.CountDownLatch(1);
        var goOn = new java.util.concurrent.CountDownLatch(1);
        when(auditEventLogService.logEvent(any())).thenAnswer(call -> {
            writing.countDown();
            assertThat(goOn.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return new AuditEventLogResponseDTO();
        });
        sessionTracker.register(actorId, targetId, "imp-jti", java.time.Instant.now().plusSeconds(900), "sid-admin");
        Thread writer = new Thread(() -> service.endOnceItsRevocationIsWritten(
            new TokenBlacklistService.HeldRevocationWritten("imp-jti")));
        Thread signOut = new Thread(() -> service.endForImpersonator(actorId, SupportImpersonationService.REASON_SIGNED_OUT));

        writer.start();
        assertThat(writing.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        signOut.start();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
            .until(() -> signOut.getState() == Thread.State.WAITING || signOut.getState() == Thread.State.TIMED_WAITING);
        goOn.countDown();
        writer.join(20_000);
        signOut.join(20_000);

        verify(auditEventLogService, times(1)).logEvent(any());
        assertThat(sessionTracker.hasActive(actorId)).isFalse();
    }

    @Test
    @DisplayName("two browsers: a late notice of the first session never ends the second")
    void endForImpersonatorTokenNeverEndsANewerSession() {
        // Browser A's session ended; the same super admin opened this one since, in browser B.
        sessionTracker.register(actorId, targetId, "jti-browser-b", java.time.Instant.now().plusSeconds(900), "sid-b");

        assertThat(service.endForImpersonatorToken(actorId, "jti-browser-a", SupportImpersonationService.REASON_INTERRUPTED))
            .isFalse();
        assertThat(service.endForImpersonatorToken(actorId, null, "x")).isFalse();
        assertThat(service.endForImpersonatorToken(actorId, " ", "x")).isFalse();
        assertThat(service.endForImpersonatorToken(null, "jti-browser-b", "x")).isFalse();

        assertThat(sessionTracker.get(actorId).orElseThrow().impersonationTokenJti()).isEqualTo("jti-browser-b");
        verify(tokenBlacklistService, never()).blacklist(eq("jti-browser-b"), anyLong());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("a token id of somebody else's session ends nothing of theirs")
    void endForImpersonatorTokenIsBoundToTheCaller() {
        UUID otherAdmin = UUID.randomUUID();
        sessionTracker.register(otherAdmin, targetId, "jti-other-admin", java.time.Instant.now().plusSeconds(900), "sid-o");

        assertThat(service.endForImpersonatorToken(actorId, "jti-other-admin", SupportImpersonationService.REASON_INTERRUPTED))
            .isFalse();

        assertThat(sessionTracker.hasActive(otherAdmin)).isTrue();
        verify(tokenBlacklistService, never()).blacklist(eq("jti-other-admin"), anyLong());
        verify(auditEventLogService, never()).logEvent(any());
    }
}
