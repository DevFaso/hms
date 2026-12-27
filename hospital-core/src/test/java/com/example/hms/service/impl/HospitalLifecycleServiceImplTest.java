package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.HospitalLifecycleResponseDTO;
import com.example.hms.payload.dto.superadmin.TenantLifecycleActionRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.MfaService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class HospitalLifecycleServiceImplTest {

    @Mock private HospitalRepository hospitalRepository;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private HospitalLifecycleStatusService lifecycleStatusService;
    @Mock private MfaService mfaService;
    @Mock private com.example.hms.repository.provider.ProviderVerificationRepository providerVerificationRepository;

    /**
     * Fixed instant, deliberately in the future: a time that is past on the
     * injected clock but not on the system clock proves which one is read.
     */
    private static final Instant NOW = Instant.parse("2099-03-01T03:00:00Z");
    @Spy private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Mock private com.example.hms.repository.UserRepository userRepository;

    @InjectMocks private HospitalLifecycleServiceImpl service;

    private UUID hospitalId;
    private UUID actorId;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Acme General");
        hospital.setCode("ACME-GEN");
        hospital.setLifecycleState(HospitalLifecycleState.ACTIVE);

        // Default to non-strict, MFA off so tests don't need to mock MFA service.
        ReflectionTestUtils.setField(service, "requireMfa", false);
        ReflectionTestUtils.setField(service, "requireMfaStrict", false);
        // Purge scheduling is refused by default (hms.purge-scheduling.enabled); the tests of
        // its rules run with the switch on, and the refusal has its own tests below.
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", true);

        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(actorId)
            .principalUsername("super.admin")
            .superAdmin(true)
            .permittedHospitalIds(Set.of(hospitalId))
            .build());
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
    }

    private TenantLifecycleActionRequestDTO withReason(String reason) {
        return TenantLifecycleActionRequestDTO.builder().reason(reason).build();
    }

    @Test
    void suspendTransitionsActiveHospitalAndEmitsAudit() {
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        HospitalLifecycleResponseDTO result = service.suspend(hospitalId, withReason("ops review"), null);

        assertThat(result.getLifecycleState()).isEqualTo(HospitalLifecycleState.SUSPENDED);
        assertThat(result.getSuspendedBy()).isEqualTo(actorId);
        assertThat(result.getSuspensionReason()).isEqualTo("ops review");
        assertThat(result.isCanRestore()).isTrue();
        assertThat(result.isCanSuspend()).isFalse();
        // Mirror onto legacy `active` flag.
        assertThat(hospital.isActive()).isFalse();

        ArgumentCaptor<AuditEventRequestDTO> cap = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(cap.capture());
        assertThat(cap.getValue().getEventType()).isEqualTo(AuditEventType.HOSPITAL_SUSPENDED);
        assertThat(cap.getValue().getResourceId()).isEqualTo(hospitalId.toString());
    }

    @Test
    void suspendRequiresAReason() {
        // QA round 29 (assertion changed): refused on "reason" before the hospital is locked.
        TenantLifecycleActionRequestDTO blank = withReason("  ");
        assertThatThrownBy(() -> service.suspend(hospitalId, blank, null))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("reason"))
            .hasMessageContaining("reason is required");
        verify(hospitalRepository, never()).findByIdForUpdate(any());
        verify(hospitalRepository, never()).save(any());
    }

    @Test
    void suspendRejectsAlreadySuspendedHospital() {
        hospital.setLifecycleState(HospitalLifecycleState.SUSPENDED);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        TenantLifecycleActionRequestDTO req = withReason("ops");
        assertThatThrownBy(() -> service.suspend(hospitalId, req, null))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("Suspension is not allowed");
    }

    @Test
    void restoreTransitionsSuspendedToActive() {
        hospital.setLifecycleState(HospitalLifecycleState.SUSPENDED);
        hospital.setActive(false);
        hospital.setSuspendedAt(NOW);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        HospitalLifecycleResponseDTO result = service.restore(hospitalId, null);

        assertThat(result.getLifecycleState()).isEqualTo(HospitalLifecycleState.ACTIVE);
        assertThat(hospital.isActive()).isTrue();
        verify(auditEventLogService).logEvent(any(AuditEventRequestDTO.class));
        // D246: no stale suspension block once the hospital is back
        assertThat(result.getSuspendedAt()).isNull();
        assertThat(result.getSuspendedBy()).isNull();
    }

    @Test
    void namesTheActorInsteadOfAnId_D246() {
        hospital.setLifecycleState(HospitalLifecycleState.SUSPENDED);
        hospital.setSuspendedAt(NOW);
        hospital.setSuspendedBy(actorId);
        com.example.hms.model.User actor = new com.example.hms.model.User();
        actor.setFirstName("Awa");
        actor.setLastName("Traore");
        when(userRepository.findById(actorId)).thenReturn(Optional.of(actor));
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThat(service.getLifecycle(hospitalId).getSuspendedByName()).isEqualTo("Awa Traore");
    }

    @Test
    void archiveTransitionsActiveAndCanLaterSchedulePurge() {
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        service.archive(hospitalId, withReason("offboarded"), null);
        assertThat(hospital.getLifecycleState()).isEqualTo(HospitalLifecycleState.ARCHIVED);

        HospitalLifecycleResponseDTO result = service.schedulePurge(
            hospitalId, withReason("retention expired"), null);
        assertThat(result.getLifecycleState()).isEqualTo(HospitalLifecycleState.PENDING_PURGE);
        assertThat(result.getPurgeScheduledFor()).isAfter(NOW);
        assertThat(result.getPurgeReason()).isEqualTo("retention expired");
    }

    @Test
    void schedulePurgeOnlyValidFromArchived() {
        // ACTIVE → schedule-purge is rejected.
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        TenantLifecycleActionRequestDTO req = withReason("nope");
        assertThatThrownBy(() -> service.schedulePurge(hospitalId, req, null))
            .isInstanceOf(BusinessRuleException.class)
            .hasMessageContaining("Scheduling the purge is not allowed");
    }

    @Test
    void cancelPurgeRevertsToArchived() {
        hospital.setLifecycleState(HospitalLifecycleState.PENDING_PURGE);
        hospital.setPurgeScheduledFor(NOW.plusSeconds(3600));
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        HospitalLifecycleResponseDTO result = service.cancelPurge(hospitalId, null);
        assertThat(result.getLifecycleState()).isEqualTo(HospitalLifecycleState.ARCHIVED);
        assertThat(hospital.getPurgeScheduledFor()).isNull();
    }

    @Test
    void getLifecycleThrowsResourceNotFoundForUnknownHospital() {
        UUID unknown = UUID.randomUUID();
        when(hospitalRepository.findById(unknown)).thenReturn(Optional.empty());        // getMessageKey(), not the rendered message: the message only
        // carries the key when MessageUtil FAILED to resolve it, and
        // MessageUtil holds a shared static that any @SpringBootTest in
        // the same fork (forkEvery=250) fills with the real bundle.
        
        assertThatExceptionOfType(ResourceNotFoundException.class)

            .isThrownBy(() -> service.getLifecycle(unknown))

            .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("hospital.notFound"));
    }

    // ── MFA step-up (the shared MfaService#requireStepUp; its branches are in MfaServiceTest) ──

    @Test
    void refusedStepUpStopsTheTransition() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(mfaService.requireStepUp(actorId, "000000", "hospital suspend", false))
            .thenThrow(new com.example.hms.exception.MfaStepUpRefusedException(
                com.example.hms.exception.MfaStepUpRefusedException.Reason.INVALID));

        assertThatThrownBy(() -> service.suspend(hospitalId, withReason("ops"), "000000"))
            .isInstanceOf(com.example.hms.exception.MfaStepUpRefusedException.class);
        verify(hospitalRepository, never()).save(any());
    }

    @Test
    void verifiedStepUpPassesAndPersists() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mfaService.requireStepUp(actorId, "123456", "hospital suspend", false)).thenReturn(true);

        service.suspend(hospitalId, withReason("ops"), "123456");
        assertThat(hospital.getLifecycleState()).isEqualTo(HospitalLifecycleState.SUSPENDED);
    }

    @Test
    void unenrolledActorInNonStrictModeAuditsAndProceeds() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        ReflectionTestUtils.setField(service, "requireMfaStrict", false);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mfaService.requireStepUp(actorId, null, "hospital suspend", false)).thenReturn(false);

        service.suspend(hospitalId, withReason("ops"), null);

        // Two audit events — the bypass marker + the lifecycle transition.
        verify(auditEventLogService, org.mockito.Mockito.atLeast(2))
            .logEvent(any(AuditEventRequestDTO.class));
        assertThat(hospital.getLifecycleState()).isEqualTo(HospitalLifecycleState.SUSPENDED);
    }

    @Test
    void strictModeIsPassedToTheSharedStepUp() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        ReflectionTestUtils.setField(service, "requireMfaStrict", true);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(mfaService.requireStepUp(actorId, null, "hospital suspend", true))
            .thenThrow(new com.example.hms.exception.MfaStepUpRefusedException(
                com.example.hms.exception.MfaStepUpRefusedException.Reason.NOT_ENROLLED));

        assertThatThrownBy(() -> service.suspend(hospitalId, withReason("ops"), null))
            .isInstanceOf(com.example.hms.exception.MfaStepUpRefusedException.class);
        verify(hospitalRepository, never()).save(any());
    }

    @Test
    void schedulePurgeInThePast_isRefusedBeforeTheStepUpCanSpendACode() {
        ReflectionTestUtils.setField(service, "requireMfa", true);
        hospital.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        TenantLifecycleActionRequestDTO req = TenantLifecycleActionRequestDTO.builder()
            .reason("oops").purgeScheduledFor(NOW.minus(1, java.time.temporal.ChronoUnit.DAYS)).build();

        assertThatThrownBy(() -> service.schedulePurge(hospitalId, req, "12345678"))
            .isInstanceOf(com.example.hms.exception.BusinessRuleException.class)
            .hasMessageContaining("past");
        verify(mfaService, never()).requireStepUp(any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void archiveAndDefaultPurgeDateComeFromTheInjectedClock() {
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        service.archive(hospitalId, withReason("offboarded"), null);
        assertThat(hospital.getArchivedAt()).isEqualTo(NOW);

        HospitalLifecycleResponseDTO result = service.schedulePurge(hospitalId, withReason("retention"), null);
        assertThat(result.getPurgeScheduledFor()).isEqualTo(NOW.plus(30, ChronoUnit.DAYS));
    }

    @Test
    void anExplicitPurgeDateIsHonoured_notReplacedByTheDefault() {
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));
        service.archive(hospitalId, withReason("offboarded"), null);
        Instant picked = NOW.plus(90, ChronoUnit.DAYS);

        HospitalLifecycleResponseDTO result = service.schedulePurge(hospitalId,
            TenantLifecycleActionRequestDTO.builder().reason("retention").purgeScheduledFor(picked).build(), null);

        assertThat(result.getPurgeScheduledFor()).isEqualTo(picked);
    }

    @Test
    void thePortalsPurgeBody_bindsToPurgeScheduledFor() throws Exception {
        // The hospital dialog once sent `scheduledFor`, which Jackson ignored:
        // the picked day was dropped and the 30-day default used.
        var mapper = tools.jackson.databind.json.JsonMapper.builder()
            .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

        TenantLifecycleActionRequestDTO bound = mapper.readValue(
            "{\"reason\":\"retention\",\"purgeScheduledFor\":\"2099-06-01T00:00:00Z\"}",
            TenantLifecycleActionRequestDTO.class);

        assertThat(bound.getPurgeScheduledFor()).isEqualTo(Instant.parse("2099-06-01T00:00:00Z"));
    }

    // ── Purge scheduling is refused for now (owner decision 2026-12-26) ──

    @Test
    void schedulePurgeIsRefusedByDefault_beforeAnythingIsReadOrWritten() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        hospital.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        TenantLifecycleActionRequestDTO req = withReason("retention expired");

        assertThatThrownBy(() -> service.schedulePurge(hospitalId, req, "12345678"))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((BusinessRuleException) e).getMessageKey())
                .isEqualTo("hospital.lifecycle.purgeSchedulingUnavailable"));

        assertThat(hospital.getLifecycleState()).isEqualTo(HospitalLifecycleState.ARCHIVED);
        assertThat(hospital.getPurgeScheduledFor()).isNull();
        verify(hospitalRepository, never()).save(any(Hospital.class));
        verify(auditEventLogService, never()).logEvent(any());
        org.mockito.Mockito.verifyNoInteractions(mfaService);
    }

    @Test
    void anArchivedHospitalIsNotOfferedThePurge_butCanStillBeRestored() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        hospital.setLifecycleState(HospitalLifecycleState.ARCHIVED);
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(hospital));

        HospitalLifecycleResponseDTO result = service.getLifecycle(hospitalId);

        assertThat(result.isCanSchedulePurge()).isFalse();
        assertThat(result.isCanRestore()).isTrue();
    }

    @Test
    void aPurgeAlreadyScheduledCanStillBeCancelled_whileSchedulingIsRefused() {
        ReflectionTestUtils.setField(service, "purgeSchedulingEnabled", false);
        hospital.setLifecycleState(HospitalLifecycleState.PENDING_PURGE);
        hospital.setPurgeScheduledFor(NOW.plusSeconds(3600));
        when(hospitalRepository.findByIdForUpdate(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.save(any(Hospital.class))).thenAnswer(inv -> inv.getArgument(0));

        HospitalLifecycleResponseDTO result = service.cancelPurge(hospitalId, null);

        assertThat(result.getLifecycleState()).isEqualTo(HospitalLifecycleState.ARCHIVED);
        assertThat(result.isCanSchedulePurge()).isFalse();
        assertThat(result.isCanRestore()).isTrue();
    }
}
