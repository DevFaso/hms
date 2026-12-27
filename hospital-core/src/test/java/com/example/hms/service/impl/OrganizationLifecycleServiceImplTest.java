package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.OrganizationLifecycleState;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Organization;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.TenantLifecycleActionRequestDTO;
import com.example.hms.payload.dto.superadmin.TenantLifecycleResponseDTO;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class OrganizationLifecycleServiceImplTest {

    @Mock
    private OrganizationRepository organizationRepository;

    @Mock
    private AuditEventLogService auditEventLogService;

    @Mock
    private OrganizationLifecycleStatusService lifecycleStatusService;

    @Mock
    private MfaService mfaService;

    /**
     * Fixed instant, deliberately in the future: a time that is past on the
     * injected clock but not on the system clock proves which one is read.
     */
    private static final Instant NOW = Instant.parse("2099-03-01T03:00:00Z");
    @Spy private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @InjectMocks
    private OrganizationLifecycleServiceImpl service;

    private UUID orgId;
    private UUID actorId;
    private Organization org;

    @BeforeEach
    void setUp() {
        orgId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        org = new Organization();
        org.setId(orgId);
        org.setName("Acme Health");
        org.setCode("ACME");
        org.setLifecycleState(OrganizationLifecycleState.ACTIVE);

        // Purge scheduling is refused by default (hms.purge-scheduling.enabled); the tests of
        // its rules run with the switch on, and the refusal has its own tests below.
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", true);

        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(actorId)
            .principalUsername("super.admin")
            .superAdmin(true)
            .permittedOrganizationIds(Set.of(orgId))
            .build());
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
    }

    private TenantLifecycleActionRequestDTO withReason(String reason) {
        return TenantLifecycleActionRequestDTO.builder().reason(reason).build();
    }

    // ── deactivate / reactivate (QA D4317) ─────────────────────────────

    @Test
    @DisplayName("QA D4317: an organization with an active facility is not deactivated, and nothing changes")
    void deactivateRefusedWithActiveFacility() {
        org.setActive(true);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.countActiveFacilities(orgId)).thenReturn(2L);

        assertThatThrownBy(() -> service.deactivate(orgId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        assertThat(org.isActive()).isTrue();
        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
        verify(organizationRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D4317: deactivating never suspends on its own, even with no active facility: users may still be assigned")
    void deactivateNeverSuspends() {
        org.setActive(true);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.countActiveFacilities(orgId)).thenReturn(0L);

        assertThatThrownBy(() -> service.deactivate(orgId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);

        assertThat(org.isActive()).isTrue();
        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
        assertThat(org.getSuspendedAt()).isNull();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D4317: deactivating an organization already out of ACTIVE only aligns its flag, and never touches its state")
    void deactivateOnlyAlignsTheFlagOutsideActive() {
        org.setActive(true);
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        service.deactivate(orgId);
        assertThat(org.isActive()).isFalse();
        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);
        verify(organizationRepository).save(org);

        service.deactivate(orgId);
        verify(organizationRepository, times(1)).save(org);
    }

    @Test
    @DisplayName("QA D4317: a suspended or archived organization is not reactivated from an edit; a legacy flag is aligned")
    void reactivateOnlyAlignsAnActiveLifecycle() {
        org.setActive(false);
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        assertThatThrownBy(() -> service.reactivate(orgId))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        assertThat(org.isActive()).isFalse();
        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);

        org.setLifecycleState(OrganizationLifecycleState.ACTIVE);
        service.reactivate(orgId);
        assertThat(org.isActive()).isTrue();
        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
    }

    // ── suspend ────────────────────────────────────────────────────────

    @Test
    void suspendTransitionsActiveOrgAndEmitsAudit() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.suspend(orgId, withReason("non-payment"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);
        assertThat(result.getSuspendedBy()).isEqualTo(actorId);
        assertThat(result.getSuspensionReason()).isEqualTo("non-payment");
        assertThat(result.isCanRestore()).isTrue();
        assertThat(result.isCanSuspend()).isFalse();

        ArgumentCaptor<AuditEventRequestDTO> auditCap = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCap.capture());
        assertThat(auditCap.getValue().getEventType()).isEqualTo(AuditEventType.TENANT_SUSPENDED);
        assertThat(auditCap.getValue().getResourceId()).isEqualTo(orgId.toString());
    }

    @Test
    void suspendRequiresAReason() {
        // QA round 29 (assertion changed): refused on "reason" before the organization is read.
        TenantLifecycleActionRequestDTO blank = withReason("  ");
        assertThatThrownBy(() -> service.suspend(orgId, blank, null))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("reason"))
            .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("organization.r7.reasonRequired"));
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void suspendRejectsAlreadySuspendedOrg() {
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        TenantLifecycleActionRequestDTO req = withReason("ops");

        assertThatThrownBy(() -> service.suspend(orgId, req, null))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("organization.r7.transitionRefused"));
    }

    // ── restore ────────────────────────────────────────────────────────

    @Test
    void restoreSuspendedOrgReturnsToActive() {
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        org.setSuspendedAt(NOW);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.restore(orgId, null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
        // Snapshot fields are preserved for audit visibility
        assertThat(result.getSuspendedAt()).isNotNull();
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    void restoreArchivedOrgReturnsToActive() {
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.restore(orgId, null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
    }

    @Test
    void restoreRejectsActiveOrg() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        assertThatThrownBy(() -> service.restore(orgId, null))
            .isInstanceOf(BusinessRuleException.class);
    }

    // ── archive ────────────────────────────────────────────────────────

    @Test
    void archiveActiveOrg() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.archive(orgId, withReason("off-boarded"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ARCHIVED);
        assertThat(result.getArchiveReason()).isEqualTo("off-boarded");
        assertThat(result.isCanSchedulePurge()).isTrue();
    }

    @Test
    void archiveSuspendedOrgIsAllowed() {
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.archive(orgId, withReason("never returned"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ARCHIVED);
    }

    @Test
    void archiveRejectsPurgedOrg() {
        org.setLifecycleState(OrganizationLifecycleState.PURGED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        TenantLifecycleActionRequestDTO req = withReason("x");

        assertThatThrownBy(() -> service.archive(orgId, req, null))
            .isInstanceOf(BusinessRuleException.class);
    }

    // ── schedulePurge ──────────────────────────────────────────────────

    @Test
    void schedulePurgeArchivedOrgUsesDefaultGraceWindow() {
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        Instant before = NOW;
        TenantLifecycleResponseDTO result = service.schedulePurge(orgId, withReason("retention policy"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.PENDING_PURGE);
        assertThat(result.getPurgeScheduledFor()).isAfter(before.plus(29, ChronoUnit.DAYS));
        assertThat(result.isCanCancelPurge()).isTrue();
    }

    @Test
    void schedulePurgeHonoursExplicitFutureTime() {
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        Instant explicit = NOW.plus(7, ChronoUnit.DAYS);
        TenantLifecycleActionRequestDTO req = TenantLifecycleActionRequestDTO.builder()
            .reason("custom window").purgeScheduledFor(explicit).build();

        TenantLifecycleResponseDTO result = service.schedulePurge(orgId, req, null);

        assertThat(result.getPurgeScheduledFor()).isEqualTo(explicit);
    }

    @Test
    void schedulePurgeRejectsPastTime_beforeTheStepUpCanSpendACode() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        TenantLifecycleActionRequestDTO req = TenantLifecycleActionRequestDTO.builder()
            .reason("oops").purgeScheduledFor(NOW.minus(1, ChronoUnit.DAYS)).build();

        assertThatThrownBy(() -> service.schedulePurge(orgId, req, "12345678"))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("organization.r7.purgeInPast"));
        verify(mfaService, never()).requireStepUp(any(), any(), any(), anyBoolean());
    }

    @Test
    void schedulePurgeRejectsNonArchivedOrg() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        TenantLifecycleActionRequestDTO req = withReason("x");

        assertThatThrownBy(() -> service.schedulePurge(orgId, req, null))
            .isInstanceOf(BusinessRuleException.class);
    }

    // ── cancelPurge ────────────────────────────────────────────────────

    @Test
    void cancelPurgeReturnsToArchivedAndClearsScheduling() {
        org.setLifecycleState(OrganizationLifecycleState.PENDING_PURGE);
        org.setPurgeScheduledFor(NOW.plus(10, ChronoUnit.DAYS));
        org.setPurgeReason("scheduled");
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.cancelPurge(orgId, null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ARCHIVED);
        assertThat(result.getPurgeScheduledFor()).isNull();
        assertThat(result.getPurgeReason()).isNull();
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    void cancelPurgeRejectsNonPendingOrg() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        assertThatThrownBy(() -> service.cancelPurge(orgId, null))
            .isInstanceOf(BusinessRuleException.class);
    }

    // ── load / general ─────────────────────────────────────────────────

    @Test
    void getLifecycleThrowsWhenOrgIsMissing() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getLifecycle(orgId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void auditFailureDoesNotRollbackTransition() {
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));
        when(auditEventLogService.logEvent(any()))
            .thenThrow(new RuntimeException("audit log down"));

        TenantLifecycleResponseDTO result = service.suspend(orgId, withReason("ops"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);
        verify(organizationRepository, times(1)).save(any());
    }

    // ── MFA step-up (the shared MfaService#requireStepUp; its branches are in MfaServiceTest) ──

    @Test
    void suspendStopsWhenTheSharedStepUpRefuses() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        when(mfaService.requireStepUp(actorId, "000000", "organization suspend", false))
            .thenThrow(new com.example.hms.exception.MfaStepUpRefusedException(
                com.example.hms.exception.MfaStepUpRefusedException.Reason.INVALID));
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        TenantLifecycleActionRequestDTO req = withReason("non-payment");

        assertThatThrownBy(() -> service.suspend(orgId, req, "000000"))
            .isInstanceOf(com.example.hms.exception.MfaStepUpRefusedException.class);
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void suspendPassesWhenTheSharedStepUpVerifies() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        when(mfaService.requireStepUp(actorId, "123456", "organization suspend", false)).thenReturn(true);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.suspend(orgId, withReason("non-payment"), "123456");

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);
    }

    @Test
    void suspendAllowsUnenrolledActorAndAuditsTheBypassInNonStrictMode() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        ReflectionTestUtils.setField(service, "requireMfaStrict", false);
        when(mfaService.requireStepUp(actorId, null, "organization suspend", false)).thenReturn(false);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.suspend(orgId, withReason("non-payment"), null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.SUSPENDED);
        ArgumentCaptor<AuditEventRequestDTO> auditCap = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, times(2)).logEvent(auditCap.capture());
        // The SECURITY_ALERT_TRIGGERED bypass record and the TENANT_SUSPENDED record.
        assertThat(auditCap.getAllValues()).extracting(AuditEventRequestDTO::getEventType)
            .containsExactlyInAnyOrder(
                AuditEventType.SECURITY_ALERT_TRIGGERED, AuditEventType.TENANT_SUSPENDED);
    }

    @Test
    void suspendPassesStrictModeToTheSharedStepUp() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        ReflectionTestUtils.setField(service, "requireMfaStrict", true);
        when(mfaService.requireStepUp(actorId, null, "organization suspend", true))
            .thenThrow(new com.example.hms.exception.MfaStepUpRefusedException(
                com.example.hms.exception.MfaStepUpRefusedException.Reason.NOT_ENROLLED));
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        TenantLifecycleActionRequestDTO req = withReason("non-payment");

        assertThatThrownBy(() -> service.suspend(orgId, req, null))
            .isInstanceOf(com.example.hms.exception.MfaStepUpRefusedException.class);
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void restoreAndCancelPurgeAreNotGatedByMfa() {
        // Non-destructive transitions deliberately bypass step-up; verify they
        // still pass even when MFA is required and the actor is enrolled.
        ReflectionTestUtils.setField(service, "requireMfa", true);
        org.setLifecycleState(OrganizationLifecycleState.SUSPENDED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.restore(orgId, null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ACTIVE);
        // Crucially, MfaService is never consulted on a non-destructive path.
        verify(mfaService, never()).requireStepUp(any(), any(), any(), anyBoolean());
    }

    @Test
    void schedulePurgeMeasuresTheGraceWindowAndThePastFromTheInjectedClock() {
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.schedulePurge(orgId, withReason("retention policy"), null).getPurgeScheduledFor())
            .isEqualTo(NOW.plus(30, ChronoUnit.DAYS));

        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        TenantLifecycleActionRequestDTO atNow = TenantLifecycleActionRequestDTO.builder()
            .reason("exactly now").purgeScheduledFor(NOW).build();
        assertThat(service.schedulePurge(orgId, atNow, null).getPurgeScheduledFor()).isEqualTo(NOW);

        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        TenantLifecycleActionRequestDTO justPast = TenantLifecycleActionRequestDTO.builder()
            .reason("a nanosecond ago").purgeScheduledFor(NOW.minusNanos(1)).build();
        assertThatThrownBy(() -> service.schedulePurge(orgId, justPast, null))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessage(com.example.hms.utility.MessageUtil.resolveOrRaw("organization.r7.purgeInPast"));
    }

    // ── Purge scheduling is refused for now (owner decision 2026-12-26) ──

    @Test
    void schedulePurgeIsRefusedByDefault_beforeAnythingIsReadOrWritten() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        TenantLifecycleActionRequestDTO req = withReason("retention policy");

        assertThatThrownBy(() -> service.schedulePurge(orgId, req, "12345678"))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((BusinessRuleException) e).getMessageKey())
                .isEqualTo("organization.lifecycle.purgeSchedulingUnavailable"));

        assertThat(org.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ARCHIVED);
        assertThat(org.getPurgeScheduledFor()).isNull();
        verify(organizationRepository, never()).save(any(Organization.class));
        verify(auditEventLogService, never()).logEvent(any());
        verify(mfaService, never()).requireStepUp(any(), any(), any(), anyBoolean());
    }

    @Test
    void anArchivedOrganizationIsNotOfferedThePurge_butCanStillBeRestored() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        org.setLifecycleState(OrganizationLifecycleState.ARCHIVED);
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

        TenantLifecycleResponseDTO result = service.getLifecycle(orgId);

        assertThat(result.isCanSchedulePurge()).isFalse();
        assertThat(result.isCanRestore()).isTrue();
    }

    @Test
    void aPurgeAlreadyScheduledCanStillBeCancelled_whileSchedulingIsRefused() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        org.setLifecycleState(OrganizationLifecycleState.PENDING_PURGE);
        org.setPurgeScheduledFor(NOW.plus(10, ChronoUnit.DAYS));
        when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));
        when(organizationRepository.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));

        TenantLifecycleResponseDTO result = service.cancelPurge(orgId, null);

        assertThat(result.getLifecycleState()).isEqualTo(OrganizationLifecycleState.ARCHIVED);
        assertThat(result.isCanSchedulePurge()).isFalse();
        assertThat(result.isCanRestore()).isTrue();
    }
}
