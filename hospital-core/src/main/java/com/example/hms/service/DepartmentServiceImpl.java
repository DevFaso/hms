package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.DepartmentMapper;
import com.example.hms.model.Department;
import com.example.hms.model.DepartmentTranslation;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.DepartmentFilterDTO;
import com.example.hms.payload.dto.DepartmentMinimalDTO;
import com.example.hms.payload.dto.DepartmentRequestDTO;
import com.example.hms.payload.dto.DepartmentResponseDTO;
import com.example.hms.payload.dto.DepartmentStatsDTO;
import com.example.hms.payload.dto.DepartmentWithStaffDTO;
import com.example.hms.payload.dto.StaffMinimalDTO;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;

import com.example.hms.utility.RoleValidator;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class DepartmentServiceImpl implements DepartmentService {

    private static final String FIELD_HEAD_EMAIL = "headOfDepartmentEmail";

    private final DepartmentRepository departmentRepository;
    private final DepartmentMapper departmentMapper;
    private final HospitalRepository hospitalRepository;
    private final StaffService staffService;
    private final MessageSource messageSource;
    private final AuthService authService;
    private final UserRoleHospitalAssignmentRepository roleAssignmentRepository;
    private final RoleRepository roleRepository;
    private final RoleValidator roleValidator;
    /** Review of #1739: the staff row lock deactivation takes, held while a head is named. */
    private final com.example.hms.repository.StaffRepository staffRepository;

    private static final String ROLE_HOSPITAL_ADMIN = "ROLE_HOSPITAL_ADMIN";
    private static final String FIELD_HEAD_OF_DEPARTMENT = "headOfDepartment";
    private static final String FIELD_HOSPITAL = "hospital";
    private static final String FIELD_EMAIL = "email";
    private static final String MESSAGE_DEPARTMENT_NOT_FOUND = "department.notFound";
    private static final Locale DEFAULT_LOCALE = Locale.ENGLISH;

    @Transactional(readOnly = true)
    @Override
    public List<DepartmentResponseDTO> getAllDepartments(UUID organizationId,
                                                         Boolean unassignedOnly,
                                                         String city,
                                                         String state,
                                                         Locale locale) {
        DepartmentFilterDTO filter = DepartmentFilterDTO.builder()
            .organizationId(Boolean.TRUE.equals(unassignedOnly) ? null : organizationId)
            .unassignedOnly(Boolean.TRUE.equals(unassignedOnly) ? Boolean.TRUE : null)
            .city(city)
            .state(state)
            .build();

        applyTenantScopeToFilter(filter);

        List<Department> entities = hasFilterCriteria(filter)
            ? departmentRepository.findAll(createDepartmentSpecification(filter))
            : departmentRepository.findAllWithHospitalAndHead();

        log.debug("Loaded {} departments with filters org={} unassigned={} city={} state={} hospital={}",
            entities.size(), organizationId, unassignedOnly, city, state, filter.getHospitalId());

        return mapDepartments(locale, entities);
    }

    @Transactional(readOnly = true)
    @Override
    public Page<DepartmentResponseDTO> getAllDepartments(Pageable pageable, Locale locale) {
        UUID activeHospitalId = resolveActiveHospitalScope();
        Page<Department> page = (activeHospitalId != null)
            ? departmentRepository.findByHospitalId(activeHospitalId, pageable)
            : departmentRepository.findAll(pageable);
        return page.map(department -> buildLocalizedResponse(department, locale));
    }

    @Override
    @Transactional
    public DepartmentResponseDTO createDepartment(DepartmentRequestDTO dto, Locale locale) {
        long start = System.currentTimeMillis();
        log.debug("[dept:create] start dto={} locale={}", dto, locale);

        Locale effectiveLocale = determineEffectiveLocale(locale);
        enforceHospitalScopeOnDto(dto);
        validateDepartmentRequest(dto);

        Hospital hospital = resolveHospitalAndSyncDto(dto);
        ensureDepartmentUniqueness(dto, hospital, effectiveLocale);

        Staff headOfDepartment = resolveHeadOfDepartment(dto, hospital, effectiveLocale);
        UserRoleHospitalAssignment assignment = resolveCreatorAssignment(hospital);

        Department department = departmentMapper.toDepartment(dto, hospital, headOfDepartment, assignment);
        ensureLocaleTranslation(department, assignment, effectiveLocale);

        Department savedDepartment = departmentRepository.save(department);
        updateHeadDepartmentIfNeeded(savedDepartment, headOfDepartment, effectiveLocale);
        // QA r111 P3-06: the journal names the department created.
        com.example.hms.security.audit.WriteAuditDetail.describe(null, savedDepartment.getId(), null, com.example.hms.security.audit.AdminAuditDetail.of(savedDepartment.getName()));

        log.debug("[dept:create] end totalMs={}", (System.currentTimeMillis() - start));
        return buildLocalizedResponse(savedDepartment, effectiveLocale);
    }

    @Override
    @Transactional
    public DepartmentResponseDTO updateDepartmentHead(UUID departmentId, UUID staffId, Locale locale) {
        Department department = findDepartmentOrThrow(departmentId);
        // Tenant sweep (QA D262 class): the write loads under the read's guard.
        enforceHospitalScopeOnEntity(department);
        Staff newHead = staffService.getStaffEntityById(staffId, locale);

        if (!newHead.getHospital().getId().equals(department.getHospital().getId())) {
            throw BusinessRuleException.ofKey("department.head.wrongHospital");
        }
        // QA r112 R112-01: a department head is given work; someone who has left is never named.
        // Review of #1739: under the staff row's lock, read fresh, at the department's hospital.
        com.example.hms.service.support.ActivePractitionerGuard.requireIfChangedUnderLock(staffRepository, department.getHeadOfDepartment(), newHead,
            department.getHospital().getId(), "staffId");

        department.setHeadOfDepartment(newHead);
        departmentRepository.save(department);
        staffService.updateStaffDepartment(newHead.getUser().getEmail(), department.getName(), department.getHospital().getName(), locale);
        return buildLocalizedResponse(department, locale);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DepartmentMinimalDTO> getActiveDepartmentsMinimal(UUID hospitalId, Locale locale) {
        // A referral names the RECEIVING hospital's department (QA D118): the
        // controller is scope-exempt for that, but this used to enforce the
        // caller's own hospital anyway, so picking another hospital was a
        // silent 403. Another hospital gets a directory - active departments,
        // id and name only; the caller's own hospital also
        // gets the contact details, as before. "Own" is the hospital the
        // request acts at, from the one tenant resolver.
        UUID actingHospitalId = roleValidator.getCurrentHospitalId();
        boolean ownHospital = hospitalId.equals(actingHospitalId);
        // QA D145: another hospital's directory exists for the referral form only, so only a
        // clinician who writes referrals at the acting hospital reads it; an administrator or
        // a receptionist of hospital A has no business listing hospital B's departments.
        if (!ownHospital && !roleValidator.isSuperAdminFromJwtClaim()
                && !writesReferralsAt(roleValidator.getCurrentUserId(), actingHospitalId)) {
            throw new AccessDeniedException("Access denied");
        }
        return departmentRepository.findByHospitalId(hospitalId).stream()
                .filter(Department::isActive)
                .map(dept -> ownHospital
                        ? new DepartmentMinimalDTO(dept.getId(), dept.getName(), dept.getEmail(), dept.getPhoneNumber())
                        : new DepartmentMinimalDTO(dept.getId(), dept.getName(), null, null))
                .toList();
    }

    private boolean writesReferralsAt(UUID userId, UUID hospitalId) {
        if (userId == null || hospitalId == null) {
            return false;
        }
        return roleValidator.isDoctor(userId, hospitalId)
                || roleValidator.isPhysician(userId, hospitalId)
                || roleValidator.isSurgeon(userId, hospitalId)
                || roleValidator.isNurse(userId, hospitalId)
                || roleValidator.isMidwife(userId, hospitalId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isHeadOfDepartment(UUID staffId, Locale locale) {
        return departmentRepository.existsByHeadOfDepartment_Id(staffId);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DepartmentResponseDTO> getDepartmentsByHospital(UUID hospitalId, Pageable pageable, Locale locale) {
        enforceHospitalScopeOnHospitalId(hospitalId);
        Page<Department> page = departmentRepository.findByHospitalId(hospitalId, pageable);
        return page.map(d -> departmentMapper.toDepartmentResponseDTO(d, locale));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DepartmentResponseDTO> searchDepartments(String query, Pageable pageable, Locale locale) {
        String normalized = normalize(query);
        UUID activeHospitalId = resolveActiveHospitalScope();
        Page<Department> page = (normalized == null && activeHospitalId == null)
                ? departmentRepository.findAll(pageable)
                : departmentRepository.findAll(buildSearchSpecification(normalized, activeHospitalId), pageable);
        return page.map(d -> departmentMapper.toDepartmentResponseDTO(d, locale));
    }

    /**
     * Sonar S3776 — extracted from {@link #searchDepartments} so the public
     * entry point stays at low cognitive complexity. Predicate composition is
     * conditional on the (free-text, hospital-scope) inputs.
     */
    private Specification<Department> buildSearchSpecification(String normalized, UUID activeHospitalId) {
        final String likePattern = (normalized != null)
                ? "%" + normalized.toLowerCase(Locale.ROOT) + "%"
                : null;
        return (root, criteriaQuery, cb) -> {
            if (criteriaQuery != null) {
                criteriaQuery.distinct(true);
            }
            Join<Department, Hospital> hospitalJoin = root.join(FIELD_HOSPITAL, JoinType.LEFT);
            List<Predicate> predicates = new ArrayList<>();
            if (likePattern != null) {
                predicates.add(buildFreeTextPredicate(root, hospitalJoin, cb, likePattern, criteriaQuery, normalized));
            }
            if (activeHospitalId != null) {
                predicates.add(cb.equal(hospitalJoin.get("id"), activeHospitalId));
            }
            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private Predicate buildFreeTextPredicate(jakarta.persistence.criteria.Root<Department> root,
                                             Join<Department, Hospital> hospitalJoin,
                                             jakarta.persistence.criteria.CriteriaBuilder cb,
                                             String likePattern,
                                             jakarta.persistence.criteria.CriteriaQuery<?> criteriaQuery,
                                             String typed) {
        Join<Department, Staff> headJoin = root.join(FIELD_HEAD_OF_DEPARTMENT, JoinType.LEFT);
        Join<Staff, User> userJoin = headJoin.join("user", JoinType.LEFT);
        return cb.or(
                cb.like(cb.lower(root.get("name")), likePattern),
                cb.like(cb.lower(root.get("code")), likePattern),
                cb.like(cb.lower(root.get(FIELD_EMAIL)), likePattern),
                cb.like(cb.lower(root.get("phoneNumber")), likePattern),
                cb.like(cb.lower(hospitalJoin.get("name")), likePattern),
                cb.like(cb.lower(hospitalJoin.get("code")), likePattern),
                cb.like(cb.lower(hospitalJoin.get("city")), likePattern),
                // The head of department's account, through its index once it has one.
                com.example.hms.specification.UserIdentifierPredicates.emailMatches(cb, userJoin, typed),
                com.example.hms.specification.UserIdentifierPredicates.nameMatches(cb, criteriaQuery, userJoin, typed)
        );
    }

    @Override
    @Transactional
    public DepartmentResponseDTO updateDepartment(UUID id, DepartmentRequestDTO dto, Locale locale) {
        Department department = findDepartmentOrThrow(id);
        enforceHospitalScopeOnEntity(department);
        enforceHospitalScopeOnDto(dto);
        validateDepartmentRequest(dto);

        Hospital hospital = resolveHospital(dto);
        // D1790: a department belongs to one hospital for good; a move is refused on the field.
        if (department.getHospital() != null
                && !Objects.equals(department.getHospital().getId(), hospital.getId())) {
            throw new FieldBusinessException("hospitalId", "department.hospital.immutable");
        }
        dto.setHospitalName(hospital.getName());
        dto.setCode(normalizeDepartmentCode(dto.getCode()));
        ensureRenameUniqueness(id, dto, hospital, locale);

        Staff currentHead = department.getHeadOfDepartment();
        Staff newHeadOfDepartment = null;
        if (dto.getHeadOfDepartmentEmail() != null && !dto.getHeadOfDepartmentEmail().isBlank()) {
            String targetHospitalId = hospital.getId() == null ? null : hospital.getId().toString();
            StaffResponseDTO staffDto = staffService.getStaffByUserEmail(dto.getHeadOfDepartmentEmail(), locale)
                .stream()
                .filter(s -> s != null && Objects.equals(targetHospitalId, s.getHospitalId()))
                .findFirst()
                // R48: an address that matches nobody here is a typo to correct, never silently ignored.
                .orElseThrow(() -> new FieldBusinessException(FIELD_HEAD_EMAIL, "department.head.emailUnknown"));
            newHeadOfDepartment = staffService.getStaffEntityById(UUID.fromString(staffDto.getId()), locale);
            // QA r112 R112-01: naming a new head refuses someone who has left; the current head stays editable.
            // Review of #1739: under the staff row's lock, read fresh, at the department's hospital.
            com.example.hms.service.support.ActivePractitionerGuard.requireIfChangedUnderLock(staffRepository, currentHead, newHeadOfDepartment,
                hospital.getId(), FIELD_HEAD_EMAIL);
        }
        // R48: an edit never drops what it does not touch. No head email in the
        // request keeps the head (the portal's form cannot show the current one);
        // a blank one clears it.
        // A department moved to another hospital never keeps a head from the old one.
        boolean sameHospital = department.getHospital() != null
            && Objects.equals(department.getHospital().getId(), hospital.getId());
        boolean clearsHead = dto.getHeadOfDepartmentEmail() != null && dto.getHeadOfDepartmentEmail().isBlank();
        Staff headToKeep = clearsHead || !sameHospital ? null : currentHead;
        Staff head = newHeadOfDepartment != null ? newHeadOfDepartment : headToKeep;

        String storedName = department.getName();
        String storedDescription = department.getDescription();
        DepartmentAuditSnapshot before = DepartmentAuditSnapshot.of(department);
        boolean hadLocaleTranslation = hasTranslationFor(department, locale);
        departmentMapper.updateDepartmentFromDto(dto, department, hospital, head);
        if (dto.getTranslations() == null) {
            // The form edits the name and description as the caller reads them, her
            // language's translation: write them back there, keep every other language.
            syncLocaleTranslation(department, locale);
            ensureLocaleTranslation(department, department.getAssignment(), locale);
        }
        if (hadLocaleTranslation) {
            // D1790: what the form sent is the localized display text, never the stored
            // base name: a rename updates only the language being edited.
            department.setName(storedName);
            department.setDescription(storedDescription);
        }
        Department updatedDepartment = departmentRepository.save(department);
        // QA r111 P3-06: the journal names the department and shows each field that changed, old and new.
        com.example.hms.security.audit.WriteAuditDetail.describe(null, updatedDepartment.getId(), null,
            com.example.hms.security.audit.AdminAuditDetail.of(updatedDepartment.getName(), before.changesTo(DepartmentAuditSnapshot.of(updatedDepartment))));

        if (newHeadOfDepartment != null &&
                (currentHead == null || !newHeadOfDepartment.getId().equals(currentHead.getId()))) {
            staffService.updateStaffDepartment(newHeadOfDepartment.getUser().getEmail(), department.getName(), hospital.getName(), locale);
        }

        return buildLocalizedResponse(updatedDepartment, locale);
    }

    @Override
    @Transactional(readOnly = true)
    public DepartmentWithStaffDTO getDepartmentWithStaff(UUID departmentId, Locale locale) {
        Department department = findDepartmentOrThrow(departmentId);
        enforceHospitalScopeOnEntity(department);

        List<StaffMinimalDTO> staffList = department.getStaffMembers() != null ?
                department.getStaffMembers().stream()
                        .map(staffService::toMinimalDTO)
                        .toList() :
                Collections.emptyList();

        return new DepartmentWithStaffDTO(
                department.getId(),
                department.getName(),
                department.getDescription(),
                department.getEmail(),
                department.getPhoneNumber(),
                department.getHeadOfDepartment() != null ?
                        new StaffMinimalDTO(
                                department.getHeadOfDepartment().getId(),
                                department.getHeadOfDepartment().getUser().getFirstName() + " " +
                                        department.getHeadOfDepartment().getUser().getLastName(),
                                department.getHeadOfDepartment().getJobTitle()
                        ) : null,
                staffList
        );
    }

    @Override
    @Transactional(readOnly = true)
    public Page<DepartmentResponseDTO> filterDepartments(DepartmentFilterDTO filter, Pageable pageable, Locale locale) {
        DepartmentFilterDTO scopedFilter = (filter != null) ? filter : DepartmentFilterDTO.builder().build();
        applyTenantScopeToFilter(scopedFilter);
        Specification<Department> spec = createDepartmentSpecification(scopedFilter);
        return departmentRepository.findAll(spec, pageable)
                .map(department -> buildLocalizedResponse(department, locale));
    }

    @Override
    @Transactional(readOnly = true)
    public DepartmentResponseDTO getDepartmentById(UUID id, Locale locale) {
        Department department = departmentRepository.findByIdWithHeadOfDepartment(id)
                .orElseThrow(() -> new ResourceNotFoundException(MESSAGE_DEPARTMENT_NOT_FOUND, id));

        enforceHospitalScopeOnEntity(department);
        return buildLocalizedResponse(department, locale);
    }

    @Override
    @Transactional(readOnly = true)
    public DepartmentStatsDTO getDepartmentStatistics(UUID departmentId, Locale locale) {
        Department department = departmentRepository.findByIdWithTranslations(departmentId)
                .orElseThrow(() -> new ResourceNotFoundException(MESSAGE_DEPARTMENT_NOT_FOUND, departmentId));

        enforceHospitalScopeOnEntity(department);

        int totalStaff = department.getStaffMembers() != null ? department.getStaffMembers().size() : 0;
        assert department.getStaffMembers() != null;
        int totalDoctors = (int) department.getStaffMembers().stream()
                .filter(staff -> staff.getAssignment() != null && "ROLE_DOCTOR".equalsIgnoreCase(staff.getAssignment().getRole().getName()))
                .count();

        int totalNurses = (int) department.getStaffMembers().stream()
                .filter(staff -> staff.getAssignment() != null && "ROLE_NURSE".equalsIgnoreCase(staff.getAssignment().getRole().getName()))
                .count();

        return new DepartmentStatsDTO(totalStaff, totalDoctors, totalNurses, 0, 0);
    }

    @Override
    @Transactional
    public void deleteDepartment(UUID id, Locale locale) {
        Department department = departmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(MESSAGE_DEPARTMENT_NOT_FOUND, id));

        enforceHospitalScopeOnEntity(department);

        if (departmentRepository.hasStaffMembers(id)) {
            throw BusinessRuleException.ofKey("department.delete.withStaff", id);
        }

        // QA D601: refuse before the delete whenever anything points at the
        // department; the FK catch below only helps where a constraint exists.
        if (departmentRepository.existsByClinicalReference(id)) {
            throw BusinessRuleException.ofKey("department.r7.deleteInUse");
        }

        // QA D435: a department still referenced elsewhere (wards, beds,
        // encounters, appointments...) failed on the foreign key at commit and
        // the admin read a generic error. Flush here so the refusal says why.
        // QA r111 P3-06: the journal names the department removed (a real delete, read as such).
        com.example.hms.security.audit.WriteAuditDetail.describe(null, department.getId(), null, com.example.hms.security.audit.AdminAuditDetail.of(department.getName()));
        try {
            departmentRepository.delete(department);
            departmentRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException inUse) {
            throw BusinessRuleException.ofKey("department.r7.deleteInUse");
        }
    }

    /** QA r111 P3-06: the department fields an edit can change, as the audit row compares them. No contact field. */
    private record DepartmentAuditSnapshot(String name, String code, Integer bedCapacity, String head, boolean active) {
        static DepartmentAuditSnapshot of(Department department) {
            return new DepartmentAuditSnapshot(department.getName(), department.getCode(), department.getBedCapacity(),
                department.getHeadOfDepartment() != null
                    ? com.example.hms.service.support.ActivePractitionerGuard.displayName(department.getHeadOfDepartment())
                    : null,
                department.isActive());
        }

        java.util.List<java.util.Map<String, String>> changesTo(DepartmentAuditSnapshot after) {
            java.util.List<java.util.Map<String, String>> changes = com.example.hms.security.audit.AdminAuditDetail.changes();
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "name", name, after.name);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "code", code, after.code);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "bedCapacity", bedCapacity, after.bedCapacity);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "headOfDepartment", head, after.head);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "active", active, after.active);
            return changes;
        }
    }

    private Locale determineEffectiveLocale(Locale locale) {
        return locale != null ? locale : DEFAULT_LOCALE;
    }

    private Hospital resolveHospitalAndSyncDto(DepartmentRequestDTO dto) {
        Hospital hospital = resolveHospital(dto);
        dto.setHospitalName(hospital.getName());
        dto.setCode(normalizeDepartmentCode(dto.getCode()));
        return hospital;
    }

    /**
     * Tenant-isolation guard for write operations.
     * <ul>
     *   <li>SUPER_ADMIN – no override, any hospital is acceptable.</li>
     *   <li>All other roles – the DTO's hospitalId is forcibly set to the
     *       caller's active hospital (from X-Hospital-Id header / single-assignment).
     *       If the DTO contained a <em>different</em> hospital, a BusinessRuleException is thrown
     *       to prevent cross-hospital tampering.</li>
     * </ul>
     */
    private void enforceHospitalScopeOnDto(DepartmentRequestDTO dto) {
        if (dto == null || roleValidator.isSuperAdminFromAuth()) {
            return; // null handled downstream by validateDepartmentRequest; super-admin may target any hospital
        }

        UUID activeHospitalId = roleValidator.requireActiveHospitalId();

        if (dto.getHospitalId() != null && !dto.getHospitalId().equals(activeHospitalId)) {
            log.warn("[dept:tenantGuard] User {} attempted cross-hospital operation: dto.hospitalId={} activeHospital={}",
                    roleValidator.getCurrentUserId(), dto.getHospitalId(), activeHospitalId);
            // 403 — handled by GlobalExceptionHandler#handleAccessDenied. A cross-hospital
            // attempt is a refusal, not a business rule, so not BusinessRuleException (400).
            throw new AccessDeniedException("You may only manage departments within your assigned hospital.");
        }

        // Force the DTO to carry the caller's active hospital
        dto.setHospitalId(activeHospitalId);
    }

    /**
     * Tenant-isolation guard for entity-level operations (update / delete / read-by-id).
     * Ensures the existing department belongs to the caller's active hospital.
     *
     * <p>Throws {@link ResourceNotFoundException} (rather than 403) so cross-hospital
     * existence is not leaked.
     */
    private void enforceHospitalScopeOnEntity(Department department) {
        if (roleValidator.isSuperAdminFromAuth()) {
            return;
        }

        UUID activeHospitalId = roleValidator.requireActiveHospitalId();

        if (department.getHospital() != null
                && !department.getHospital().getId().equals(activeHospitalId)) {
            log.warn("[dept:tenantGuard] User {} attempted access to department {} in hospital {} (active={})",
                    roleValidator.getCurrentUserId(), department.getId(),
                    department.getHospital().getId(), activeHospitalId);
            throw new ResourceNotFoundException(MESSAGE_DEPARTMENT_NOT_FOUND, department.getId());
        }
    }

    /**
     * Tenant-isolation guard for endpoints that take a {@code hospitalId} path/query parameter.
     * Non-super-admins must only ever address their own active hospital.
     */
    private void enforceHospitalScopeOnHospitalId(UUID requestedHospitalId) {
        if (roleValidator.isSuperAdminFromAuth()) {
            return;
        }
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (requestedHospitalId != null && !requestedHospitalId.equals(activeHospitalId)) {
            log.warn("[dept:tenantGuard] User {} attempted to address hospital {} but is scoped to {}",
                    roleValidator.getCurrentUserId(), requestedHospitalId, activeHospitalId);
            throw new AccessDeniedException("You may only access departments within your assigned hospital.");
        }
    }

    /**
     * Tenant-isolation guard for read-list endpoints driven by a {@link DepartmentFilterDTO}.
     * Non-super-admins are pinned to their active hospital. Any caller-supplied
     * {@code hospitalId} that does not match is rejected to prevent cross-hospital probing.
     */
    private void applyTenantScopeToFilter(DepartmentFilterDTO filter) {
        if (filter == null || roleValidator.isSuperAdminFromAuth()) {
            return;
        }
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (filter.getHospitalId() != null && !filter.getHospitalId().equals(activeHospitalId)) {
            log.warn("[dept:tenantGuard] User {} attempted to filter by hospital {} but is scoped to {}",
                    roleValidator.getCurrentUserId(), filter.getHospitalId(), activeHospitalId);
            throw new AccessDeniedException("You may only access departments within your assigned hospital.");
        }
        filter.setHospitalId(activeHospitalId);
    }

    /**
     * Returns the active hospital scope for the caller, or {@code null} for super-admins
     * (who may operate cross-hospital). Used by repository-level filters that need to
     * silently restrict results without altering DTOs.
     */
    private UUID resolveActiveHospitalScope() {
        if (roleValidator.isSuperAdminFromAuth()) {
            return null;
        }
        return roleValidator.requireActiveHospitalId();
    }

    // QA D1367 class (round 31): a duplicate name or code is a 409 naming its field ("name:", "code:").
    private void ensureDepartmentUniqueness(DepartmentRequestDTO dto, Hospital hospital, Locale locale) {
        boolean exists = departmentRepository.existsByNameIgnoreCaseAndHospitalId(dto.getName(), hospital.getId());
        if (exists) {
            throw new ConflictException("name:" + messageSource.getMessage(
                "department.duplicate",
                new Object[]{dto.getName(), hospital.getName()},
                locale
            ));
        }
        // QA D281: the code is unique per hospital too.
        if (StringUtils.hasText(dto.getCode())
                && departmentRepository.existsByCodeIgnoreCaseAndHospitalId(dto.getCode(), hospital.getId())) {
            throw new ConflictException("code:" + messageSource.getMessage(
                "department.code.duplicate", new Object[]{dto.getCode(), hospital.getName()}, locale));
        }
    }

    /** QA D281: an update may not take another department's name or code in the same hospital. */
    private void ensureRenameUniqueness(UUID id, DepartmentRequestDTO dto, Hospital hospital, Locale locale) {
        if (StringUtils.hasText(dto.getName())
                && departmentRepository.existsByNameIgnoreCaseAndHospitalIdAndIdNot(dto.getName(), hospital.getId(), id)) {
            throw new ConflictException("name:" + messageSource.getMessage(
                "department.duplicate", new Object[]{dto.getName(), hospital.getName()}, locale));
        }
        if (StringUtils.hasText(dto.getCode())
                && departmentRepository.existsByCodeIgnoreCaseAndHospitalIdAndIdNot(dto.getCode(), hospital.getId(), id)) {
            throw new ConflictException("code:" + messageSource.getMessage(
                "department.code.duplicate", new Object[]{dto.getCode(), hospital.getName()}, locale));
        }
    }

    private Staff resolveHeadOfDepartment(DepartmentRequestDTO dto, Hospital hospital, Locale locale) {
        if (dto.getHeadOfDepartmentEmail() == null || dto.getHeadOfDepartmentEmail().isBlank()) {
            return null;
        }
        // QA r112 R112-01: the head is a staff member of THIS hospital (the first staff row anywhere used to be
        // taken, another hospital's included), active, and an address matching nobody here is refused on the
        // field as on an edit (R48), never silently dropped.
        String targetHospitalId = hospital.getId() == null ? null : hospital.getId().toString();
        StaffResponseDTO staffDto = staffService.getStaffByUserEmail(dto.getHeadOfDepartmentEmail(), locale)
            .stream()
            .filter(s -> s != null && Objects.equals(targetHospitalId, s.getHospitalId()))
            .findFirst()
            .orElseThrow(() -> new FieldBusinessException(FIELD_HEAD_EMAIL, "department.head.emailUnknown"));
        Staff head = staffService.getStaffEntityById(UUID.fromString(staffDto.getId()), locale);
        // Review of #1739: under the staff row's lock, read fresh, at the new department's hospital.
        return com.example.hms.service.support.ActivePractitionerGuard.requireUnderLock(staffRepository, head, hospital.getId(), FIELD_HEAD_EMAIL);
    }

    private UserRoleHospitalAssignment resolveCreatorAssignment(Hospital hospital) {
        UUID currentUserId = authService.getCurrentUserId();
        // A user can hold several assignments at one hospital (an admin who is also a
        // doctor, or an inactive patient role). A single-result lookup throws on the
        // second row, so prefer the active HOSPITAL_ADMIN assignment, then any active one.
        Optional<UserRoleHospitalAssignment> existingAssignment = roleAssignmentRepository
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(currentUserId, hospital.getId(), ROLE_HOSPITAL_ADMIN)
            .or(() -> roleAssignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(currentUserId, hospital.getId()));

        if (existingAssignment.isPresent()) {
            return existingAssignment.get();
        }

        if (!authService.hasRole("ROLE_SUPER_ADMIN")) {
            throw new ResourceNotFoundException("assignment.notFoundForUserHospital", currentUserId, hospital.getId());
        }

        // Review of #1246 (platform admin rules, rule 1c: no self-grant). A
        // super-admin creating the first department used to be handed a
        // HOSPITAL_ADMIN assignment on its own account here, silently. The
        // department is filed under the hospital's own administrator: when the
        // hospital has none yet, it is registered first (the onboarding
        // checklist's first step), by this same super-admin, for another person.
        Role hospitalAdminRole = resolveHospitalAdminRole();
        return roleAssignmentRepository
            .findFirstByHospitalIdAndRole_Name(hospital.getId(), hospitalAdminRole.getName())
            .orElseThrow(() -> new ConflictException(
                com.example.hms.utility.MessageUtil.resolve("department.hospitalAdmin.required")));
    }

    private void updateHeadDepartmentIfNeeded(Department department, Staff headOfDepartment, Locale locale) {
        if (headOfDepartment == null) {
            return;
        }

        boolean needsUpdate = !department.equals(headOfDepartment.getDepartment());
        if (needsUpdate) {
            staffService.updateStaffDepartment(
                headOfDepartment.getUser().getEmail(),
                department.getName(),
                department.getHospital().getName(),
                locale
            );
        }
    }

    private Specification<Department> createDepartmentSpecification(DepartmentFilterDTO filter) {
        return (root, query, cb) -> {
            if (query != null && Department.class.equals(query.getResultType())) {
                root.fetch(FIELD_HOSPITAL, JoinType.LEFT);
                root.fetch(FIELD_HEAD_OF_DEPARTMENT, JoinType.LEFT);
            }

            List<Predicate> predicates = new ArrayList<>();
            Join<Department, Hospital> hospitalJoin = root.join(FIELD_HOSPITAL, JoinType.LEFT);
            Join<Hospital, Organization> organizationJoin = hospitalJoin.join("organization", JoinType.LEFT);

            applyDepartmentFilterPredicates(filter, cb, root, hospitalJoin, organizationJoin, predicates);

            if (query != null) {
                query.distinct(true);
            }

            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private void applyDepartmentFilterPredicates(DepartmentFilterDTO filter,
                                                 CriteriaBuilder cb,
                                                 Root<Department> root,
                                                 Join<Department, Hospital> hospitalJoin,
                                                 Join<Hospital, Organization> organizationJoin,
                                                 List<Predicate> predicates) {
        if (filter == null) {
            return;
        }

        addLikePredicate(predicates, cb, root.get(FIELD_EMAIL), filter.getEmail());
        addLikePredicate(predicates, cb, root.get("phoneNumber"), filter.getPhoneNumber());
        addLikePredicate(predicates, cb, root.get("name"), filter.getName());
    addEqualsPredicate(predicates, cb, hospitalJoin.get("id"), filter.getHospitalId());
    addOrganizationFilterPredicate(filter, cb, organizationJoin, predicates);
    addEqualsPredicate(predicates, cb, root.get("active"), filter.getActive());
    addEqualsPredicate(predicates, cb, root.get(FIELD_HEAD_OF_DEPARTMENT).get("id"), filter.getHeadOfDepartmentId());
    addLikePredicate(predicates, cb, hospitalJoin.get("city"), filter.getCity());
    addLikePredicate(predicates, cb, hospitalJoin.get("state"), filter.getState());
    }

    private void addOrganizationFilterPredicate(DepartmentFilterDTO filter,
                                                CriteriaBuilder cb,
                                                Join<Hospital, Organization> organizationJoin,
                                                List<Predicate> predicates) {
        if (Boolean.TRUE.equals(filter.getUnassignedOnly())) {
            predicates.add(cb.isNull(organizationJoin.get("id")));
            return;
        }

        addEqualsPredicate(predicates, cb, organizationJoin.get("id"), filter.getOrganizationId());
    }

    private void addLikePredicate(List<Predicate> predicates,
                                  CriteriaBuilder cb,
                                  Expression<String> expression,
                                  String rawValue) {
        String normalized = normalize(rawValue);
        if (normalized != null) {
            predicates.add(cb.like(cb.lower(expression), likePattern(normalized)));
        }
    }

    private void addEqualsPredicate(List<Predicate> predicates,
                                    CriteriaBuilder cb,
                                    Expression<?> expression,
                                    Object value) {
        if (value != null) {
            predicates.add(cb.equal(expression, value));
        }
    }

    private List<DepartmentResponseDTO> mapDepartments(Locale locale, List<Department> entities) {
        if (entities == null || entities.isEmpty()) {
            return Collections.emptyList();
        }

        List<DepartmentResponseDTO> results = new ArrayList<>(entities.size());
        for (Department d : entities) {
            if (d == null) {
                continue;
            }
            try {
                results.add(buildLocalizedResponse(d, locale));
            } catch (RuntimeException e) {
                log.error("Failed to map department id={} name={} -> skipping", d.getId(), d.getName(), e);
            }
        }
        return results;
    }

    private boolean hasFilterCriteria(DepartmentFilterDTO filter) {
        if (filter == null) {
            return false;
        }

        return filter.getHospitalId() != null
            || filter.getOrganizationId() != null
            || Boolean.TRUE.equals(filter.getUnassignedOnly())
            || StringUtils.hasText(filter.getName())
            || StringUtils.hasText(filter.getEmail())
            || StringUtils.hasText(filter.getPhoneNumber())
            || filter.getHeadOfDepartmentId() != null
            || filter.getActive() != null
            || StringUtils.hasText(filter.getCity())
            || StringUtils.hasText(filter.getState());
    }

    private Department findDepartmentOrThrow(UUID id) {
        return departmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(MESSAGE_DEPARTMENT_NOT_FOUND, id));
    }


    private void validateDepartmentRequest(DepartmentRequestDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("Department request cannot be null");
        }

        if (dto.getHospitalId() == null && !StringUtils.hasText(dto.getHospitalName())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "department.hospital.required");
        }

        if (!StringUtils.hasText(dto.getName())) {
            throw new com.example.hms.exception.FieldBusinessException("name", "department.name.required");
        }
    }

    /**
     * The hospital a department belongs to. Departments are a clinical
     * structure: a provider facility (pharmacy, laboratory) has none, so it
     * answers exactly as an unknown hospital (provider plan AC-11, the
     * requireClinicalHospital rule at this destination). That also keeps the
     * super-admin's HOSPITAL_ADMIN auto-provisioning below from ever
     * targeting a provider, where the role cannot be held.
     */
    private Hospital resolveHospital(DepartmentRequestDTO dto) {
        if (dto.getHospitalId() != null) {
            return hospitalRepository.findClinicalById(dto.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", dto.getHospitalId()));
        }

        return hospitalRepository.findClinicalByNameIgnoreCase(dto.getHospitalName())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", dto.getHospitalName()));
    }

    private String normalizeDepartmentCode(String code) {
        if (!StringUtils.hasText(code)) {
            return code;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }


    private DepartmentResponseDTO buildLocalizedResponse(Department department, Locale locale) {
        // The mapper now sets all human-readable fields, so just delegate
        return departmentMapper.toDepartmentResponseDTO(department, locale);
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String likePattern(String value) {
        return "%" + value.trim().toLowerCase(Locale.ROOT) + "%";
    }

    private boolean hasTranslationFor(Department department, Locale locale) {
        String targetLanguage = (locale != null ? locale.getLanguage() : Locale.ENGLISH.getLanguage());
        return department.getDepartmentTranslations() != null
            && department.getDepartmentTranslations().stream()
                .anyMatch(t -> t != null
                    && targetLanguage.equalsIgnoreCase(normalizeLanguageCode(t.getLanguageCode())));
    }

    private void syncLocaleTranslation(Department department, Locale locale) {
        List<DepartmentTranslation> translations = department.getDepartmentTranslations();
        if (translations == null) {
            return;
        }
        String targetLanguage = (locale != null ? locale.getLanguage() : Locale.ENGLISH.getLanguage());
        for (DepartmentTranslation translation : translations) {
            if (translation != null
                    && targetLanguage.equalsIgnoreCase(normalizeLanguageCode(translation.getLanguageCode()))) {
                translation.setName(department.getName());
                translation.setDescription(department.getDescription());
            }
        }
    }

    private void ensureLocaleTranslation(Department department,
                                         UserRoleHospitalAssignment assignment,
                                         Locale locale) {
        List<DepartmentTranslation> translations = department.getDepartmentTranslations();
        if (translations == null) {
            translations = new ArrayList<>();
            department.setDepartmentTranslations(translations);
        }

        for (DepartmentTranslation existing : translations) {
            if (existing.getAssignment() == null) {
                existing.setAssignment(assignment);
            }
            if (existing.getDepartment() == null) {
                existing.setDepartment(department);
            }
            if (!StringUtils.hasText(existing.getLanguage())) {
                existing.setLanguage(existing.getLanguageCode());
            }
        }

        String targetLanguage = (locale != null ? locale.getLanguage() : Locale.ENGLISH.getLanguage());
        boolean hasLocaleTranslation = translations.stream()
            .filter(Objects::nonNull)
            .anyMatch(t -> targetLanguage.equalsIgnoreCase(normalizeLanguageCode(t.getLanguageCode())));

        if (!hasLocaleTranslation) {
            DepartmentTranslation translation = new DepartmentTranslation();
            translation.setDepartment(department);
            translation.setAssignment(assignment);
            translation.setLanguageCode(targetLanguage.toLowerCase(Locale.ROOT));
            translation.setLanguage(targetLanguage);
            translation.setName(department.getName());
            translation.setDescription(department.getDescription());
            translations.add(translation);
        }
    }

    private String normalizeLanguageCode(String languageCode) {
        return languageCode == null ? null : languageCode.trim().toLowerCase(Locale.ROOT);
    }

    private Role resolveHospitalAdminRole() {
        return roleRepository.findByCode(ROLE_HOSPITAL_ADMIN)
            .or(() -> roleRepository.findByNameIgnoreCase(ROLE_HOSPITAL_ADMIN))
            .or(() -> roleRepository.findByNameIgnoreCase("HOSPITAL_ADMIN"))
            .orElseThrow(() -> new ResourceNotFoundException("role.notfound", ROLE_HOSPITAL_ADMIN));
    }
}

