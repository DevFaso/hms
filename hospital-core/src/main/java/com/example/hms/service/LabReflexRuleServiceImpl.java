package com.example.hms.service;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabReflexRuleMapper;
import com.example.hms.model.LabReflexRule;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.LabReflexRuleRequestDTO;
import com.example.hms.payload.dto.LabReflexRuleResponseDTO;
import com.example.hms.repository.LabReflexRuleRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.example.hms.config.SecurityConstants.ROLE_HOSPITAL_ADMIN;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_DIRECTOR;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_MANAGER;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_SCIENTIST;
import static com.example.hms.config.SecurityConstants.ROLE_QUALITY_MANAGER;

/**
 * A reflex rule has no hospital of its own: it is maintained where its TRIGGER
 * test is defined.
 * <ul>
 *   <li>a trigger shared by the platform (no hospital): the rule fires at every
 *       hospital, so only a super-admin maintains it;</li>
 *   <li>a trigger defined by a hospital: the rule is maintained by the lab
 *       roles acting at that hospital, or by a super-admin who selected it.</li>
 * </ul>
 * The test a rule orders is either shared, or defined at the trigger's own
 * hospital. The list is the platform's rules plus the acting hospital's own
 * (every rule in a super-admin's global view), as the test catalogue is read.
 */
@Service
@RequiredArgsConstructor
public class LabReflexRuleServiceImpl implements LabReflexRuleService {

    private static final String RULE_NOT_FOUND = "reflexrule.notfound";
    private static final String DEFINITION_NOT_FOUND = "labtestdef.notfound";

    /** The lab roles that maintain a hospital's rules, as the controller admits them, checked AT that hospital. */
    static final Set<String> MAINTAIN_ROLES = Set.of(
        ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_HOSPITAL_ADMIN);

    private final LabReflexRuleRepository reflexRuleRepository;
    private final LabTestDefinitionRepository labTestDefinitionRepository;
    private final LabReflexRuleMapper reflexRuleMapper;
    private final ActingScopeResolver actingScopeResolver;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;

    @Override
    @Transactional
    public LabReflexRuleResponseDTO createRule(LabReflexRuleRequestDTO request, Locale locale) {
        validateRequest(request);
        LabTestDefinition triggerDef = loadTestDef(request.getTriggerTestDefinitionId());
        assertMayMaintain(triggerDef, DEFINITION_NOT_FOUND);
        LabTestDefinition reflexDef  = loadTestDef(request.getReflexTestDefinitionId());
        assertOrderedTestWithinScope(triggerDef, reflexDef);

        LabReflexRule rule = LabReflexRule.builder()
            .triggerTestDefinition(triggerDef)
            .condition(canonicalCondition(request.getCondition()))
            .reflexTestDefinition(reflexDef)
            .active(request.isActive())
            .description(request.getDescription())
            .build();

        return reflexRuleMapper.toResponseDTO(reflexRuleRepository.save(rule));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabReflexRuleResponseDTO> getAllRules(Locale locale) {
        ActingScope scope = actingScopeResolver.current();
        List<LabReflexRule> rows = scope instanceof ActingScope.Global
            ? reflexRuleRepository.findAll()
            : reflexRuleRepository.findVisibleAt(scope instanceof ActingScope.Pinned pinned ? pinned.hospitalId() : null);
        return rows.stream()
            .map(reflexRuleMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional
    public LabReflexRuleResponseDTO updateRule(UUID id, LabReflexRuleRequestDTO request, Locale locale) {
        LabReflexRule rule = reflexRuleRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(RULE_NOT_FOUND));
        // Authority over the rule as it stands, before anything in the request is applied.
        assertMayMaintain(rule.getTriggerTestDefinition(), RULE_NOT_FOUND);

        if (!request.isActive() && request.getTriggerTestDefinitionId() == null
                && request.getReflexTestDefinitionId() == null && request.getCondition() == null
                && request.getDescription() == null) {
            rule.setActive(false);
            return reflexRuleMapper.toResponseDTO(reflexRuleRepository.save(rule));
        }
        if (request.getCondition() != null && !request.getCondition().isBlank()) {
            rule.setCondition(canonicalCondition(request.getCondition()));
        } else if (request.isActive()) {
            if (rule.getCondition() == null || rule.getCondition().isBlank()) {
                throw new FieldBusinessException("condition", "lab.reflex.conditionRequired");
            }
            rule.setCondition(canonicalCondition(rule.getCondition()));
        }
        rule.setActive(request.isActive());
        if (request.getDescription() != null) {
            rule.setDescription(request.getDescription());
        }
        if (request.getTriggerTestDefinitionId() != null) {
            LabTestDefinition newTrigger = loadTestDef(request.getTriggerTestDefinitionId());
            // ...and over the rule as it would become.
            assertMayMaintain(newTrigger, DEFINITION_NOT_FOUND);
            rule.setTriggerTestDefinition(newTrigger);
        }
        if (request.getReflexTestDefinitionId() != null) {
            rule.setReflexTestDefinition(loadTestDef(request.getReflexTestDefinitionId()));
        }
        assertOrderedTestWithinScope(rule.getTriggerTestDefinition(), rule.getReflexTestDefinition());
        return reflexRuleMapper.toResponseDTO(reflexRuleRepository.save(rule));
    }

    /**
     * The caller may write a rule whose trigger is {@code trigger}: a shared
     * trigger needs a verified super-admin; a hospital's trigger needs the
     * request pinned to that hospital (another hospital's is answered as
     * {@code notFoundKey}, as an unknown id) and, for anyone but a
     * super-admin, a lab role held there.
     */
    private void assertMayMaintain(LabTestDefinition trigger, String notFoundKey) {
        UUID owner = hospitalIdOf(trigger);
        if (owner == null) {
            if (!actingScopeResolver.isVerifiedSuperAdmin()) {
                throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("lab.reflex.sharedTrigger.superAdminOnly"));
            }
            return;
        }
        UUID acting = actingScopeResolver.requirePinned();
        if (!owner.equals(acting)) {
            throw new ResourceNotFoundException(notFoundKey);
        }
        if (actingScopeResolver.isVerifiedSuperAdmin()) {
            return;
        }
        UUID userId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        if (userId == null || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(userId, owner, MAINTAIN_ROLES)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolveOrRaw("lab.reflex.hospitalTrigger.labRoleRequired"));
        }
    }

    /**
     * The test a rule orders is shared, or defined at the trigger's hospital. A
     * shared rule fires everywhere, so it may only order a shared test; a
     * hospital's rule never names another hospital's test (answered as an
     * unknown test).
     */
    private static void assertOrderedTestWithinScope(LabTestDefinition trigger, LabTestDefinition ordered) {
        UUID orderedOwner = hospitalIdOf(ordered);
        if (orderedOwner == null) {
            return;
        }
        UUID triggerOwner = hospitalIdOf(trigger);
        if (triggerOwner == null) {
            throw new FieldBusinessException("reflexTestDefinitionId", "lab.reflex.sharedTrigger.sharedTestOnly");
        }
        if (!orderedOwner.equals(triggerOwner)) {
            throw new ResourceNotFoundException(DEFINITION_NOT_FOUND);
        }
    }

    private static UUID hospitalIdOf(LabTestDefinition definition) {
        return definition != null && definition.getHospital() != null ? definition.getHospital().getId() : null;
    }

    static String canonicalCondition(String condition) {
        var json = new tools.jackson.databind.ObjectMapper();
        try {
            var root = json.readTree(condition);
            if (root instanceof tools.jackson.databind.node.ObjectNode object
                && (object.has("thresholdOperator") || object.has("thresholdValue"))) {
                String op = object.path("thresholdOperator").asString("").trim().toUpperCase(java.util.Locale.ROOT);
                String canonical = switch (op) {
                    case ">", "GT" -> "GT";
                    case ">=", "GTE" -> "GTE";
                    case "<", "LT" -> "LT";
                    case "<=", "LTE" -> "LTE";
                    default -> null;
                };
                if (canonical == null || !object.path("thresholdValue").isNumber()) {
                    throw new FieldBusinessException("condition", "lab.reflex.invalidThreshold");
                }
                object.put("thresholdOperator", canonical);
                return json.writeValueAsString(object);
            }
            return condition.trim();
        } catch (tools.jackson.core.JacksonException ex) {
            throw new FieldBusinessException("condition", "lab.reflex.invalidThreshold");
        }
    }

    private void validateRequest(LabReflexRuleRequestDTO request) {
        // QA round 29 sweep (D1318 class): the three named in one answer, not one per request.
        com.example.hms.exception.RequiredFields.check()
            .requireValue(request.getTriggerTestDefinitionId(), "triggerTestDefinitionId", "lab.reflex.trigger.required")
            .requireValue(request.getReflexTestDefinitionId(), "reflexTestDefinitionId", "lab.reflex.reflex.required")
            .requireValue(request.getCondition(), "condition", "lab.reflex.conditionRequired")
            .orThrow();
    }

    private LabTestDefinition loadTestDef(UUID id) {
        return labTestDefinitionRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(DEFINITION_NOT_FOUND));
    }
}
