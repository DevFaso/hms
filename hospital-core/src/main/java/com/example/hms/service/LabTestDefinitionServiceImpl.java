package com.example.hms.service;

import static com.example.hms.config.SecurityConstants.*;

import com.example.hms.enums.LabTestDefinitionApprovalStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.mapper.LabTestDefinitionMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.LabTestReferenceRange;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LabTestDefinitionApprovalRequestDTO;
import com.example.hms.payload.dto.LabTestDefinitionRequestDTO;
import com.example.hms.payload.dto.LabTestDefinitionResponseDTO;
import com.example.hms.payload.dto.LabTestReferenceRangeDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.SecurityUtils;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.terminology.TerminologyCodes;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import com.example.hms.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class LabTestDefinitionServiceImpl implements LabTestDefinitionService {

    private static final String LAB_TEST_DEFINITION_NOT_FOUND = "labtestdefinition.notfound";
    private static final String CURRENT_USER_RESOLUTION_ERROR = "Unable to resolve current user context";
    private static final String ASSIGNMENT_NOT_FOUND = "assignment.notfound";

    private final LabTestDefinitionRepository repository;
    private final LabTestDefinitionMapper mapper;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final UserRepository userRepository;
    private final HospitalRepository hospitalRepository;
    private final ActingScopeResolver actingScopeResolver;
    /** QA D213: each approval step is audited by name. */
    private final com.example.hms.service.AuditEventLogService auditEventLogService;
    private final com.example.hms.repository.LabOrderRepository labOrderRepository;

    /** Roles that may author or edit a definition AT a hospital (D30: checked at that hospital). */
    private static final Set<String> HOSPITAL_MANAGE_ROLES = Set.of(
        ROLE_HOSPITAL_ADMIN, ROLE_LAB_MANAGER, ROLE_SUPER_ADMIN, ROLE_LAB_SCIENTIST, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER);

    @Override
    // QA D6501 review: one transaction, so the point-of-care audit is built (hospital name read) inside it
    // and written after its commit, never against a row committed on its own.
    @org.springframework.transaction.annotation.Transactional
    public LabTestDefinitionResponseDTO create(LabTestDefinitionRequestDTO dto) {
        requireOrderedRanges(dto.getReferenceRanges(), REFERENCE_RANGES_FIELD);
        requireValidComponents(dto.getComponents());
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to lab test creation");
        }

        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));

        // D30: a definition belongs to the hospital it was authored at. It was
        // saved with hospital_id NULL whatever the caller sent - a global row
        // every other tenant read, whose own author then got 403 on its
        // reference ranges because global rows are super-admin only.
        UserRoleHospitalAssignment assignment = null;
        Hospital hospital = null;
        if (dto.getAssignmentId() != null) {
            assignment = assignmentRepository.findById(dto.getAssignmentId())
                .orElseThrow(() -> new ResourceNotFoundException(ASSIGNMENT_NOT_FOUND));
            assertOwnAssignment(currentUser, assignment);
            hospital = assignment.getHospital();
            if (hospital == null) {
                throw new IllegalStateException(com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.assignmentNoHospital"));
            }
            assertWithinActiveScope(currentUser, hospital.getId());
            assertUserCanManageHospitalId(currentUser, hospital.getId());
        } else if (!isSuperAdmin(currentUser)) {
            // No assignment named: the active hospital is the scope. Only a
            // super-admin creates a global (hospital-less) definition.
            UUID activeHospitalId = pinnedHospitalId();
            if (activeHospitalId == null) {
                throw new AccessDeniedException("Only Super Admins may manage global lab test definitions.");
            }
            assertUserCanManageHospitalId(currentUser, activeHospitalId);
            hospital = hospitalRepository.findById(activeHospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", activeHospitalId));
        }

        dto.setLoincCode(TerminologyCodes.normalizeAndRequireValidLoinc(dto.getLoincCode()));
        // QA D1120: a code already live in this catalogue is refused, not
        // silently duplicated; a changed test is a new version of it.
        requireCodeFree(dto.getTestCode(), hospital != null ? hospital.getId() : null, null);
        // QA D2730: which tests are sensitive is the lab director's decision.
        if (dto.getSensitivityCategory() != null) {
            assertMayClassify(currentUser, hospital != null ? hospital.getId() : null);
        }
        // QA D6501: point-of-care decides who may enter this test's results - the lab director's call.
        if (Boolean.TRUE.equals(dto.getPointOfCare())) {
            assertMayMarkPointOfCare(currentUser, hospital != null ? hospital.getId() : null);
        }
        LabTestDefinition entity = mapper.toEntity(dto, assignment);
        requirePointOfCareAllowed(entity);
        entity.setHospital(hospital);
        LabTestDefinition created = repository.save(entity);
        if (created.isPointOfCare()) {
            auditPointOfCareChange(currentUser, created, false, true);
        }
        return mapper.toDto(created);
    }

    /**
     * QA D1120: refuses {@code testCode} when a definition that is not
     * retired already carries it in the same catalogue (the hospital's, or the
     * global one for a null hospital), other than {@code selfId}. A second
     * "K" was accepted silently and linked to nothing, so a live range could
     * be changed only by retiring the old definition and starting again.
     */
    private void requireCodeFree(String testCode, UUID hospitalId, UUID selfId) {
        if (testCode == null || testCode.isBlank()) {
            return;
        }
        String code = testCode.trim();
        List<LabTestDefinition> live = hospitalId != null
            ? repository.findLiveByCodeAtHospital(code, hospitalId)
            : repository.findLiveGlobalByCode(code);
        boolean taken = live != null && live.stream().anyMatch(other -> !Objects.equals(other.getId(), selfId));
        if (taken) {
            // QA D1338 (round 29): still a 409, now marked on the code field.
            throw new com.example.hms.exception.ConflictException("testCode:"
                + com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.duplicateCode",
                    code.toUpperCase(Locale.ROOT)));
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public LabTestDefinitionResponseDTO createNewVersion(UUID id) {
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to lab test versioning");
        }
        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));
        LabTestDefinition current = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));
        // Authored like a new definition, at the definition's own hospital.
        assertCanManage(currentUser, current);
        // Only the live version is versioned: a draft is edited in place, and a
        // retired one is history.
        if (current.getApprovalStatus() != LabTestDefinitionApprovalStatus.ACTIVE) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.versionOnlyActive"));
        }
        // One version in progress at a time: a second one would race the first
        // to replace the same live definition.
        boolean inProgress = repository.findBySupersedesDefinitionId(current.getId()).stream()
            .anyMatch(next -> next.getApprovalStatus() != LabTestDefinitionApprovalStatus.RETIRED);
        if (inProgress) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.versionInProgress"));
        }
        LabTestDefinition next = LabTestDefinition.builder()
            .testCode(current.getTestCode())
            .name(current.getName())
            .category(current.getCategory())
            .culture(current.isCulture())
            .bloodGrouping(current.isBloodGrouping())
            .description(current.getDescription())
            .sampleType(current.getSampleType())
            .unit(current.getUnit())
            .loincCode(current.getLoincCode())
            .loincDisplay(current.getLoincDisplay())
            .preparationInstructions(current.getPreparationInstructions())
            .turnaroundTimeMinutes(current.getTurnaroundTimeMinutes())
            .expectedResult(current.getExpectedResult())
            .qualitativeChoices(current.getQualitativeChoices())
            .pointOfCare(current.isPointOfCare())
            .sensitivityCategory(current.getSensitivityCategory())
            .referenceRanges(copyRanges(current.getReferenceRanges()))
            .components(copyComponents(current.getComponents()))
            .assignment(current.getAssignment())
            .hospital(current.getHospital())
            // A DRAFT, not orderable, through the same four-eyes approval.
            .active(false)
            .approvalStatus(LabTestDefinitionApprovalStatus.DRAFT)
            .supersedesDefinitionId(current.getId())
            .versionNumber((current.getVersionNumber() != null ? current.getVersionNumber() : 1) + 1)
            .build();
        LabTestDefinition saved = repository.save(next);
        auditApprovalStep(currentUser, saved, "NEW_VERSION", false);
        return mapper.toDto(saved);
    }

    private static UUID hospitalIdOf(LabTestDefinition definition) {
        return definition.getHospital() != null ? definition.getHospital().getId() : null;
    }

    /** r63: a new version carries its own copy of the panel's components and their ranges. */
    private static List<com.example.hms.model.LabTestComponent> copyComponents(
            List<com.example.hms.model.LabTestComponent> components) {
        List<com.example.hms.model.LabTestComponent> copies = new java.util.ArrayList<>();
        if (components != null) {
            components.stream().filter(Objects::nonNull).forEach(component -> copies.add(
                component.toBuilder().referenceRanges(copyRanges(component.getReferenceRanges())).build()));
        }
        return copies;
    }

    /**
     * r63 (NFS panels): each component's ranges obey the rules a test's own
     * ranges do, and two components of one panel never share a code.
     */
    static void requireValidComponents(List<com.example.hms.payload.dto.LabTestComponentDTO> components) {
        if (components == null) {
            return;
        }
        java.util.Set<String> codes = new java.util.HashSet<>();
        for (int i = 0; i < components.size(); i++) {
            com.example.hms.payload.dto.LabTestComponentDTO component = components.get(i);
            if (component == null) {
                continue;
            }
            String field = "components[" + i + "]";
            if (component.getCode() == null || component.getCode().isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException(field + ".code", "lab.component.codeRequired");
            }
            if (component.getName() == null || component.getName().isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException(field + ".name", "lab.component.nameRequired");
            }
            if (!codes.add(component.getCode().trim().toUpperCase(java.util.Locale.ROOT))) {
                throw new com.example.hms.exception.FieldBusinessException(field + ".code", "lab.component.duplicateCode",
                    component.getCode().trim());
            }
            requireOrderedRanges(component.getReferenceRanges(), field + ".referenceRanges");
        }
    }

    /**
     * r63: a panel's components carry reference ranges, so they lock with the
     * test's own ranges (QA D159) once the definition is under review.
     */
    private void assertComponentsEditable(LabTestDefinition definition,
                                          List<com.example.hms.model.LabTestComponent> proposed) {
        if (!RANGES_LOCKED.contains(definition.getApprovalStatus())) {
            return;
        }
        List<com.example.hms.model.LabTestComponent> current = definition.getComponents() == null
            ? List.of() : definition.getComponents();
        List<com.example.hms.model.LabTestComponent> next = proposed == null ? List.of() : proposed;
        if (!current.equals(next)) {
            throw new IllegalStateException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                "lab.definition.rangesLocked", statusLabel(definition.getApprovalStatus())));
        }
    }

    /** QA D1120: the ranges as independent copies, every field kept, so editing the draft never touches the live ones. */
    private static List<com.example.hms.model.LabTestReferenceRange> copyRanges(
            List<com.example.hms.model.LabTestReferenceRange> ranges) {
        List<com.example.hms.model.LabTestReferenceRange> copies = new java.util.ArrayList<>();
        if (ranges != null) {
            ranges.stream().filter(Objects::nonNull).forEach(range -> copies.add(range.toBuilder().build()));
        }
        return copies;
    }

    /**
     * QA D1120: activating a version retires the one it replaces, in the same
     * transaction, so the test code is live exactly once. Its orders and
     * results keep pointing at it: they were graded against it as it stood.
     */
    private void retireSupersededVersion(User currentUser, LabTestDefinition activated) {
        if (activated.getSupersedesDefinitionId() == null) {
            return;
        }
        repository.findById(activated.getSupersedesDefinitionId())
            .filter(previous -> previous.getApprovalStatus() != LabTestDefinitionApprovalStatus.RETIRED)
            // Only in the same catalogue: a link never reaches another hospital's definition.
            .filter(previous -> Objects.equals(hospitalIdOf(previous), hospitalIdOf(activated)))
            .ifPresent(previous -> {
                previous.setApprovalStatus(LabTestDefinitionApprovalStatus.RETIRED);
                previous.setActive(false);
                LabTestDefinition retired = repository.save(previous);
                auditApprovalStep(currentUser, retired, "RETIRE_SUPERSEDED", false);
            });
    }

    @Override
    public LabTestDefinitionResponseDTO getById(UUID id) {
        LabTestDefinition definition = repository.findById(id)
            .filter(this::isVisibleToCaller)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));
        return mapper.toDto(definition);
    }

    /**
     * D30: the catalog a caller reads is the global rows plus their active
     * hospital's own. A super-admin in global view (no active hospital) reads
     * every row; anyone else with no active hospital reads the global rows.
     */
    @Override
    public List<LabTestDefinitionResponseDTO> getAll() {
        ActingScope scope = actingScopeResolver.current();
        List<LabTestDefinition> rows = scope instanceof ActingScope.Global
            ? repository.findAll()
            : repository.findVisibleAt(pinnedHospitalIdOf(scope));
        return rows.stream()
                .map(mapper::toDto)
                .toList();
    }

    @Override
    public List<LabTestDefinitionResponseDTO> getActiveByHospital(UUID hospitalId) {
        // The path id is a claim, not a scope.
        if (hospitalId != null && !mayReadHospital(hospitalId)) {
            throw new AccessDeniedException("Not permitted to read this hospital's lab test catalog.");
        }
        List<LabTestDefinition> globalDefinitions = repository.findByHospitalIsNullAndActiveTrue();
        List<LabTestDefinition> hospitalDefinitions = hospitalId != null
            ? repository.findByHospital_IdAndActiveTrue(hospitalId)
            : List.of();

        Map<String, LabTestDefinition> deduplicated = new LinkedHashMap<>();
        // QA D535: the active catalog lists only what may be ordered.
        hospitalDefinitions.stream().filter(LabTestDefinition::isOrderable)
            .forEach(def -> deduplicated.put(def.getTestCode(), def));
        globalDefinitions.stream().filter(LabTestDefinition::isOrderable)
            .forEach(def -> deduplicated.putIfAbsent(def.getTestCode(), def));

        return deduplicated.values().stream()
                .map(mapper::toDto)
                .toList();
    }

    /**
     * r66 D2902: one transaction. Without it {@code repository.save} committed on its own and the
     * sensitivity audit that follows read the definition's hospital, a lazy proxy whose session had just
     * closed (open-in-view is off): the director was answered 500 for a change that WAS saved, and the
     * audit of it was never written. Inside the transaction the audit request is built from loaded rows,
     * is written after the commit ({@code TransactionCallbacks.afterCommit}), and a refused edit saves
     * nothing.
     */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public LabTestDefinitionResponseDTO update(UUID id, LabTestDefinitionRequestDTO dto) {
        requireOrderedRanges(dto.getReferenceRanges(), REFERENCE_RANGES_FIELD);
        requireValidComponents(dto.getComponents());
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to lab test update");
        }
        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));

        LabTestDefinition existing = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));

        assertCanManage(currentUser, existing);
        assertNotRetired(existing);

        dto.setLoincCode(TerminologyCodes.normalizeAndRequireValidLoinc(dto.getLoincCode()));

        applyAssignmentChange(dto, existing, currentUser);
        if (dto.getReferenceRanges() != null) {
            assertRangesEditable(existing, mapper.mapRangeDtosToEntities(dto.getReferenceRanges()));
        }
        if (dto.getComponents() != null) {
            assertComponentsEditable(existing, mapper.mapComponentDtosToEntities(dto.getComponents()));
        }
        assertClinicalFieldsEditable(existing, dto);
        // QA D1120: a version keeps the code of the test it replaces; any
        // other changed code must not already be live in the catalogue.
        if (dto.getTestCode() != null && !sameText(existing.getTestCode(), dto.getTestCode())) {
            if (existing.getSupersedesDefinitionId() != null) {
                throw new com.example.hms.exception.ConflictException(
                    com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.versionCodeFixed"));
            }
            requireCodeFree(dto.getTestCode(), existing.getHospital() != null ? existing.getHospital().getId() : null,
                existing.getId());
        }
        // Activation belongs to the approval workflow: an edit may switch a
        // definition off, never on (QA D159, same bypass as the ranges).
        if (Boolean.TRUE.equals(dto.getActive()) && !existing.isActive()) {
            throw new IllegalStateException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.activateViaApproval"));
        }
        // QA D2730: the tag a proxy's read obeys. Left out, it stays; a change
        // (or the explicit clear) is the lab director's, and is on the audit trail.
        com.example.hms.enums.SensitivityCategory tagBefore = existing.getSensitivityCategory();
        com.example.hms.enums.SensitivityCategory tagAfter = proposedSensitivity(dto, tagBefore);
        if (tagAfter != tagBefore) {
            assertMayClassify(currentUser, hospitalIdOf(existing));
        }
        // QA D6501: who may enter this test's results is the lab director's call, and audited.
        boolean pointOfCareBefore = existing.isPointOfCare();
        boolean pointOfCareAfter = dto.getPointOfCare() != null ? dto.getPointOfCare() : pointOfCareBefore;
        if (pointOfCareAfter != pointOfCareBefore) {
            assertMayMarkPointOfCare(currentUser, hospitalIdOf(existing));
        }
        mapper.updateEntityFromDto(dto, existing);
        requirePointOfCareAllowed(existing);
        existing.setSensitivityCategory(tagAfter);
        LabTestDefinition saved = repository.save(existing);
        if (tagAfter != tagBefore) {
            auditSensitivityChange(currentUser, saved, tagBefore, tagAfter);
        }
        if (pointOfCareAfter != pointOfCareBefore) {
            auditPointOfCareChange(currentUser, saved, pointOfCareBefore, pointOfCareAfter);
        }
        return mapper.toDto(saved);
    }

    /**
     * D30: an edit never moves a definition between hospitals (or into the
     * global catalog) - it used to null hospital_id on every save. A new
     * owning assignment must be the caller's own, at the same hospital.
     */
    private void applyAssignmentChange(LabTestDefinitionRequestDTO dto, LabTestDefinition existing, User currentUser) {
        if (dto.getAssignmentId() == null
            || (existing.getAssignment() != null && dto.getAssignmentId().equals(existing.getAssignment().getId()))) {
            return;
        }
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(dto.getAssignmentId())
            .orElseThrow(() -> new ResourceNotFoundException(ASSIGNMENT_NOT_FOUND));
        assertOwnAssignment(currentUser, assignment);
        UUID assignmentHospitalId = assignment.getHospital() != null ? assignment.getHospital().getId() : null;
        UUID definitionHospitalId = existing.getHospital() != null ? existing.getHospital().getId() : null;
        if (!Objects.equals(assignmentHospitalId, definitionHospitalId)) {
            throw new AccessDeniedException("A lab test definition cannot be moved to another hospital.");
        }
        existing.setAssignment(assignment);
    }

    @Override
    public void delete(UUID id) {
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to lab test deletion");
        }
        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));

        LabTestDefinition existing = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));
        assertCanManage(currentUser, existing);
        Objects.requireNonNull(existing, "Lab Test Definition reference cannot be null");
        // QA D601: a definition is clinical reference data. Once it has been
        // activated or ordered, its orders and released results point at it,
        // so it may only be retired (soft), never hard-deleted.
        if (!EnumSet.of(LabTestDefinitionApprovalStatus.DRAFT, LabTestDefinitionApprovalStatus.REJECTED)
                .contains(existing.getApprovalStatus())) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.deleteRetireInstead"));
        }
        if (labOrderRepository.existsByLabTestDefinition_Id(existing.getId())) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.deleteHasOrders"));
        }
        repository.delete(existing);
    }

    @Override
    public Page<LabTestDefinitionResponseDTO> search(String keyword, String unit, String category, Boolean active, LabTestDefinitionApprovalStatus approvalStatus, Pageable pageable) {
        Pageable normalizedPageable = normalizePageable(pageable);
        ActingScope scope = actingScopeResolver.current();
        UUID activeHospitalId = pinnedHospitalIdOf(scope);
        boolean everyHospital = scope instanceof ActingScope.Global;
        // QA D639: only the lab's configuration roles see the catalogue's
        // drafts and pending definitions; a clinician searching to order sees
        // only what can actually be ordered.
        if (!callerManagesCatalogue()) {
            active = Boolean.TRUE;
            approvalStatus = LabTestDefinitionApprovalStatus.ACTIVE;
        }
        User caller = currentUserOrNull();
        return repository.search(keyword, unit, category, active, approvalStatus,
                everyHospital, activeHospitalId, normalizedPageable)
                .map(definition -> withApproveHint(caller, definition));
    }

    /**
     * QA D722: the queue offered "Approve" to the QA reviewer and the server
     * then refused it. Whether this caller, as the reviewer, may also approve
     * (the sole-director exception) is decided here, so the UI shows the
     * button only when the server will accept it.
     */
    private LabTestDefinitionResponseDTO withApproveHint(User caller, LabTestDefinition definition) {
        LabTestDefinitionResponseDTO dto = mapper.toDto(definition);
        if (dto != null && caller != null
            && definition.getApprovalStatus() == LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL
            && reviewerIsApprover(caller, definition)) {
            dto.setReviewerMayApprove(isSoleDirector(caller, definition)
                && !caller.getId().equals(definition.getSubmittedById()));
        }
        return dto;
    }

    private User currentUserOrNull() {
        String username = SecurityUtils.getCurrentUsername();
        return username == null ? null : userRepository.findByUsername(username).orElse(null);
    }

    private static boolean callerManagesCatalogue() {
        org.springframework.security.core.Authentication auth =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return false;
        }
        return auth.getAuthorities().stream()
            .map(org.springframework.security.core.GrantedAuthority::getAuthority)
            .anyMatch(HOSPITAL_MANAGE_ROLES::contains);
    }

    private Pageable normalizePageable(Pageable pageable) {
        if (pageable == null) {
            return Pageable.unpaged();
        }

        if (pageable.isUnpaged()) {
            return pageable;
        }

        Sort sort = pageable.getSort();
        if (sort.isUnsorted()) {
            return pageable;
        }

        List<Sort.Order> mappedOrders = sort.stream()
            .map(order -> {
                String property = order.getProperty();
                String mappedProperty = mapSortProperty(property);
                if (mappedProperty.equals(property)) {
                    return order;
                }

                Sort.Order mapped = new Sort.Order(order.getDirection(), mappedProperty)
                    .with(order.getNullHandling());
                if (order.isIgnoreCase()) {
                    mapped = mapped.ignoreCase();
                }
                return mapped;
            })
            .toList();

        if (mappedOrders.isEmpty()) {
            return pageable;
        }

        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(mappedOrders));
    }

    private String mapSortProperty(String property) {
        if (property == null) {
            return "name";
        }
        return switch (property.toLowerCase()) {
            case "testname" -> "name";
            case "isactive" -> "active";
            default -> property;
        };
    }

    /** QA D2730: the tag an update asks for - cleared on the explicit flag, kept when the body names none. */
    private static com.example.hms.enums.SensitivityCategory proposedSensitivity(
            LabTestDefinitionRequestDTO dto, com.example.hms.enums.SensitivityCategory current) {
        if (Boolean.TRUE.equals(dto.getClearSensitivityCategory())) {
            return null;
        }
        return dto.getSensitivityCategory() != null ? dto.getSensitivityCategory() : current;
    }

    /**
     * QA D2730: tagging a test sensitive (or untagging it) decides what a
     * family proxy reads of every result of it, at once and for the versions
     * already retired. It is the lab director's call at the definition's
     * hospital, or a super-admin's; the other catalogue roles edit the rest.
     */
    private void assertMayClassify(User user, UUID hospitalId) {
        if (isSuperAdmin(user)) {
            return;
        }
        if (hospitalId == null || com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)
                || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                user.getId(), hospitalId, Set.of(ROLE_LAB_DIRECTOR))) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.sensitivityDirectorOnly"));
        }
    }

    /**
     * QA D6501: marking a test point-of-care lets doctors, nurses and midwives enter its results, so it is
     * the lab director's decision (or a super-admin's), like the sensitive category.
     */
    private void assertMayMarkPointOfCare(User user, UUID hospitalId) {
        if (isSuperAdmin(user)) {
            return;
        }
        if (hospitalId == null || com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)
                || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                user.getId(), hospitalId, Set.of(ROLE_LAB_DIRECTOR))) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.pointOfCareDirectorOnly"));
        }
    }

    /** QA D6501: who changed the point-of-care flag, from what to what, after commit. */
    private void auditPointOfCareChange(User actor, LabTestDefinition definition, boolean before, boolean after) {
        if (auditEventLogService == null) {
            return;
        }
        com.example.hms.model.Hospital hospital = definition.getHospital();
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("from", before);
        details.put("to", after);
        details.put("testCode", definition.getTestCode());
        com.example.hms.payload.dto.AuditEventRequestDTO request = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(com.example.hms.enums.AuditEventType.LAB_POC_CHANGED)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .userId(actor.getId())
            .hospitalName(hospital != null ? hospital.getName() : null)
            .hospitalId(hospital != null ? hospital.getId() : null)
            .eventDescription(after ? "Lab test marked point-of-care" : "Lab test no longer point-of-care")
            .entityType("LAB_TEST_DEFINITION_POINT_OF_CARE")
            .resourceId(definition.getId() != null ? definition.getId().toString() : null)
            .details(details)
            .build();
        UUID definitionId = definition.getId();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(request);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(LabTestDefinitionServiceImpl.class)
                    .warn("Point-of-care audit not written for definition {}: {}", definitionId,
                        ex.getClass().getSimpleName());
            }
        });
    }

    /** QA D2730: category names only, after commit - as the visit and problem tags are audited. */
    private void auditSensitivityChange(User actor, LabTestDefinition definition,
                                        com.example.hms.enums.SensitivityCategory before,
                                        com.example.hms.enums.SensitivityCategory after) {
        if (auditEventLogService == null) {
            return;
        }
        com.example.hms.model.Hospital hospital = definition.getHospital();
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("from", String.valueOf(before));
        details.put("to", String.valueOf(after));
        details.put("testCode", definition.getTestCode());
        com.example.hms.payload.dto.AuditEventRequestDTO request = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(com.example.hms.enums.AuditEventType.LAB_SENSITIVITY_CHANGED)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .userId(actor.getId())
            .hospitalName(hospital != null ? hospital.getName() : null)
            .hospitalId(hospital != null ? hospital.getId() : null)
            .eventDescription("Sensitivity category changed from " + before + " to " + after)
            .entityType("LAB_TEST_DEFINITION_SENSITIVITY")
            .resourceId(definition.getId() != null ? definition.getId().toString() : null)
            .details(details)
            .build();
        UUID definitionId = definition.getId();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(request);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(LabTestDefinitionServiceImpl.class)
                    .warn("Sensitivity audit not written for definition {}: {}", definitionId,
                        ex.getClass().getSimpleName());
            }
        });
    }

    // ── Policy 2026-11-20 (provisional): recommended sensitive categories ───

    /**
     * The catalogue's tests the curated mapping ({@code RecommendedLabSensitivity})
     * recommends a category for. A suggestion only: it reads, and tags nothing.
     * The lab director's (or a super-admin's), like the tag itself.
     */
    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.LabSensitivityRecommendationDTO> recommendedSensitivity() {
        UUID hospitalId = pinnedHospitalId();
        assertMayClassify(requireCurrentUser(), hospitalId);
        return recommendationsOf(catalogueOf(hospitalId));
    }

    /**
     * Tags the tests the lab director confirmed in the editor, one audit row
     * each. Never silent, never wider than the list: an item is applied only
     * when the mapping still recommends exactly that category for that test of
     * the caller's catalogue; anything else refuses the whole request.
     */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public List<com.example.hms.payload.dto.LabSensitivityRecommendationDTO> applyRecommendedSensitivity(
            List<com.example.hms.payload.dto.ApplyLabSensitivityRecommendationsRequestDTO.Item> confirmed) {
        User currentUser = requireCurrentUser();
        UUID hospitalId = pinnedHospitalId();
        assertMayClassify(currentUser, hospitalId);
        for (com.example.hms.payload.dto.ApplyLabSensitivityRecommendationsRequestDTO.Item item : confirmed) {
            LabTestDefinition definition = repository.findById(item.definitionId())
                .filter(found -> Objects.equals(hospitalIdOf(found), hospitalId))
                .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));
            assertNotRetired(definition);
            com.example.hms.service.recordaccess.RecommendedLabSensitivity.Match match =
                com.example.hms.service.recordaccess.RecommendedLabSensitivity.recommend(definition).orElse(null);
            if (match == null || match.category() != item.category()) {
                throw new com.example.hms.exception.BusinessException(
                    "lab.sensitivityRecommendation.notRecommended", definition.getTestCode());
            }
            com.example.hms.enums.SensitivityCategory before = definition.getSensitivityCategory();
            if (before == match.category()) {
                continue;
            }
            definition.setSensitivityCategory(match.category());
            auditRecommendationApplied(currentUser, repository.save(definition), before, match);
        }
        return recommendationsOf(catalogueOf(hospitalId));
    }

    private User requireCurrentUser() {
        User user = currentUserOrNull();
        if (user == null) {
            throw new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR);
        }
        return user;
    }

    /** The definitions a tag can be set on from here: the acting hospital's own, or the platform's in global view. */
    private List<LabTestDefinition> catalogueOf(UUID hospitalId) {
        return hospitalId == null ? repository.findNotRetiredGlobal() : repository.findNotRetiredAtHospital(hospitalId);
    }

    private static List<com.example.hms.payload.dto.LabSensitivityRecommendationDTO> recommendationsOf(
            List<LabTestDefinition> catalogue) {
        List<com.example.hms.payload.dto.LabSensitivityRecommendationDTO> recommendations = new ArrayList<>();
        for (LabTestDefinition definition : catalogue) {
            com.example.hms.service.recordaccess.RecommendedLabSensitivity.recommend(definition).ifPresent(match ->
                recommendations.add(new com.example.hms.payload.dto.LabSensitivityRecommendationDTO(
                    definition.getId(), definition.getTestCode(), definition.getName(), definition.isPanel(),
                    definition.getSensitivityCategory(), match.category(), match.matchedOn().name(),
                    match.matchedText(), definition.getSensitivityCategory() == match.category(),
                    com.example.hms.service.recordaccess.RecommendedLabSensitivity.PROVISIONAL)));
        }
        return recommendations;
    }

    /** One row per test tagged from the recommended list: who confirmed it, what matched, which list. */
    private void auditRecommendationApplied(User actor, LabTestDefinition definition,
                                            com.example.hms.enums.SensitivityCategory before,
                                            com.example.hms.service.recordaccess.RecommendedLabSensitivity.Match match) {
        if (auditEventLogService == null) {
            return;
        }
        com.example.hms.model.Hospital hospital = definition.getHospital();
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("from", String.valueOf(before));
        details.put("to", match.category().name());
        details.put("testCode", definition.getTestCode());
        details.put("matchedOn", match.matchedOn().name());
        details.put("mapping", com.example.hms.service.recordaccess.RecommendedLabSensitivity.VERSION);
        com.example.hms.payload.dto.AuditEventRequestDTO request = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(com.example.hms.enums.AuditEventType.LAB_SENSITIVITY_RECOMMENDATION_APPLIED)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .userId(actor.getId())
            .hospitalName(hospital != null ? hospital.getName() : null)
            .hospitalId(hospital != null ? hospital.getId() : null)
            .eventDescription("Recommended sensitivity category applied: " + before + " to " + match.category())
            .entityType("LAB_TEST_DEFINITION_SENSITIVITY")
            .resourceId(definition.getId() != null ? definition.getId().toString() : null)
            .details(details)
            .build();
        UUID definitionId = definition.getId();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(request);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(LabTestDefinitionServiceImpl.class)
                    .warn("Recommendation audit not written for definition {}: {}", definitionId,
                        ex.getClass().getSimpleName());
            }
        });
    }

    /** D30: authority over a definition is decided at ITS hospital, not by who created it. */
    private void assertCanManage(User currentUser, LabTestDefinition definition) {
        if (isGlobalDefinition(definition)) {
            assertUserCanManageGlobal(currentUser);
        } else {
            assertUserCanManageHospitalId(currentUser, definition.getHospital().getId());
        }
    }

    private void assertUserCanManageHospitalId(User currentUser, UUID hospitalId) {
        if (isSuperAdmin(currentUser)) {
            return;
        }
        // The role is held at the definition's hospital AND the request acts there.
        if (hospitalId == null
                || com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)
                || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                currentUser.getId(), hospitalId, HOSPITAL_MANAGE_ROLES)) {
            throw new AccessDeniedException("Unauthorized to manage lab tests for this hospital.");
        }
    }

    /** The assignment a definition is filed under must be the caller's own (a super-admin may name any). */
    private void assertOwnAssignment(User currentUser, UserRoleHospitalAssignment assignment) {
        if (isSuperAdmin(currentUser)) {
            return;
        }
        if (assignment.getUser() == null || !currentUser.getId().equals(assignment.getUser().getId())) {
            throw new AccessDeniedException("Unauthorized to manage lab tests for this hospital.");
        }
    }

    /** A caller pinned to a hospital may not author into another one by naming its assignment. */
    private void assertWithinActiveScope(User currentUser, UUID hospitalId) {
        UUID activeHospitalId = pinnedHospitalId();
        if (activeHospitalId != null && !activeHospitalId.equals(hospitalId) && !isSuperAdmin(currentUser)) {
            throw new AccessDeniedException("The assignment does not belong to the active hospital.");
        }
    }

    /** The hospital this request acts at, or {@code null} for global view and every refusal. */
    private UUID pinnedHospitalId() {
        return pinnedHospitalIdOf(actingScopeResolver.current());
    }

    private static UUID pinnedHospitalIdOf(ActingScope scope) {
        return scope instanceof ActingScope.Pinned pinned ? pinned.hospitalId() : null;
    }

    private boolean isSuperAdmin(User user) {
        return hasAnyRole(user, Set.of(ROLE_SUPER_ADMIN, "SUPER_ADMIN"));
    }

    private boolean isVisibleToCaller(LabTestDefinition definition) {
        if (definition.getHospital() == null) {
            return true;
        }
        return mayReadHospital(definition.getHospital().getId());
    }

    private boolean mayReadHospital(UUID hospitalId) {
        ActingScope scope = actingScopeResolver.current();
        return scope instanceof ActingScope.Global || hospitalId.equals(pinnedHospitalIdOf(scope));
    }

    private void assertUserCanManageGlobal(User currentUser) {
        if (!hasAnyRole(currentUser, Set.of(ROLE_SUPER_ADMIN, "SUPER_ADMIN"))) {
            throw new AccessDeniedException("Only Super Admins may manage global lab test definitions.");
        }
    }

    private boolean hasAnyRole(User user, Set<String> targetRoles) {
        if (user == null || user.getUserRoles() == null || targetRoles == null || targetRoles.isEmpty()) {
            return false;
        }

        return user.getUserRoles().stream()
            .map(UserRole::getRole)
            .filter(Objects::nonNull)
            .anyMatch(role -> matchesRole(role.getCode(), targetRoles) || matchesRole(role.getName(), targetRoles));
    }

    private boolean matchesRole(String value, Set<String> targets) {
        if (value == null) {
            return false;
        }
        String normalized = value.trim().toUpperCase();
        return targets.stream().anyMatch(target -> target.equalsIgnoreCase(normalized));
    }

    private boolean isGlobalDefinition(LabTestDefinition definition) {
        return definition == null || definition.getHospital() == null;
    }

    /** The APPROVE step; returns whether the sole director did the combined review-approval (D417). */
    private boolean approve(User currentUser, LabTestDefinition definition) {
        assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_LAB_DIRECTOR, ROLE_SUPER_ADMIN));
        assertInStatus(definition, EnumSet.of(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL));
        // QA D314 / D417: the director may also have done the QA review.
        // Four eyes means two people, the author and an independent
        // reviewer-approver; requiring a third (allowed only when the
        // hospital had a single director) left a lab with a second,
        // absent director unable to activate anything. The combined
        // review is recorded in the audit row. The submitter rule holds.
        requireRangesBeforeReview(definition);
        boolean singleDirectorException = reviewerIsApprover(currentUser, definition);
        // QA D523: the combined review-approval (D417) is allowed only
        // when the hospital has exactly one active lab director, and
        // it is then recorded in the audit row. With two directors, or
        // for anyone else (the super-admin included), the approver
        // must be someone other than the QA reviewer.
        if (singleDirectorException && !isSoleDirector(currentUser, definition)) {
            throw new BusinessException("lab.definition.fourEyes.approverNotReviewer");
        }
        // QA D707: four eyes is two people. When an independent
        // reviewer (never the submitter, enforced at COMPLETE_QA_REVIEW)
        // stands between, the submitting director may approve: one
        // director plus a quality manager, or two directors, can bring
        // a test live. The approver must differ from the submitter only
        // when no independent review sits between them (the combined
        // sole-director review, or a legacy row with no reviewer).
        if (singleDirectorException || definition.getReviewedById() == null) {
            assertNotSameUser(currentUser, definition.getSubmittedById(),
                "lab.definition.fourEyes.approverNotSubmitter");
        }
        definition.setApprovalStatus(LabTestDefinitionApprovalStatus.APPROVED);
        definition.setApprovedById(currentUser.getId());
        definition.setApprovedAt(LocalDateTime.now());
        return singleDirectorException;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public LabTestDefinitionResponseDTO processApprovalAction(UUID id, LabTestDefinitionApprovalRequestDTO dto) {
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to approval action");
        }
        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));

        LabTestDefinition definition = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));

        String action = dto.getAction() == null ? "" : dto.getAction().trim().toUpperCase(Locale.ROOT);
        boolean singleDirectorException = false;

        switch (action) {
            case "SUBMIT_FOR_QA" -> {
                // QA D707: the quality manager may author too; the four-eyes
                // rules below still need a second person to review.
                assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_SUPER_ADMIN));
                assertInStatus(definition, EnumSet.of(LabTestDefinitionApprovalStatus.DRAFT, LabTestDefinitionApprovalStatus.REJECTED));
                // QA D417: ranges lock from submission on, and activation needs
                // one, so a definition submitted without a range came out of
                // approval stuck: it could neither be activated nor edited.
                requireRangesBeforeReview(definition);
                definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW);
                definition.setRejectionReason(null);
                definition.setSubmittedById(currentUser.getId());
                definition.setReviewedById(null);
                definition.setApprovedById(null);
            }
            case "COMPLETE_QA_REVIEW" -> {
                assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_QUALITY_MANAGER, ROLE_LAB_DIRECTOR, ROLE_SUPER_ADMIN));
                assertInStatus(definition, EnumSet.of(LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW));
                // QA D213 (round 5): a definition submitted before V201 has no
                // recorded submitter, so the four-eyes check below passed for
                // anyone, including the submitter. It is sent back (REJECT)
                // and resubmitted, which records who submitted it.
                // QA D523: no super-admin exemption either - the super-admin
                // alone could submit, review and approve.
                if (definition.getSubmittedById() == null) {
                    throw new BusinessException("lab.definition.submitterUnknown");
                }
                assertNotSameUser(currentUser, definition.getSubmittedById(),
                    "lab.definition.fourEyes.qaNotSubmitter");
                definition.setApprovalStatus(LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL);
                definition.setReviewedById(currentUser.getId());
                definition.setReviewedAt(LocalDateTime.now());
            }
            case "APPROVE" -> singleDirectorException = approve(currentUser, definition);
            case "ACTIVATE" -> {
                assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_SUPER_ADMIN));
                assertInStatus(definition, EnumSet.of(LabTestDefinitionApprovalStatus.APPROVED));
                // QA D213: a live test with no reference range grades nothing.
                // QA D834: a qualitative test grades against its expected answer.
                if (!definition.hasGradingBasis()) {
                    throw new BusinessException("lab.definition.rangesRequired");
                }
                definition.setApprovalStatus(LabTestDefinitionApprovalStatus.ACTIVE);
                definition.setActive(true);
                // QA D1120: a new version replaces the live one on activation.
                retireSupersededVersion(currentUser, definition);
            }
            case "REJECT" -> {
                assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_SUPER_ADMIN));
                // QA D417: APPROVED too, so a definition approved before the
                // range rule (no range, cannot activate) can go back to edit.
                assertInStatus(definition, EnumSet.of(
                    LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW,
                    LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL,
                    LabTestDefinitionApprovalStatus.APPROVED));
                if (dto.getRejectionReason() == null || dto.getRejectionReason().isBlank()) {
                    throw new com.example.hms.exception.FieldBusinessException("rejectionReason", "lab.definition.rejectionReasonRequired");
                }
                definition.setApprovalStatus(LabTestDefinitionApprovalStatus.REJECTED);
                definition.setRejectionReason(dto.getRejectionReason());
                definition.setActive(false);
            }
            case "RETIRE" -> {
                assertHasAnyRoleAt(currentUser, definition, Set.of(ROLE_LAB_DIRECTOR, ROLE_SUPER_ADMIN));
                assertInStatus(definition, EnumSet.of(LabTestDefinitionApprovalStatus.ACTIVE, LabTestDefinitionApprovalStatus.APPROVED));
                definition.setApprovalStatus(LabTestDefinitionApprovalStatus.RETIRED);
                definition.setActive(false);
            }
            default -> throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.unknownAction", String.valueOf(dto.getAction())));
        }

        LabTestDefinition saved = repository.save(definition);
        auditApprovalStep(currentUser, saved, action, singleDirectorException);
        // QA r70 (lab set-up): a test going live picks up the price line of its code, imported before it existed.
        if ("ACTIVATE".equals(action) && labPriceAutoLink != null && saved.getHospital() != null) {
            labPriceAutoLink.link(saved.getHospital().getId(), currentUser.getId());
        }
        return mapper.toDto(saved);
    }

    /**
     * QA D314 / D417: true when the approver also completed the QA review,
     * which the audit row then records. A super-admin is not flagged.
     */
    private boolean reviewerIsApprover(User user, LabTestDefinition definition) {
        return definition.getReviewedById() != null
            && definition.getReviewedById().equals(user.getId());
    }

    /**
     * QA D523: the caller is the definition's hospital's one active lab
     * director. A one-director hospital does not let a super-admin (or anyone
     * else) who did the QA review approve it too.
     */
    private boolean isSoleDirector(User user, LabTestDefinition definition) {
        return !isGlobalDefinition(definition)
            && assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                user.getId(), definition.getHospital().getId(), Set.of(ROLE_LAB_DIRECTOR))
            && assignmentRepository.countActiveUsersWithRoleCodeAtHospital(
                definition.getHospital().getId(), ROLE_LAB_DIRECTOR) == 1;
    }

    /**
     * QA D650: a retired definition is history - its orders and results were
     * graded against it as it stands. It is read-only on every edit path.
     */
    private static void assertNotRetired(LabTestDefinition definition) {
        if (definition.getApprovalStatus() == LabTestDefinitionApprovalStatus.RETIRED) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("lab.definition.retiredReadOnly"));
        }
    }

    /**
     * QA D417: no definition enters review without a reference range.
     * QA D834: or, for a qualitative test, its expected answer ("Négatif"):
     * a malaria rapid test has no numeric range, and the fake 0-0 range it
     * needed was shown to patients as "Normal: 0 - 0".
     */
    private static void requireRangesBeforeReview(LabTestDefinition definition) {
        if (!definition.hasGradingBasis()) {
            throw new BusinessException("lab.definition.rangesRequiredForReview");
        }
    }

    /** QA r70: links the lab price line of an activated test. A required setter; a unit test may omit it. */
    private com.example.hms.service.billing.LabPriceAutoLink labPriceAutoLink;

    @org.springframework.beans.factory.annotation.Autowired
    public void setLabPriceAutoLink(com.example.hms.service.billing.LabPriceAutoLink labPriceAutoLink) {
        this.labPriceAutoLink = labPriceAutoLink;
    }

    /**
     * QA D213: the four steps were four identical generic audit rows. This
     * one names the step and the status it led to. Ids only, no PHI.
     */
    private void auditApprovalStep(User actor, LabTestDefinition definition, String action,
                                   boolean singleDirectorException) {
        if (auditEventLogService == null) {
            return;
        }
        // QA D638 (re-test): this ran outside any transaction and read the
        // definition's LAZY hospital for its name, so every step died on a
        // LazyInitializationException (dev log, 17:50Z) and wrote nothing.
        // Everything is read here, inside the approval transaction, and the
        // row is written after commit with ids and strings only: a rolled-back
        // step leaves no row, and a failed audit does not undo the step.
        com.example.hms.model.Hospital hospital = definition.getHospital();
        com.example.hms.payload.dto.AuditEventRequestDTO request = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(com.example.hms.enums.AuditEventType.LAB_APPROVAL_STEP)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .userId(actor.getId())
            .hospitalName(hospital != null ? hospital.getName() : null)
            .hospitalId(hospital != null ? hospital.getId() : null)
            // QA D638: the row names the step and the definition. QA D894: in
            // English with the step and the status as codes, like every other
            // audit description; the audit log reads it in the reader's language
            // (a row written in the caller's language stayed French for everyone).
            .eventDescription(com.example.hms.utility.MessageUtil.resolve(java.util.Locale.ENGLISH,
                singleDirectorException ? "lab.definition.audit.stepSingleDirector" : "lab.definition.audit.step",
                action, definition.getTestCode(),
                definition.getApprovalStatus() == null ? "" : definition.getApprovalStatus().name()))
            .entityType("LabTestDefinition")
            .resourceId(definition.getId() != null ? definition.getId().toString() : null)
            .build();
        UUID definitionId = definition.getId();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(request);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(LabTestDefinitionServiceImpl.class)
                    .warn("Approval-step audit not written for definition {}: {}", definitionId,
                        ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * QA D213 / D523: four-eyes, for everyone. The super-admin exemption let
     * one super-admin submit, review and approve alone; a global definition
     * needs a second super-admin.
     */
    private void assertNotSameUser(User user, UUID previousActor, String message) {
        if (previousActor != null && previousActor.equals(user.getId())) {
            throw new BusinessException(message);
        }
    }

    /**
     * D30: the approval role must be held AT the definition's hospital — a
     * director at hospital B does not approve hospital A's catalog. A global
     * definition's workflow stays with the super-admin.
     */
    private void assertHasAnyRoleAt(User user, LabTestDefinition definition, Set<String> roles) {
        if (isSuperAdmin(user)) {
            return;
        }
        if (isGlobalDefinition(definition)
            || com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(
                definition.getHospital().getId())
            || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                user.getId(), definition.getHospital().getId(), roles)) {
            throw new AccessDeniedException("Insufficient role to perform this approval action.");
        }
    }

    /** The request property a definition body carries its ranges under. */
    private static final String REFERENCE_RANGES_FIELD = "referenceRanges";

    /** Statuses whose reference ranges were reviewed and may not move without a new review (QA D159). */
    private static final EnumSet<LabTestDefinitionApprovalStatus> RANGES_LOCKED = EnumSet.of(
        LabTestDefinitionApprovalStatus.PENDING_QA_REVIEW,
        LabTestDefinitionApprovalStatus.PENDING_DIRECTOR_APPROVAL,
        LabTestDefinitionApprovalStatus.APPROVED,
        LabTestDefinitionApprovalStatus.ACTIVE,
        LabTestDefinitionApprovalStatus.RETIRED);

    /**
     * QA D287: an inverted reference or critical range was saved (bean
     * validation on a bare list body is not guaranteed to run), and every
     * value graded against it was wrong. The same rules as the DTO's
     * constraints, enforced on every write path.
     */
    static void requireOrderedRanges(List<LabTestReferenceRangeDTO> ranges) {
        requireOrderedRanges(ranges, "");
    }

    /**
     * QA D896: a critical limit is refused on its own field, with a message
     * that names it ({@code [0].criticalHigh} for the bare list of the
     * reference-range PUT, {@code referenceRanges[0].criticalHigh} for a
     * definition body), as the bean constraint reports it.
     */
    static void requireOrderedRanges(List<LabTestReferenceRangeDTO> ranges, String listField) {
        if (ranges == null) {
            return;
        }
        for (int i = 0; i < ranges.size(); i++) {
            LabTestReferenceRangeDTO range = ranges.get(i);
            if (range == null) {
                continue;
            }
            if (!range.isReferenceRangeOrdered()) {
                throw new com.example.hms.exception.FieldBusinessException(REFERENCE_RANGES_FIELD, "lab.referenceRange.inverted");
            }
            List<LabTestReferenceRangeDTO.CriticalLimitProblem> problems = range.criticalLimitProblems();
            if (!problems.isEmpty()) {
                LabTestReferenceRangeDTO.CriticalLimitProblem first = problems.get(0);
                throw new com.example.hms.exception.FieldBusinessException(
                    listField + "[" + i + "]." + first.field(), first.messageKey());
            }
            if (!range.isAgeRangeOrdered()) {
                throw new com.example.hms.exception.FieldBusinessException(REFERENCE_RANGES_FIELD, "lab.referenceRange.ageInverted");
            }
        }
    }

    /**
     * QA D159: the reference ranges are what QA and the director approved,
     * and they grade every result. Changing them on a definition under
     * review, approved or live would put unreviewed ranges in front of
     * clinicians, so only a draft or a rejected definition takes new ones.
     * Re-sending the same ranges (an edit of the name, say) is not a change.
     */
    private void assertRangesEditable(LabTestDefinition definition, List<LabTestReferenceRange> proposed) {
        if (!RANGES_LOCKED.contains(definition.getApprovalStatus())) {
            return;
        }
        List<LabTestReferenceRange> current = definition.getReferenceRanges() == null
            ? List.of() : definition.getReferenceRanges();
        List<LabTestReferenceRange> next = proposed == null ? List.of() : proposed;
        if (!current.equals(next)) {
            throw new IllegalStateException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                "lab.definition.rangesLocked", statusLabel(definition.getApprovalStatus())));
        }
    }

    /**
     * QA D705 / D721: D617 locked only the reference ranges, so the unit,
     * sample type, test code or LOINC of a definition under review, approved
     * or live could still move through this PUT. A range in mmol/L then graded
     * a value reported in g/L. These fields are what QA and the director
     * approved together with the ranges, so they lock with them; a change
     * goes back through REJECT (to edit) or a new definition.
     */
    private void assertClinicalFieldsEditable(LabTestDefinition definition, LabTestDefinitionRequestDTO dto) {
        if (!RANGES_LOCKED.contains(definition.getApprovalStatus())) {
            return;
        }
        boolean changed = (dto.getCulture() != null && dto.getCulture() != definition.isCulture())
            // QA D6501: who may enter the results is approved with the rest.
            || (dto.getPointOfCare() != null && dto.getPointOfCare() != definition.isPointOfCare())
            || (dto.getBloodGrouping() != null && dto.getBloodGrouping() != definition.isBloodGrouping())
            || (dto.getTestCode() != null && !sameText(definition.getTestCode(), dto.getTestCode()))
            || !sameText(definition.getUnit(), dto.getUnit())
            || !sameText(definition.getSampleType(), dto.getSampleType())
            || !sameText(definition.getLoincCode(), dto.getLoincCode())
            // QA D834: the expected answer grades a qualitative test, like a range.
            || !sameText(definition.getExpectedResult(), dto.getExpectedResult())
            || (dto.getQualitativeChoices() != null
                && !sameText(definition.getQualitativeChoices(), dto.getQualitativeChoices()));
        if (changed) {
            throw new IllegalStateException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                "lab.definition.clinicalFieldsLocked", statusLabel(definition.getApprovalStatus())));
        }
    }

    /**
     * QA D6501: a culture, a blood grouping or a compatibility test is never a
     * bedside test, so it cannot be marked point-of-care (the entry gate would
     * refuse a bedside result for it anyway; this keeps the catalogue honest).
     */
    private static void requirePointOfCareAllowed(LabTestDefinition definition) {
        if (definition.isPointOfCare()
                && com.example.hms.service.lab.LabResultEntryGuard.isAlwaysLaboratory(definition)) {
            throw new com.example.hms.exception.FieldBusinessException("pointOfCare",
                "lab.definition.pointOfCareLabOnly");
        }
    }

    private static boolean sameText(String current, String proposed) {
        String a = current == null ? "" : current.trim();
        String b = proposed == null ? "" : proposed.trim();
        return a.equals(b);
    }

    /** QA D314 / D318 (round 5): a status the reader can read, not the enum name. */
    private static String statusLabel(LabTestDefinitionApprovalStatus status) {
        return status == null ? "" : com.example.hms.utility.MessageUtil.resolveOrRaw(
            "lab.definition.status." + status.name());
    }

    private void assertInStatus(LabTestDefinition definition, EnumSet<LabTestDefinitionApprovalStatus> allowed) {
        if (!allowed.contains(definition.getApprovalStatus())) {
            throw new IllegalStateException(com.example.hms.utility.MessageUtil.resolveOrRaw(
                "lab.definition.actionNotAllowed", statusLabel(definition.getApprovalStatus()),
                com.example.hms.utility.MessageUtil.resolveOrRaw(
                    "lab.definition.nextAction." + definition.getApprovalStatus().name())));
        }
    }

    @Override
    public LabTestDefinitionResponseDTO updateReferenceRanges(UUID id, List<LabTestReferenceRangeDTO> ranges) {
        requireOrderedRanges(ranges);
        String username = SecurityUtils.getCurrentUsername();
        if (username == null) {
            throw new AccessDeniedException("Unauthenticated access to reference range update");
        }
        User currentUser = userRepository.findByUsername(username)
            .orElseThrow(() -> new AccessDeniedException(CURRENT_USER_RESOLUTION_ERROR));

        LabTestDefinition definition = repository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_TEST_DEFINITION_NOT_FOUND));

        assertCanManage(currentUser, definition);
        assertNotRetired(definition);

        List<LabTestReferenceRange> entityRanges = mapper.mapRangeDtosToEntities(ranges);
        assertRangesEditable(definition, entityRanges);

        definition.setReferenceRanges(entityRanges);
        return mapper.toDto(repository.save(definition));
    }

    @Override
    public byte[] exportPdf() {
        // D30: the export follows the acting scope. A pinned scope exports that
        // hospital plus the global catalog; a super-admin in global view exports
        // every hospital (never a stale active hospital that is not pinned);
        // anyone else without a pin gets the global catalog.
        ActingScope scope = actingScopeResolver.current();
        UUID hospitalId = pinnedHospitalIdOf(scope);
        List<LabTestDefinition> definitions;
        if (hospitalId != null) {
            definitions = repository.findByHospital_IdAndActiveTrue(hospitalId);
        } else {
            List<LabTestDefinition> unscoped = scope instanceof ActingScope.Global
                ? repository.findAll()
                : repository.findVisibleAt(null);
            definitions = unscoped.stream()
                .filter(LabTestDefinition::isActive)
                .toList();
        }

        // Include global definitions when hospital-scoped
        if (hospitalId != null) {
            List<LabTestDefinition> globalDefs = repository.findByHospitalIsNullAndActiveTrue();
            java.util.Map<String, LabTestDefinition> merged = new java.util.LinkedHashMap<>();
            definitions.forEach(d -> merged.put(d.getTestCode(), d));
            globalDefs.forEach(d -> merged.putIfAbsent(d.getTestCode(), d));
            definitions = new ArrayList<>(merged.values());
        }

        java.util.Locale locale = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        String scopeName = hospitalId == null
            ? (scope instanceof ActingScope.Global ? com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.global", "All hospitals")
                : com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.shared", "Shared catalogue"))
            : hospitalRepository.findClinicalById(hospitalId).map(Hospital::getName).orElse("");
        String[] headers = {
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.code", "Test Code"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.name", "Name"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.category", "Category"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.unit", "Unit"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.sample", "Sample Type"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.status", "Status"),
            com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.turnaround", "TAT (min)")
        };
        List<String[]> rows = new ArrayList<>();
        for (LabTestDefinition def : definitions) {
            rows.add(new String[] {
                safe(def.getTestCode()), safe(def.getName()), safe(def.getCategory()),
                safe(def.getUnit()), safe(def.getSampleType()),
                statusLabel(def.getApprovalStatus()),
                def.getTurnaroundTimeMinutes() != null ? String.valueOf(def.getTurnaroundTimeMinutes()) : ""});
        }
        try (PDDocument doc = new PDDocument(); java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream()) {
            new DefinitionsPdfLayout(doc).render(headers, rows, scopeName, locale);
            doc.save(baos);
            return baos.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Failed to generate PDF export", e);
        }
    }

    /**
     * Lays the definitions report out with Apache PDFBox (Apache-2.0): a title, the
     * generation date and a seven-column table whose header repeats on every page and
     * whose cells wrap by width. Standard Helvetica carries the French accents (WinAnsi).
     */
    private static final class DefinitionsPdfLayout {
        private static final PDFont BODY = PDType1Font.HELVETICA;
        private static final PDFont BOLD = PDType1Font.HELVETICA_BOLD;
        private static final float MARGIN = 36f;
        private static final float PAD = 3f;
        private static final float[] RATIOS = {1, 2, 1.5f, 1, 1, 1, 1};

        private final PDDocument doc;
        private final float[] widths = new float[RATIOS.length];
        private PDPageContentStream cs;
        private float y;
        private String[] headers;

        DefinitionsPdfLayout(PDDocument doc) {
            this.doc = doc;
            float total = 0;
            for (float r : RATIOS) {
                total += r;
            }
            float usable = PDRectangle.A4.getWidth() - 2 * MARGIN;
            for (int i = 0; i < RATIOS.length; i++) {
                widths[i] = usable * RATIOS[i] / total;
            }
        }

        void render(String[] headers, List<String[]> rows, String scopeName, java.util.Locale locale) throws java.io.IOException {
            this.headers = headers;
            try {
                newPage();
                text(BOLD, 18, MARGIN, y - 18, com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.title", "Lab Test Definitions Report"));
                y -= 28;
                for (String line : PdfText.wrap(BOLD, 11, PdfInvoiceService.sanitize(BOLD, scopeName),
                        PDRectangle.A4.getWidth() - 2 * MARGIN)) {
                    text(BOLD, 11, MARGIN, y - 11, line);
                    y -= 16;
                }
                text(BODY, 10, MARGIN, y - 10, com.example.hms.utility.MessageUtil.resolveLabel(locale, "lab.catalogue.pdf.date", "Generated:") + " "
                    + java.time.LocalDate.now().format(java.time.format.DateTimeFormatter
                        .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)));
                y -= 28;
                row(headers, BOLD, 9, true);
                for (String[] r : rows) {
                    row(r, BODY, 8, false);
                }
            } finally {
                if (cs != null) {
                    cs.close();
                }
            }
        }

        private void row(String[] cells, PDFont font, float size, boolean header) throws java.io.IOException {
            float lead = size * 1.2f;
            List<List<String>> wrapped = new ArrayList<>();
            int maxLines = 1;
            for (int i = 0; i < cells.length; i++) {
                List<String> lines = PdfText.wrap(font, size,
                    PdfInvoiceService.sanitize(font, cells[i]), widths[i] - 2 * PAD);
                wrapped.add(lines);
                maxLines = Math.max(maxLines, lines.size());
            }
            float height = maxLines * lead + 2 * PAD;
            if (!header && y - height < MARGIN) {
                cs.close();
                newPage();
                row(headers, BOLD, 9, true); // the column headings repeat on every page
            }
            float x = MARGIN;
            cs.setLineWidth(0.5f);
            for (int i = 0; i < cells.length; i++) {
                cs.addRect(x, y - height, widths[i], height);
                x += widths[i];
            }
            cs.stroke();
            x = MARGIN;
            for (int i = 0; i < cells.length; i++) {
                float ty = y - PAD - size;
                for (String line : wrapped.get(i)) {
                    text(font, size, x + PAD, ty, line);
                    ty -= lead;
                }
                x += widths[i];
            }
            y -= height;
        }

        private void newPage() throws java.io.IOException {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            cs = new PDPageContentStream(doc, page);
            y = page.getMediaBox().getHeight() - MARGIN;
        }

        private void text(PDFont font, float size, float x, float ty, String value) throws java.io.IOException {
            cs.beginText();
            cs.setFont(font, size);
            cs.newLineAtOffset(x, ty);
            cs.showText(PdfInvoiceService.sanitize(font, value));
            cs.endText();
        }
    }

    private static String safe(String val) {
        return val != null ? val : "";
    }
}
