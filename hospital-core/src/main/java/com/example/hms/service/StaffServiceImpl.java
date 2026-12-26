package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.StaffMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.StaffMinimalDTO;
import com.example.hms.payload.dto.StaffRequestDTO;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.support.HospitalScopeUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class StaffServiceImpl implements StaffService {
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String DEPARTMENT_NOT_FOUND_KEY = "department.notFound";
    // Sonar S1192 (Pattern 5 of docs/SonarQubeInstructions.md): the
    // i18n key for "staff not found" appears 3x in this file.
    // Naming follows the existing *_NOT_FOUND_KEY siblings above.
    private static final String STAFF_NOT_FOUND_KEY = "staff.notFound";
    private static final String ROLE_LAB_DIRECTOR = "ROLE_LAB_DIRECTOR";

    // Find staff by user email
    @Transactional(readOnly = true)
    public List<StaffResponseDTO> getStaffByUserEmail(String email, Locale locale) {
        return staffRepository.findByUserEmail(email).stream()
            .filter(this::isStaffVisible)
            .map(staffMapper::toStaffDTO)
            .toList();
    }

    // Find staff by user phone number
    @Transactional(readOnly = true)
    public List<StaffResponseDTO> getStaffByUserPhoneNumber(String phone, Locale locale) {
        return staffRepository.findByUserPhoneNumber(phone).stream()
            .filter(this::isStaffVisible)
            .map(staffMapper::toStaffDTO)
            .toList();
    }

    // Find any license by user ID
    @Transactional(readOnly = true)
    public Optional<String> getAnyLicenseByUserId(UUID userId) {
        // QA D506 (sibling): only a licence held on a staff row the caller may see.
        return staffRepository.findByUserId(userId).stream()
            .filter(this::isStaffVisible)
            .map(Staff::getLicenseNumber)
            .filter(lic -> lic != null && !lic.isBlank())
            .findFirst();
    }

    // Find staff by ID and active status
    @Override
    @Transactional(readOnly = true)
    public Optional<StaffResponseDTO> getStaffByIdAndActiveTrue(UUID id, Locale locale) {
        return staffRepository.findByIdAndActiveTrue(id)
            .filter(this::isStaffVisible)
            .map(staffMapper::toStaffDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffResponseDTO> getActiveStaffByUserId(UUID userId, Locale locale) {
        return staffRepository.findByUserId(userId).stream()
            .filter(staff -> staff.isActive() && isStaffVisible(staff)
                    && (staff.getUser() == null || !staff.getUser().isDeleted()))
            .map(staffMapper::toStaffDTO)
            .toList();
    }

    // Check if staff exists by ID, hospital, and active status
    @Transactional(readOnly = true)
    public boolean existsByIdAndHospitalIdAndActiveTrue(UUID id, UUID hospitalId) {
        requireHospitalScope(hospitalId);
        return staffRepository.existsByIdAndHospital_IdAndActiveTrue(id, hospitalId);
    }

    // Check if staff exists by license number and user ID
    @Transactional(readOnly = true)
    public boolean existsByLicenseNumberAndUserId(String licenseNumber, UUID userId) {
        return staffRepository.existsByLicenseNumberAndUserId(licenseNumber, userId);
    }

    // Find staff by hospital ID (paginated, excludes deleted users)
    @Transactional(readOnly = true)
    public Page<StaffResponseDTO> getStaffByHospitalId(UUID hospitalId, Pageable pageable) {
        requireHospitalScope(hospitalId);
        return staffRepository.findByHospitalIdExcludingDeletedUsers(hospitalId, pageable)
            .map(staffMapper::toStaffDTO);
    }

    // Find staff by hospital ID and active status (paginated, excludes deleted users)
    @Transactional(readOnly = true)
    public Page<StaffResponseDTO> getStaffByHospitalIdAndActiveTrue(UUID hospitalId, Pageable pageable) {
        requireHospitalScope(hospitalId);
        return staffRepository.findByHospitalIdAndActiveTrueExcludingDeletedUsers(hospitalId, pageable)
            .map(staffMapper::toStaffDTO);
    }

    // Find first staff by user ID ordered by creation date
    @Transactional(readOnly = true)
    public Optional<StaffResponseDTO> getFirstStaffByUserIdOrderByCreatedAtAsc(UUID userId, Locale locale) {
        // QA D506: the oldest staff row the caller may see. Hospital admin A asking
        // for a user employed at B got B's row (email, phone) back.
        return staffRepository.findByUserId(userId).stream()
            .filter(this::isStaffVisible)
            .min(java.util.Comparator.comparing(Staff::getCreatedAt,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .map(staffMapper::toStaffDTO);
    }

    private final StaffRepository staffRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffMapper staffMapper;
    private final MessageSource messageSource;
    private final HospitalRepository hospitalRepository;
    private final UserRepository userRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final RoleRepository roleRepository;
    private final com.example.hms.security.tenant.ActingScopeResolver actingScopeResolver;
    private final UserRoleHospitalAssignmentService assignmentService;
    /** QA r111 P3-01: what a deactivation does to the person's slots, templates and future visits. */
    private final StaffDeactivationEffects deactivationEffects;

    /**
     * Review of #1732: who administers staff where (an active hospital-admin or organisation-admin assignment
     * there, or a verified super-admin). Setter-injected so existing constructions keep their arguments; without
     * it the admin-only reads below refuse everyone (fail closed).
     */
    private com.example.hms.service.support.UserAccountAccess accountAccess;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAccountAccess(com.example.hms.service.support.UserAccountAccess accountAccess) {
        this.accountAccess = accountAccess;
    }


    @Override
    @Transactional(readOnly = true)
    public List<StaffResponseDTO> getAllStaff(Locale locale) {
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        // The directory follows the hospital the caller selected: a super-admin who picked one, or a caller
        // holding several hospitals who named one, reads that hospital's staff and no other's.
        // Only a hospital the caller NAMED narrows the list: a caller of several hospitals who named none keeps
        // every hospital they work at (the branch below), whatever default hospital the session carries.
        UUID selectedHospitalId = context.isHeaderOverridden()
            ? com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOf(context) : null;
        if (selectedHospitalId != null) {
            return staffRepository.findByHospitalIdInExcludingDeletedUsers(Set.of(selectedHospitalId)).stream()
                .map(staffMapper::toStaffDTO)
                .toList();
        }
        if (context.isSuperAdmin()) {
            return staffRepository.findAllExcludingDeletedUsers().stream()
                .map(staffMapper::toStaffDTO)
                .toList();
        }

        Set<UUID> hospitalScope = HospitalScopeUtils.resolveScope(context);
        if (hospitalScope.isEmpty()) {
            return List.of();
        }

        return staffRepository.findByHospitalIdInExcludingDeletedUsers(hospitalScope).stream()
            .map(staffMapper::toStaffDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffResponseDTO> withAvailableActions(List<StaffResponseDTO> rows) {
        if (rows == null || rows.isEmpty()) {
            return rows;
        }
        // DELETE /staff/{id}: deleteStaff's head-of-department refusal, then
        // retireStaffAccessAtHospital's (asked through its own rule).
        Set<UUID> retirable = assignmentService.staffAccessRetirable(rows.stream()
            .filter(row -> row.getId() != null)
            .map(row -> new UserRoleHospitalAssignmentService.StaffAccessRef(UUID.fromString(row.getId()),
                uuidOrNull(row.getUserId()), uuidOrNull(row.getHospitalId()), uuidOrNull(row.getAssignmentId())))
            .toList());
        // The reactivation link opens the assignment's own switch-on or new code.
        Set<UUID> assignmentIds = rows.stream().filter(row -> !row.isActive())
            .map(row -> uuidOrNull(row.getAssignmentId())).filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        List<UserRoleHospitalAssignment> inactiveAssignments = assignmentIds.isEmpty() ? List.of()
            : assignmentRepository.findAllById(assignmentIds);
        Map<UUID, Set<AssignmentAction>> assignmentActions = assignmentIds.isEmpty() ? Map.of()
            : assignmentService.availableActionsFor(inactiveAssignments);
        // QA r111 P3-04: registered by the admin, the code never entered: waiting for activation, not deactivated.
        Set<UUID> pendingActivation = inactiveAssignments.stream()
            .filter(StaffServiceImpl::awaitsActivation)
            .map(UserRoleHospitalAssignment::getId)
            .collect(java.util.stream.Collectors.toSet());
        // deleteStaff refuses a head of ANY department (a head moved elsewhere still heads the old one).
        Set<UUID> activeIds = rows.stream().filter(StaffResponseDTO::isActive)
            .map(row -> uuidOrNull(row.getId())).filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Set<UUID> heads = activeIds.isEmpty() ? Set.of() : departmentRepository.findHeadOfDepartmentIdsIn(activeIds);
        for (StaffResponseDTO row : rows) {
            Set<AssignmentAction> actions = java.util.EnumSet.noneOf(AssignmentAction.class);
            UUID rowId = uuidOrNull(row.getId());
            if (row.isActive() && !Boolean.TRUE.equals(row.getHeadOfDepartment()) && rowId != null
                    && !heads.contains(rowId) && retirable.contains(rowId)) {
                actions.add(AssignmentAction.DEACTIVATE);
            }
            UUID assignmentId = uuidOrNull(row.getAssignmentId());
            Set<AssignmentAction> onAssignment = assignmentId == null ? null : assignmentActions.get(assignmentId);
            boolean pending = !row.isActive() && assignmentId != null && pendingActivation.contains(assignmentId);
            row.setStatus(row.isActive() ? StaffResponseDTO.STATUS_ACTIVE
                : pending ? StaffResponseDTO.STATUS_PENDING_ACTIVATION : StaffResponseDTO.STATUS_INACTIVE);
            // QA r111 P3-04: "Réactiver" only where the switch-on it opens is the caller's to take. A new
            // activation code is its own action: it is what a hospital admin can do, pending or not.
            if (!row.isActive() && onAssignment != null) {
                if (!pending && onAssignment.contains(AssignmentAction.REACTIVATE)) {
                    actions.add(AssignmentAction.REACTIVATE);
                }
                if (onAssignment.contains(AssignmentAction.REGENERATE_CODE)) {
                    actions.add(AssignmentAction.REGENERATE_CODE);
                }
            }
            row.setAvailableActions(actions);
        }
        return rows;
    }

    /** Registered with an activation code that was never entered. */
    static boolean awaitsActivation(UserRoleHospitalAssignment assignment) {
        return assignment != null && !Boolean.TRUE.equals(assignment.getActive())
            && assignment.getConfirmationVerifiedAt() == null
            && assignment.getConfirmationCode() != null && !assignment.getConfirmationCode().isBlank();
    }

    private static UUID uuidOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public StaffResponseDTO getStaffById(UUID id, Locale locale) {
        Staff staff = findStaffOrThrow(id, locale);
        return staffMapper.toStaffDTO(staff);
    }

    @Override
    @Transactional
    public StaffResponseDTO createStaff(StaffRequestDTO dto, Locale locale) {
        validateBaseStaffRequirements(dto);

        // Review of #1734 (privacy): the hospital is authorised before any account is looked up, so an
        // out-of-scope request is refused the same way whether or not the account exists.
        Hospital hospital = hospitalRepository.findByName(dto.getHospitalName())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, dto.getHospitalName()));

        requireHospitalScope(hospital.getId(), locale);

        // Review of #1734 (privacy): the department and role are checked before the account too, so none of
        // their refusals can tell a known account from an unknown one.
        Department department = null;
        if (dto.getDepartmentName() != null && !dto.getDepartmentName().isBlank()) {
            department = departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), dto.getDepartmentName())
                .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, dto.getDepartmentName()));
        }

        validateDepartmentHospitalConsistency(department, hospital);

        Role role = null;
        if (dto.getRoleName() != null && !dto.getRoleName().isBlank()) {
            role = roleRepository.findByCode(dto.getRoleName().toUpperCase())
                .orElseThrow(() -> new ResourceNotFoundException("role.notfound.byname", dto.getRoleName()));
        }

        User user = resolveStaffUser(dto);

        UserRoleHospitalAssignment assignment;
        if (role != null) {
            // Review of #1734: the named role, too, must be an active, non-patient assignment here.
            assignment = activeStaffAssignmentAt(user.getId(), hospital.getId(), role.getId())
                .orElseThrow(StaffServiceImpl::accountUnavailable);
        } else {
            // No role specified — resolve the user's active assignment at this hospital
            assignment = activeStaffAssignmentAt(user.getId(), hospital.getId())
                .orElseThrow(StaffServiceImpl::accountUnavailable);
        }

        validateStaffFields(dto, assignment, user.getId(), true, true);
        requireEndNotBeforeStart(dto);
        requireNoRecordAt(hospital, user);

        Staff staff = staffMapper.toStaff(dto, user, hospital, department, assignment);
        Staff savedStaff = staffRepository.save(staff);

        if (dto.getHeadOfDepartment() != null && dto.getHeadOfDepartment() && department != null) {
            departmentRepository.updateHeadOfDepartment(department.getId(), savedStaff.getId());
        }

        // QA r111 P3-06: the journal names who was added.
        com.example.hms.security.audit.WriteAuditDetail.describe(null, savedStaff.getId(), null,
            com.example.hms.security.audit.AdminAuditDetail.of(auditTarget(savedStaff)));
        return staffMapper.toStaffDTO(savedStaff);
    }

    @Transactional
    public StaffResponseDTO updateStaff(UUID id, StaffRequestDTO dto, Locale locale) {
        Staff existingStaff = findStaffOrThrow(id, locale);
        validateBaseStaffRequirements(dto);

        // Review of #1734 (privacy): authorised before any account is looked up.
        Hospital hospital = hospitalRepository.findByName(dto.getHospitalName())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, dto.getHospitalName()));

        requireHospitalScope(hospital.getId(), locale);
        requireConfirmedHospitalMove(existingStaff, hospital, dto);

        // Review of #1734 (privacy): the department and role are checked before the account too.
        Department department = null;
        if (dto.getDepartmentName() != null && !dto.getDepartmentName().isBlank()) {
            department = departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), dto.getDepartmentName())
                .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, dto.getDepartmentName()));
        }

        validateDepartmentHospitalConsistency(department, hospital);

        Role role = null;
        if (dto.getRoleName() != null && !dto.getRoleName().isBlank()) {
            role = roleRepository.findByCode(dto.getRoleName().toUpperCase())
                .orElseThrow(() -> new ResourceNotFoundException("role.notfound.byname", dto.getRoleName()));
        }

        User user = resolveStaffUser(dto);
        // r81: a staff record belongs to one account. An edit keeps it; another person is a
        // new staff record, created where that person holds a role.
        if (existingStaff.getUser() != null && !existingStaff.getUser().getId().equals(user.getId())) {
            // Review of #1734 (privacy): only an account that already holds a staff role at the record's own
            // hospital is told apart; any other gets the answer an unknown one gets.
            UUID recordHospitalId = existingStaff.getHospital() != null ? existingStaff.getHospital().getId() : null;
            if (recordHospitalId == null || activeStaffAssignmentAt(user.getId(), recordHospitalId).isEmpty()) {
                throw accountUnavailable();
            }
            throw new com.example.hms.exception.FieldBusinessException("userEmail", "staff.user.unchangeable");
        }

        UserRoleHospitalAssignment assignment;
        if (role != null) {
            // Review of #1734: an active, non-patient assignment of that role here; an edit may keep the record's
            // own one (a deactivated member's record stays editable), never take another retired one.
            UserRoleHospitalAssignment own = existingStaff.getAssignment();
            Role requested = role;
            assignment = activeStaffAssignmentAt(user.getId(), hospital.getId(), role.getId())
                .or(() -> Optional.ofNullable(own)
                    .filter(a -> a.getHospital() != null && hospital.getId().equals(a.getHospital().getId()))
                    .filter(a -> a.getRole() != null && requested.getId().equals(a.getRole().getId())))
                .orElseThrow(StaffServiceImpl::accountUnavailable);
        } else {
            // No role change requested — resolve the user's active assignment at this hospital. Review of #1734: an
            // edit may keep the record's own one (a deactivated member's record stays editable), and only when it is
            // at this hospital: a move to another hospital never carries the old hospital's assignment along.
            UserRoleHospitalAssignment own = existingStaff.getAssignment();
            assignment = activeStaffAssignmentAt(user.getId(), hospital.getId())
                .or(() -> Optional.ofNullable(own)
                    .filter(a -> a.getHospital() != null && hospital.getId().equals(a.getHospital().getId())))
                .orElseThrow(StaffServiceImpl::accountUnavailable);
        }

        String existingLic = existingStaff.getLicenseNumber();
        String newLic = dto.getLicenseNumber();
        boolean licenceChanged = (existingLic == null && newLic != null)
                || (existingLic != null && !existingLic.equals(newLic));
        // The licence is never required; the specialization is asked when the edit gives the
        // record a title it never had (Rex's receptionist-to-radiologist case stays refused).
        boolean titleChanged = existingStaff.getJobTitle() != com.example.hms.mapper.StaffMapper.jobTitle(dto.getJobTitle());
        validateStaffFields(dto, assignment, user.getId(), licenceChanged, titleChanged);
        requireEndNotBeforeStart(dto);
        if (existingStaff.getHospital() == null || !hospital.getId().equals(existingStaff.getHospital().getId())) {
            requireNoRecordAt(hospital, user);
        }

        boolean wasActive = existingStaff.isActive();
        Hospital leftHospital = existingStaff.getHospital();
        StaffAuditSnapshot before = StaffAuditSnapshot.of(existingStaff);
        staffMapper.updateStaffFromDto(dto, existingStaff, user, hospital, department, assignment);
        // QA r111 P3-01 (review of #1732): a record moved to another hospital keeps its id; what it leaves behind at
        // the old hospital (free slots, templates, visits still to come) is handed over there, to that reception.
        if (deactivationEffects != null && leftHospital != null && leftHospital.getId() != null
            && !leftHospital.getId().equals(hospital.getId())) {
            deactivationEffects.handOverAt(existingStaff, leftHospital);
        }
        applyActiveTransition(wasActive, existingStaff, user.getId(), hospital.getId(), assignment.getId());
        Staff updatedStaff = staffRepository.save(existingStaff);
        // QA r111 P3-06: the journal names who was edited and shows each field that changed, old and new.
        com.example.hms.security.audit.WriteAuditDetail.describe(null, updatedStaff.getId(), null,
            com.example.hms.security.audit.AdminAuditDetail.of(auditTarget(updatedStaff),
                before.changesTo(StaffAuditSnapshot.of(updatedStaff))));

        handleHeadOfDepartmentUpdates(dto, existingStaff, department);
        return staffMapper.toStaffDTO(updatedStaff);
    }

    /**
     * QA r117 (RT-J): an edit that names another hospital moves the record, and the person stops working at
     * the hospital it leaves (their slots, templates and coming visits are handed over there). The form used
     * to do it on a plain « save ». It now takes the caller's explicit word; a second hospital is a role
     * assignment, never a move. Checked once the caller is known to have access to both hospitals, so the
     * refusal names nothing they could not already read. An edit that keeps the hospital never comes here.
     */
    private static void requireConfirmedHospitalMove(Staff existingStaff, Hospital target, StaffRequestDTO dto) {
        Hospital current = existingStaff.getHospital();
        if (current == null || current.getId() == null || current.getId().equals(target.getId())) {
            return;
        }
        if (!Boolean.TRUE.equals(dto.getConfirmHospitalMove())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalName",
                "staff.hospital.moveNotConfirmed", current.getName(), target.getName());
        }
    }

    /** One record per person and hospital (V743): a second one, or one moved here beside it, is refused on the person. */
    private void requireNoRecordAt(Hospital hospital, User user) {
        if (staffRepository.findByUserIdAndHospitalId(user.getId(), hospital.getId()).isPresent()) {
            throw new com.example.hms.exception.FieldBusinessException("userEmail", "staff.record.alreadyHere");
        }
    }

    /**
     * QA D907: an edit never switches a deactivated record back on while the
     * access it stands for is off - that read as "active" for someone who
     * cannot sign in here. Access comes back through the assignment (a new
     * code, or a super-admin), which brings the record back with it. And
     * switching a record off through PUT {active:false} cuts the same access
     * DELETE does, under the same rules (#968 review).
     */
    private void applyActiveTransition(boolean wasActive, Staff staff, UUID userId,
                                       UUID hospitalId, UUID assignmentId) {
        if (!wasActive && staff.getAssignment() != null
                && Boolean.FALSE.equals(staff.getAssignment().getActive())) {
            staff.setActive(false);
        }
        if (wasActive && !staff.isActive()) {
            assignmentService.retireStaffAccessAtHospital(userId, hospitalId, assignmentId);
            applyDeactivationEffects(staff);
        }
    }

    @Transactional
    @Override
    public void updateStaffDepartment(String staffEmail, String departmentName, String hospitalName, Locale locale) {
        Hospital hospital = hospitalRepository.findByName(hospitalName)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalName));

        requireHospitalScope(hospital.getId(), locale);

        Staff staff = userRepository.findByEmail(staffEmail)
            .flatMap(user -> com.example.hms.service.support.StaffRecords.at(staffRepository, user.getId(), hospital.getId()))
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, staffEmail));

        Department department = departmentRepository.findByHospitalIdAndNameIgnoreCase(hospital.getId(), departmentName)
            .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, departmentName));

        if (!staff.getHospital().getId().equals(department.getHospital().getId())) {
            throw BusinessRuleException.ofKey("staff.department.wrongHospital");
        }

        staff.setDepartment(department);
        staffRepository.save(staff);
    }

    @Transactional(readOnly = true)
    @Override
    public Staff getStaffEntityById(UUID id, Locale locale) {
        return findStaffOrThrow(id, locale);
    }

    @Override
    @Transactional
    public void deleteStaff(UUID id, Locale locale) {
        Staff staff = findStaffOrThrow(id, locale);

        if (departmentRepository.existsByHeadOfDepartmentId(id)) {
            throw BusinessRuleException.ofKey("staff.delete.isHead", id);
        }

        // QA D907: the dialog promises the person loses access here, and only
        // the staff row used to change - their role assignment stayed on, so
        // they still signed in and read patients. The access this record stood
        // for at its hospital is switched off with it, in this transaction:
        // never the caller's own, never the last super-admin's, never a row the
        // caller may not change (refused, nothing changed). The account stays
        // on - its holder may work at another hospital. A record switched off
        // before this rule still has its access cut on a second deactivation.
        // An open session loses the hospital on its very next request: the
        // hospital scope is rebuilt from the live assignments on every request
        // (ActingScopeResolver.liveContext), so naming this hospital answers
        // 403 NO_LONGER_PERMITTED. The role name itself leaves the session at
        // the next token refresh, which re-reads the active assignments.
        UUID userId = staff.getUser() != null ? staff.getUser().getId() : null;
        UUID hospitalId = staff.getHospital() != null ? staff.getHospital().getId() : null;
        UUID assignmentId = staff.getAssignment() != null ? staff.getAssignment().getId() : null;
        assignmentService.retireStaffAccessAtHospital(userId, hospitalId, assignmentId);

        // QA r111 P3-01: their free slots close, their templates stop and their future visits go to reception's
        // "to reassign" list. Run on a second deactivation too, so a record switched off before this rule is settled.
        applyDeactivationEffects(staff);

        // QA r111 P3-06: DELETE /staff/{id} keeps the record and switches it off. The journal reads it as a
        // deactivation of this person (an update, not « Données supprimées »), with the field that changed.
        java.util.List<java.util.Map<String, String>> changes = com.example.hms.security.audit.AdminAuditDetail.changes();
        com.example.hms.security.audit.AdminAuditDetail.change(changes, "active", staff.isActive(), false);
        com.example.hms.security.audit.WriteAuditDetail.describe(com.example.hms.enums.AuditEventType.DATA_UPDATE,
            staff.getId(), null, com.example.hms.security.audit.AdminAuditDetail.of(auditTarget(staff), changes));

        if (!staff.isActive()) {
            return;
        }

        staff.setActive(false);
        staffRepository.save(staff);
    }

    @Transactional(readOnly = true)
    @Override
    public com.example.hms.payload.dto.staff.StaffDeactivationImpactDTO deactivationImpact(UUID id, Locale locale) {
        // Another hospital's staff member reads as an unknown id (404), never a 403 that confirms the id exists.
        // Working at that hospital is not enough: an admin elsewhere who is only a clinician there does not
        // administer its staff, so the preview is refused like the deactivation itself (review of #1732).
        Staff staff = staffRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, id));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(staff.getHospital(),
            STAFF_NOT_FOUND_KEY, id);
        if (!isStaffVisible(staff) || !administersStaffAt(staff.getHospital() != null ? staff.getHospital().getId() : null)) {
            throw new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, id);
        }
        return deactivationEffects.preview(staff);
    }

    @Transactional(readOnly = true)
    @Override
    public List<com.example.hms.payload.dto.staff.StaffEligibleUserDTO> staffEligibleUsers(UUID hospitalId, Locale locale) {
        // Only one of the caller's own hospitals: any other is refused like every staff read out of scope.
        requireHospitalScope(hospitalId, locale);
        // And one the caller administers: an admin elsewhere who is only a clinician here gets no account list
        // of this hospital (review of #1732).
        if (!administersStaffAt(hospitalId)) {
            throw accessDenied(locale);
        }
        return assignmentRepository.findStaffEligibleUsers(hospitalId).stream()
            .map(user -> new com.example.hms.payload.dto.staff.StaffEligibleUserDTO(user.getId(),
                pickerName(user), pickerUsername(user)))
            .sorted(java.util.Comparator.comparing(com.example.hms.payload.dto.staff.StaffEligibleUserDTO::name,
                java.text.Collator.getInstance(locale != null ? locale : Locale.FRENCH)))
            .toList();
    }

    private static String pickerName(User user) {
        String first = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String last = user.getLastName() != null ? user.getLastName().trim() : "";
        String name = (first + " " + last).trim();
        if (!name.isEmpty()) return name;
        String username = pickerUsername(user);
        // An account with no name and an e-mail for a login is told apart by the start of its id, never its address.
        return username != null ? username : "#" + String.valueOf(user.getId()).substring(0, 8);
    }

    /**
     * Review of #1732 (privacy): nothing stops a login from being an e-mail address, and the picker never shows one.
     * Such a login is left out; the form names the account by its id.
     */
    private static String pickerUsername(User user) {
        String username = user.getUsername();
        return username == null || username.isBlank()
            || com.example.hms.utility.PatientMatchKeys.looksLikeEmail(username) ? null : username;
    }

    /** QA r111 P3-06: a staff member as the audit journal names them (their name, never a contact). */
    private static String auditTarget(Staff staff) {
        return com.example.hms.service.support.ActivePractitionerGuard.displayName(staff);
    }

    /** QA r111 P3-06: the staff fields an edit can change, as the audit row compares them. No contact field. */
    private record StaffAuditSnapshot(String hospital, Object jobTitle, Object employmentType, String specialization,
                                      String department, String role, Boolean active, Object startDate,
                                      Object endDate) {
        static StaffAuditSnapshot of(Staff staff) {
            // QA r117: the hospital too, so a record moved to another hospital reads « hospital: A → B ».
            return new StaffAuditSnapshot(staff.getHospital() != null ? staff.getHospital().getName() : null,
                staff.getJobTitle(), staff.getEmploymentType(), staff.getSpecialization(),
                staff.getDepartment() != null ? staff.getDepartment().getName() : null,
                staff.getAssignment() != null && staff.getAssignment().getRole() != null
                    ? staff.getAssignment().getRole().getCode() : null,
                staff.isActive(), staff.getStartDate(), staff.getEndDate());
        }

        java.util.List<java.util.Map<String, String>> changesTo(StaffAuditSnapshot after) {
            java.util.List<java.util.Map<String, String>> changes = com.example.hms.security.audit.AdminAuditDetail.changes();
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "hospital", hospital, after.hospital);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "jobTitle", jobTitle, after.jobTitle);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "employmentType", employmentType, after.employmentType);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "specialization", specialization, after.specialization);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "department", department, after.department);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "role", role, after.role);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "active", active, after.active);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "startDate", startDate, after.startDate);
            com.example.hms.security.audit.AdminAuditDetail.change(changes, "endDate", endDate, after.endDate);
            return changes;
        }
    }

    private void applyDeactivationEffects(Staff staff) {
        if (deactivationEffects != null) {
            deactivationEffects.apply(staff);
        }
    }

    /**
     * The holder's active staff assignment at this hospital. A patient row is
     * their own care, not a job: linking a staff record to it read a
     * deactivated nurse who is also a patient there as active staff again
     * (QA D907).
     */
    private Optional<UserRoleHospitalAssignment> activeStaffAssignmentAt(UUID userId, UUID hospitalId) {
        // Review of #1734 (privacy): the account's assignments at this hospital only, read by the query; never every
        // hospital's, filtered here.
        return assignmentRepository.findActiveStaffAssignments(userId, hospitalId).stream().findFirst();
    }

    /** {@link #activeStaffAssignmentAt(UUID, UUID)} of one role (review of #1734). */
    private Optional<UserRoleHospitalAssignment> activeStaffAssignmentAt(UUID userId, UUID hospitalId, UUID roleId) {
        return assignmentRepository.findActiveStaffAssignments(userId, hospitalId).stream()
            .filter(a -> a.getRole() != null && roleId.equals(a.getRole().getId()))
            .findFirst();
    }

    @Override
    public StaffMinimalDTO toMinimalDTO(Staff staff) {
        if (staff == null) {
            return null;
        }
        return new StaffMinimalDTO(staff.getId(), staff.getFullName(), staff.getJobTitle());
    }

    /**
     * The account a staff record is for. The picker names it by {@code userId}
     * (review of #1734: no login or address travels, and a username that looks
     * like an id is never taken for one). Without it, {@code userEmail} carries
     * the account's e-mail or, for an account registered by phone only, its
     * username (QA D122).
     */
    private User resolveStaffUser(StaffRequestDTO dto) {
        if (dto.getUserId() != null) {
            return userRepository.findById(dto.getUserId()).orElseThrow(StaffServiceImpl::accountUnavailable);
        }
        String value = dto.getUserEmail() == null ? null : dto.getUserEmail().trim();
        return userRepository.findByEmail(value)
            .or(() -> userRepository.findByUsername(value))
            .orElseThrow(StaffServiceImpl::accountUnavailable);
    }

    /**
     * Review of #1734 (privacy): an account that does not exist, and one that holds no (such) role at the
     * request's hospital, get the same answer, naming nothing: a direct request can neither learn another
     * hospital's account details nor tell which ids or logins exist.
     */
    private static ResourceNotFoundException accountUnavailable() {
        return new ResourceNotFoundException("staff.user.unavailable");
    }

    private void validateBaseStaffRequirements(StaffRequestDTO dto) {
        // QA round 29 sweep (D1318 class): the three named in one answer, not one per request.
        com.example.hms.exception.RequiredFields.check()
            .require(dto.getUserId() != null || (dto.getUserEmail() != null && !dto.getUserEmail().isBlank()),
                "userEmail", "staff.user.required")
            .requireValue(dto.getHospitalName(), "hospitalName", "staff.hospital.required")
            .requireValue(dto.getJobTitle(), "jobTitle", "staff.jobTitle.required")
            // #1096 review: a title the staff form does not offer was refused by JobTitle.valueOf in the
            // mapper, with Java's own English text and no field. It is named on its field, in the same
            // answer as the missing values (D1371).
            .require(dto.getJobTitle() == null || dto.getJobTitle().isBlank()
                    || com.example.hms.mapper.StaffMapper.jobTitle(dto.getJobTitle()) != null,
                "jobTitle", "staff.jobTitle.invalid")
            .orThrow();
    }


    private void handleHeadOfDepartmentUpdates(StaffRequestDTO dto, Staff existingStaff, Department department) {
        if (dto.getHeadOfDepartment() != null) {
            if (Boolean.TRUE.equals(dto.getHeadOfDepartment())) {
                if (department == null) {
                    throw BusinessRuleException.ofKey("staff.head.requiresDepartment");
                }
                departmentRepository.updateHeadOfDepartment(department.getId(), existingStaff.getId());
            } else {
                departmentRepository.clearHeadOfDepartment(existingStaff.getId());
            }
        }
    }

    private void validateDepartmentHospitalConsistency(Department department, Hospital hospital) {
        if (department != null && !department.getHospital().getId().equals(hospital.getId())) {
            throw BusinessRuleException.ofKey("staff.department.wrongHospital");
        }
    }

    private Staff findStaffOrThrow(UUID id, Locale locale) {
        Staff staff = staffRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, id));
        assertStaffAccessible(staff, locale);
        return staff;
    }

    private boolean hasHospitalAccess(UUID hospitalId) {
        if (hospitalId == null) {
            return true;
        }
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        if (context.isSuperAdmin()) {
            return true;
        }
        return HospitalScopeUtils.resolveScope(context).contains(hospitalId);
    }

    private void requireHospitalScope(UUID hospitalId, Locale locale) {
        if (!hasHospitalAccess(hospitalId)) {
            throw accessDenied(locale);
        }
    }

    private void requireHospitalScope(UUID hospitalId) {
        requireHospitalScope(hospitalId, LocaleContextHolder.getLocale());
    }

    /**
     * Does the caller administer staff at this hospital? A verified super-admin, or an ACTIVE hospital-admin
     * (or organisation-admin) assignment covering it: the same scope that lets them change its assignments.
     * Being a member of the hospital in any other role is not enough.
     */
    private boolean administersStaffAt(UUID hospitalId) {
        if (hospitalId == null || accountAccess == null) {
            return false;
        }
        com.example.hms.service.support.UserAccountAccess.AssignmentScope scope = accountAccess.assignmentScope();
        return scope.everywhere() || scope.hospitalIds().contains(hospitalId)
            || scope.staffOnlyHospitalIds().contains(hospitalId);
    }

    private boolean isStaffVisible(Staff staff) {
        UUID hospitalId = staff != null && staff.getHospital() != null ? staff.getHospital().getId() : null;
        return hasHospitalAccess(hospitalId);
    }

    private void assertStaffAccessible(Staff staff, Locale locale) {
        if (!isStaffVisible(staff)) {
            throw accessDenied(locale);
        }
    }


    /**
     * The job titles that take a licence number: the same list as the staff form's
     * {@code licencedTitles} (staff-list.ts), which sends a licence only for these.
     * {@code StaffFormRuleParityTest} holds the two lists equal.
     */
    public static final Set<String> CLINICAL_JOB_TITLES = Set.of(
        "DOCTOR", "PHYSICIAN", "SURGEON", "ANESTHESIOLOGIST", "RADIOLOGIST",
        "PHYSIOTHERAPIST", "PSYCHOLOGIST",
        "NURSE", "NURSE_PRACTITIONER", "MIDWIFE",
        "PHARMACIST",
        "LAB_TECHNICIAN", "LABORATORY_SCIENTIST"
    );

    /**
     * The job titles that take a medical specialization: the same list as the staff
     * form's {@code specialtyTitles}, which sends a specialization only for these
     * (QA D195). A specialization is required only where the form collects it.
     */
    public static final Set<String> SPECIALTY_JOB_TITLES = Set.of(
        "DOCTOR", "PHYSICIAN", "SURGEON", "ANESTHESIOLOGIST", "RADIOLOGIST"
    );

    private static boolean titleIn(StaffRequestDTO dto, Set<String> titles) {
        return dto.getJobTitle() != null && titles.contains(dto.getJobTitle().trim().toUpperCase(java.util.Locale.ROOT));
    }

    /*
     * QA D1536 (round 40): RequiredFields and FieldBusinessException take the
     * message KEY and resolve it only when the field is refused. The round-30
     * D1355 refactor handed them a message already looked up through the
     * message source, so every save looked four keys up, valid fields or not,
     * and the nurse and radiologist keys were in no bundle: every nurse or
     * radiologist save answered 500 (NoSuchMessageException). The key is now
     * passed as is, and MessageKeyResolutionGuardTest holds every key the
     * code hands to the message source against every bundle.
     *
     * A role asks only for what the staff form collects for the job title: a
     * specialization for a physician title. A
     * doctor or radiologist role on another title could never be saved from the
     * form, which drops both (#1096 review). And every missing value is named in
     * ONE refusal (QA D1355), before the duplicate-licence check.
     *
     * #1096 review (Rex): the licence is required whenever the resulting title is a
     * licensed one, edit included (an edit that moves a record to a licensed title with
     * no licence was accepted); and the role's own fields follow the RESOLVED assignment,
     * not the optional roleName of the request (omitting it skipped them).
     *
     * Decision 2026-11-09: clinicians are credentialed on their diploma, so a licence
     * number is never required, for any title, on create or edit (and may be cleared). A
     * non-blank number is still checked for uniqueness.
     *
     * @param assignment     the assignment the record is saved under
     * @param checkLicence   whether licence uniqueness is checked: always on create, on an
     *                       update only when the licence number changes
     * @param titleIsNew     whether the record takes this job title now: always on create, on
     *                       an update when the title changes
     */
    private void validateStaffFields(StaffRequestDTO dto, UserRoleHospitalAssignment assignment, UUID userId,
                                     boolean checkLicence,
                                     boolean titleIsNew) {
        boolean specialty = titleIsNew && titleIn(dto, SPECIALTY_JOB_TITLES);
        com.example.hms.exception.RequiredFields required = com.example.hms.exception.RequiredFields.check();
        String roleName = assignment.getRole() == null || assignment.getRole().getCode() == null
            ? "" : assignment.getRole().getCode().trim().toUpperCase(java.util.Locale.ROOT);
        switch (roleName) {
            case "ROLE_DOCTOR":
                if (specialty) {
                    required.requireValue(dto.getSpecialization(), "specialization",
                        "staff.doctor.specializationRequired");
                }
                break;
            case "ROLE_NURSE":
                required.requireValue(dto.getEmploymentType(), "employmentType", "staff.nurse.employmentTypeRequired")
                    .requireValue(dto.getStartDate(), "startDate", "staff.nurse.startDateRequired");
                break;
            case "ROLE_RADIOLOGIST":
                required.requireValue(dto.getStartDate(), "startDate", "staff.radiologist.startDateRequired");
                if (specialty) {
                    required.requireValue(dto.getSpecialization(), "specialization",
                        "staff.radiologist.specializationRequired");
                }
                break;
            default:
                break;
        }
        required.orThrow();
        if (checkLicence && org.springframework.util.StringUtils.hasText(dto.getLicenseNumber())
                && staffRepository.existsByLicenseNumberAndUserIdNot(dto.getLicenseNumber(), userId)) {
            // QA D1301 class (round 29): a licence number another record holds is marked on its field.
            throw new com.example.hms.exception.FieldBusinessException("licenseNumber", "staff.license.duplicate",
                dto.getLicenseNumber());
        }
    }

    /**
     * Every staff record, whatever its role: an end date before the start date is
     * refused on the end date. The request is authoritative (#1096 review): the
     * mapper writes both dates as sent, so the rule judges the dates sent, and an
     * edit that leaves the start out clears it (a nurse or a radiologist cannot:
     * their start date is required).
     */
    private static void requireEndNotBeforeStart(StaffRequestDTO dto) {
        if (dto.getEndDate() != null && dto.getStartDate() != null && dto.getEndDate().isBefore(dto.getStartDate())) {
            throw new com.example.hms.exception.FieldBusinessException("endDate", "staff.endDate.beforeStart");
        }
    }

    // ── MVP 3: Lab staff management ─────────────────────────────

    private static final Set<String> LAB_ROLE_CODES = Set.of(
        "ROLE_LAB_TECHNICIAN", "ROLE_LAB_SCIENTIST", "ROLE_LAB_MANAGER", ROLE_LAB_DIRECTOR
    );

    private static final Set<String> ASSIGNABLE_LAB_ROLES = Set.of(
        "ROLE_LAB_TECHNICIAN", "ROLE_LAB_SCIENTIST", "ROLE_LAB_MANAGER"
    );

    @Override
    @Transactional(readOnly = true)
    public Page<StaffResponseDTO> getLabStaffByHospitalId(UUID hospitalId, Pageable pageable) {
        requireHospitalScope(hospitalId);
        return staffRepository.findLabStaffByHospitalId(hospitalId, LAB_ROLE_CODES, pageable)
            .map(staffMapper::toStaffDTO);
    }

    /** The roles that may change a lab role, held at the staff member's own hospital. */
    private static final Set<String> LAB_ROLE_ADMINISTERING_CODES = Set.of(
        "ROLE_HOSPITAL_ADMIN", "HOSPITAL_ADMIN", ROLE_LAB_DIRECTOR, "LAB_DIRECTOR"
    );

    /**
     * QA D846: a lab director at hospital A who is a doctor or technician at
     * hospital B passes {@link #requireHospitalScope} for B (any assignment
     * there puts B in scope) and holds ROLE_LAB_DIRECTOR (from A). Only a
     * verified super-admin, or an ACTIVE hospital-admin / lab-director
     * assignment at the staff member's hospital, may change a lab role there.
     */
    private AccessDeniedException accessDenied(Locale locale) {
        String message = messageSource.getMessage("access.denied", null, "Access denied", locale);
        return new AccessDeniedException(message != null ? message : "Access denied");
    }

    private void requireLabRoleAuthorityAt(UUID hospitalId, Locale locale) {
        if (actingScopeResolver.isVerifiedSuperAdmin()) {
            return;
        }
        UUID callerId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        if (callerId == null || hospitalId == null
            || com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId)
            || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                callerId, hospitalId, LAB_ROLE_ADMINISTERING_CODES)) {
            throw accessDenied(locale);
        }
    }

    @Override
    @Transactional
    public StaffResponseDTO updateStaffLabRole(UUID staffId, String newRoleCode, Locale locale) {
        if (!ASSIGNABLE_LAB_ROLES.contains(newRoleCode)) {
            throw BusinessRuleException.ofKey("staff.lab.role.invalid", String.join(", ", ASSIGNABLE_LAB_ROLES));
        }

        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, staffId));

        // Verify the staff belongs to the caller's hospital scope, and that the
        // caller holds an administering role AT THAT hospital: the scope covers
        // every hospital with any assignment of the caller's, while the
        // ROLE_LAB_DIRECTOR / ROLE_HOSPITAL_ADMIN authority is global (QA D846).
        requireHospitalScope(staff.getHospital().getId());
        requireLabRoleAuthorityAt(staff.getHospital().getId(), locale);

        // Verify current role is a lab role (cannot change non-lab staff)
        UserRoleHospitalAssignment assignment = staff.getAssignment();
        String currentCode = assignment.getRole().getCode();
        if (!LAB_ROLE_CODES.contains(currentCode)) {
            throw BusinessRuleException.ofKey("staff.lab.role.nonLabStaff", currentCode);
        }

        // Don't allow changing LAB_DIRECTOR role via this endpoint
        if (ROLE_LAB_DIRECTOR.equals(currentCode)) {
            throw BusinessRuleException.ofKey("staff.lab.role.directorProtected");
        }

        if (newRoleCode.equals(currentCode)) {
            return staffMapper.toStaffDTO(staff);  // no-op
        }

        // Look up the new role entity
        Role newRole = roleRepository.findByCode(newRoleCode)
            .orElseThrow(() -> new ResourceNotFoundException("staff.lab.role.notFound", newRoleCode));

        // QA D789: no new role at an archived hospital.
        com.example.hms.security.provider.FacilityAssignmentGuard.requireOpenForAssignment(assignment.getHospital());
        // Update the assignment's role
        assignment.setRole(newRole);
        assignmentRepository.save(assignment);

        return staffMapper.toStaffDTO(staff);
    }

}
