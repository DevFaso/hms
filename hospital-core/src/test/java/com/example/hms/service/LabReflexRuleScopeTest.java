package com.example.hms.service;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabReflexRuleMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabReflexRule;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.LabReflexRuleRequestDTO;
import com.example.hms.payload.dto.LabReflexRuleResponseDTO;
import com.example.hms.repository.LabReflexRuleRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A reflex rule is maintained where its trigger test is defined: a rule on a
 * shared test by a super-admin only, a rule on a hospital's test by the lab
 * roles acting at that hospital (or a super-admin who selected it). The test
 * a rule orders is shared or defined at the trigger's hospital, and the list
 * is the shared rules plus the acting hospital's own.
 */
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LabReflexRuleScopeTest {

    @Mock private LabReflexRuleRepository reflexRuleRepository;
    @Mock private LabTestDefinitionRepository labTestDefinitionRepository;
    @Mock private LabReflexRuleMapper reflexRuleMapper;
    @Mock private ActingScopeResolver actingScopeResolver;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;

    @InjectMocks private LabReflexRuleServiceImpl service;

    private final UUID h1 = UUID.randomUUID();
    private final UUID h2 = UUID.randomUUID();
    private final UUID labManager = UUID.randomUUID();

    private LabTestDefinition sharedTrigger;
    private LabTestDefinition sharedOrdered;
    private LabTestDefinition h1Trigger;
    private LabTestDefinition h1Ordered;
    private LabTestDefinition h2Trigger;
    private LabTestDefinition h2Ordered;

    @BeforeEach
    void setUp() {
        sharedTrigger = definition(null);
        sharedOrdered = definition(null);
        h1Trigger = definition(h1);
        h1Ordered = definition(h1);
        h2Trigger = definition(h2);
        h2Ordered = definition(h2);
        when(reflexRuleRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(reflexRuleMapper.toResponseDTO(any())).thenReturn(new LabReflexRuleResponseDTO());
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    // ── the trigger test decides who maintains the rule ──────────────────────

    @Test
    void aLabManagerAtH1MayNotCreateARuleOnASharedTest() {
        actAsLabManagerAt(h1);

        assertThatThrownBy(() -> service.createRule(request(sharedTrigger, sharedOrdered), Locale.ENGLISH))
            .isInstanceOf(ClientSafeAccessDeniedException.class)
            .hasMessageContaining("super-admin");
        verify(reflexRuleRepository, never()).save(any());
    }

    @Test
    void aLabManagerAtH1CreatesARuleOnH1sOwnTest() {
        actAsLabManagerAt(h1);

        assertThatCode(() -> service.createRule(request(h1Trigger, h1Ordered), Locale.ENGLISH)).doesNotThrowAnyException();
        assertThatCode(() -> service.createRule(request(h1Trigger, sharedOrdered), Locale.ENGLISH)).doesNotThrowAnyException();
        verify(assignmentRepository, org.mockito.Mockito.atLeastOnce())
            .existsActiveByUserAndHospitalAndAnyRoleCode(eq(labManager), eq(h1), any());
    }

    @Test
    void aLabManagerAtH1MayNotCreateARuleOnH2sTest() {
        actAsLabManagerAt(h1);

        assertThatThrownBy(() -> service.createRule(request(h2Trigger, h2Ordered), Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(reflexRuleRepository, never()).save(any());
    }

    @Test
    void aCallerPinnedAtH1WithoutALabRoleThereMayNotWriteH1sRule() {
        actAsLabManagerAt(h1);
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(labManager), eq(h1), any()))
            .thenReturn(false);

        assertThatThrownBy(() -> service.createRule(request(h1Trigger, h1Ordered), Locale.ENGLISH))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        verify(reflexRuleRepository, never()).save(any());
    }

    @Test
    void aSuperAdminMaintainsARuleOnASharedTest() {
        actAsSuperAdmin(null);

        assertThatCode(() -> service.createRule(request(sharedTrigger, sharedOrdered), Locale.ENGLISH)).doesNotThrowAnyException();

        LabReflexRule shared = rule(sharedTrigger, sharedOrdered);
        when(reflexRuleRepository.findById(shared.getId())).thenReturn(Optional.of(shared));
        assertThatCode(() -> service.updateRule(shared.getId(), deactivate(shared), Locale.ENGLISH)).doesNotThrowAnyException();
        assertThat(shared.isActive()).isFalse();
    }

    @Test
    void aSuperAdminWritesAHospitalsRuleOnlyWithThatHospitalSelected() {
        actAsSuperAdmin(h1);
        assertThatCode(() -> service.createRule(request(h1Trigger, h1Ordered), Locale.ENGLISH)).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.createRule(request(h2Trigger, h2Ordered), Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);

        actAsSuperAdmin(null);
        assertThatThrownBy(() -> service.createRule(request(h1Trigger, h1Ordered), Locale.ENGLISH))
            .isInstanceOf(HospitalScopeRefusedException.class);
    }

    // ── an existing rule, by id ──────────────────────────────────────────────

    @Test
    void aLabManagerAtH1MayNotUpdateOrDeactivateH2sRuleById() {
        actAsLabManagerAt(h1);
        LabReflexRule h2Rule = rule(h2Trigger, h2Ordered);
        when(reflexRuleRepository.findById(h2Rule.getId())).thenReturn(Optional.of(h2Rule));

        assertThatThrownBy(() -> service.updateRule(h2Rule.getId(), deactivate(h2Rule), Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(h2Rule.isActive()).isTrue();
        verify(reflexRuleRepository, never()).save(any());
    }

    @Test
    void aLabManagerAtH1MayNotDeactivateASharedRule() {
        actAsLabManagerAt(h1);
        LabReflexRule shared = rule(sharedTrigger, sharedOrdered);
        when(reflexRuleRepository.findById(shared.getId())).thenReturn(Optional.of(shared));

        assertThatThrownBy(() -> service.updateRule(shared.getId(), deactivate(shared), Locale.ENGLISH))
            .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(shared.isActive()).isTrue();
    }

    @Test
    void aLabManagerAtH1MayNotMoveH1sRuleOntoASharedOrH2Trigger() {
        actAsLabManagerAt(h1);
        LabReflexRule h1Rule = rule(h1Trigger, sharedOrdered);
        when(reflexRuleRepository.findById(h1Rule.getId())).thenReturn(Optional.of(h1Rule));

        LabReflexRuleRequestDTO toShared = deactivate(h1Rule);
        toShared.setTriggerTestDefinitionId(sharedTrigger.getId());
        assertThatThrownBy(() -> service.updateRule(h1Rule.getId(), toShared, Locale.ENGLISH))
            .isInstanceOf(ClientSafeAccessDeniedException.class);

        LabReflexRuleRequestDTO toH2 = deactivate(h1Rule);
        toH2.setTriggerTestDefinitionId(h2Trigger.getId());
        assertThatThrownBy(() -> service.updateRule(h1Rule.getId(), toH2, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(h1Rule.getTriggerTestDefinition()).isSameAs(h1Trigger);
        verify(reflexRuleRepository, never()).save(any());
    }

    // ── the ordered test ─────────────────────────────────────────────────────

    @Test
    void aRuleOnH1sTestMayNotOrderH2sTest() {
        actAsLabManagerAt(h1);
        assertThatThrownBy(() -> service.createRule(request(h1Trigger, h2Ordered), Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);

        LabReflexRule h1Rule = rule(h1Trigger, h1Ordered);
        when(reflexRuleRepository.findById(h1Rule.getId())).thenReturn(Optional.of(h1Rule));
        LabReflexRuleRequestDTO toH2Test = deactivate(h1Rule);
        toH2Test.setReflexTestDefinitionId(h2Ordered.getId());
        assertThatThrownBy(() -> service.updateRule(h1Rule.getId(), toH2Test, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(reflexRuleRepository, never()).save(any());
    }

    @Test
    void aRuleOnASharedTestOrdersASharedTestOnly() {
        actAsSuperAdmin(h1);
        assertThatThrownBy(() -> service.createRule(request(sharedTrigger, h1Ordered), Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "reflexTestDefinitionId")
            .hasMessageContaining("shared test");
        verify(reflexRuleRepository, never()).save(any());
    }

    // ── the list ─────────────────────────────────────────────────────────────

    @Test
    void theListAtH1IsTheSharedRulesAndH1sOwn() {
        actAsLabManagerAt(h1);
        LabReflexRule mine = rule(h1Trigger, h1Ordered);
        when(reflexRuleRepository.findVisibleAt(h1)).thenReturn(List.of(mine));

        assertThat(service.getAllRules(Locale.ENGLISH)).hasSize(1);
        verify(reflexRuleRepository).findVisibleAt(h1);
        verify(reflexRuleRepository, never()).findAll();
    }

    @Test
    void aSuperAdminInGlobalViewListsEveryRule() {
        actAsSuperAdmin(null);
        when(reflexRuleRepository.findAll()).thenReturn(List.of());

        service.getAllRules(Locale.ENGLISH);

        verify(reflexRuleRepository).findAll();
        verify(reflexRuleRepository, never()).findVisibleAt(any());
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void actAsLabManagerAt(UUID hospitalId) {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(labManager).build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(false);
        when(actingScopeResolver.current()).thenReturn(new ActingScope.Pinned(hospitalId, ActingScope.Source.HEADER));
        when(actingScopeResolver.requirePinned()).thenReturn(hospitalId);
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(eq(labManager), eq(hospitalId), any()))
            .thenReturn(true);
    }

    private void actAsSuperAdmin(UUID selectedHospitalId) {
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
        if (selectedHospitalId == null) {
            when(actingScopeResolver.current()).thenReturn(new ActingScope.Global(UUID.randomUUID()));
            when(actingScopeResolver.requirePinned()).thenThrow(new HospitalScopeRefusedException("Select a hospital"));
        } else {
            when(actingScopeResolver.current()).thenReturn(new ActingScope.Pinned(selectedHospitalId, ActingScope.Source.HEADER));
            org.mockito.Mockito.doReturn(selectedHospitalId).when(actingScopeResolver).requirePinned();
        }
    }

    private LabTestDefinition definition(UUID hospitalId) {
        LabTestDefinition definition = new LabTestDefinition();
        definition.setId(UUID.randomUUID());
        if (hospitalId != null) {
            Hospital hospital = new Hospital();
            hospital.setId(hospitalId);
            definition.setHospital(hospital);
        }
        when(labTestDefinitionRepository.findById(definition.getId())).thenReturn(Optional.of(definition));
        return definition;
    }

    private static LabReflexRule rule(LabTestDefinition trigger, LabTestDefinition ordered) {
        LabReflexRule rule = LabReflexRule.builder()
            .triggerTestDefinition(trigger).reflexTestDefinition(ordered)
            .condition("{\"severityFlag\":\"ABNORMAL\"}").active(true).build();
        rule.setId(UUID.randomUUID());
        return rule;
    }

    private static LabReflexRuleRequestDTO request(LabTestDefinition trigger, LabTestDefinition ordered) {
        return LabReflexRuleRequestDTO.builder()
            .triggerTestDefinitionId(trigger.getId())
            .reflexTestDefinitionId(ordered.getId())
            .condition("{\"severityFlag\":\"ABNORMAL\"}")
            .active(true)
            .build();
    }

    /** What the portal's toggle sends: the rule as it is, with the active flag off. */
    private static LabReflexRuleRequestDTO deactivate(LabReflexRule rule) {
        return LabReflexRuleRequestDTO.builder()
            .triggerTestDefinitionId(rule.getTriggerTestDefinition().getId())
            .reflexTestDefinitionId(rule.getReflexTestDefinition().getId())
            .condition(rule.getCondition())
            .active(false)
            .build();
    }
}
