package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.SessionBootstrapResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.SessionStaffRecord;
import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.provider.ProviderConfinementPolicy;
import com.example.hms.security.tenant.ActingScopeResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthBootstrapServiceImpl implements AuthBootstrapService {

    private static final String ROLE_PATIENT = "ROLE_PATIENT";

    private static final String KEYCLOAK_AUTH_SOURCE = "keycloak";

    private final UserRepository userRepository;
    private final StaffRepository staffRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final TenantRoleAssignmentAccessor tenantRoleAssignmentAccessor;

    @Override
    @Transactional
    public SessionBootstrapResponseDTO resolveCurrentSession(String username, java.util.Set<String> sessionRoles) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("user.notFoundByUsername", username));

        // Side-effect: track most-recent OIDC login timestamp
        if (KEYCLOAK_AUTH_SOURCE.equals(user.getAuthSource())) {
            user.setLastOidcLoginAt(OffsetDateTime.now(ZoneOffset.UTC));
            userRepository.save(user);
        }

        List<TenantRoleAssignment> assignments =
                tenantRoleAssignmentAccessor.findAssignmentsForUser(user.getId());

        // r81: a user who works somewhere is offered the hospitals where they work; one where they
        // are only registered as a patient is theirs through the patient portal, which reads no
        // hospital list. A patient-only user keeps every hospital that registered them.
        // QA D5204: the hospitals offered are those the session may act at, where its roles are held.
        List<TenantRoleAssignment> sessionAssignments =
                com.example.hms.security.ActingHospitalRoles.ofSession(assignments, sessionRoles);

        // The session's roles, not the account's: a session opened as nurse by an account that also
        // administers another hospital is a nurse session, and says so (roles, superAdmin,
        // hospitalAdmin). A patient row is the session's only when it carries the patient role
        // (ofSession keeps every patient row for the hospital scope below).
        boolean patientSession = sessionRoles == null || sessionRoles.contains(ROLE_PATIENT);
        List<String> roles = sessionAssignments.stream()
                .filter(TenantRoleAssignment::active)
                .filter(a -> patientSession || !isPatientRole(a.roleCode()))
                .filter(a -> a.roleCode() != null && !a.roleCode().isBlank())
                // The role the session acts as through the row: a surgeon's row of a doctor
                // session reports DOCTOR, as the session was opened.
                .map(a -> com.example.hms.security.ActingHospitalRoles.sessionRoleOf(a.roleCode(), sessionRoles))
                .distinct()
                .toList();

        boolean isSuperAdmin = roles.stream()
                .anyMatch(r -> r.equalsIgnoreCase("ROLE_SUPER_ADMIN"));
        boolean isHospitalAdmin = roles.stream()
                .anyMatch(r -> r.equalsIgnoreCase("ROLE_HOSPITAL_ADMIN"));

        // The session's own work rows: an active row of a role other than PATIENT that it carries.
        List<SessionStaffRecord.WorkRow> workRows = SessionStaffRecord.workRows(sessionAssignments, sessionRoles);
        boolean worksSomewhere = !workRows.isEmpty();
        List<UUID> permittedHospitalIds = sessionAssignments.stream()
                .filter(TenantRoleAssignment::active)
                .filter(a -> !worksSomewhere || !isPatientRole(a.roleCode()))
                .map(TenantRoleAssignment::hospitalId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        // r81: the primary hospital is one where the user works when they work somewhere; a
        // hospital where they are only registered as a patient comes after it.
        UUID primaryHospitalId = workRows.stream()
                .map(SessionStaffRecord.WorkRow::hospitalId)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(permittedHospitalIds.isEmpty() ? null : permittedHospitalIds.get(0));

        String primaryHospitalName = null;
        if (primaryHospitalId != null) {
            primaryHospitalName = hospitalRepository.findById(primaryHospitalId)
                    .map(h -> h.getName())
                    .orElse(null);
        }

        // QA r118 (Y-1): somebody working at several hospitals in one role chooses the one they act at;
        // the portal offers these, by name. Only a session that works somewhere is offered a choice,
        // and only among the hospitals of its own rows: the same set the resolver accepts as
        // X-Hospital-Id, never a wider one.
        List<SessionBootstrapResponseDTO.HospitalRef> workHospitals = worksSomewhere
                ? workHospitals(permittedHospitalIds)
                : List.of();

        // Staff profile (optional): the account's staff record, when it is this session's
        // (SessionStaffRecord); every one of the account when no session narrows it. The account has
        // one record per hospital (V743): the portal is given each of the session's, and names the
        // one of the hospital it acts at.
        List<Staff> accountRecords = staffRepository.findByUserId(user.getId());
        List<Staff> sessionRecords = sessionRoles == null ? accountRecords
                : SessionStaffRecord.describing(accountRecords, workRows);
        Staff staff = (sessionRoles == null
                ? com.example.hms.service.support.StaffRecords.pick(accountRecords, primaryHospitalId)
                : SessionStaffRecord.of(accountRecords, workRows, primaryHospitalId)).orElse(null);

        UUID staffId = null;
        String staffRoleCode = null;
        UUID departmentId = null;
        String departmentName = null;

        if (staff != null) {
            staffId = staff.getId();
            // The session's role at the staff record's hospital (the account's first row there
            // when no session narrows it).
            if (staff.getHospital() != null) {
                UUID staffHospitalId = staff.getHospital().getId();
                staffRoleCode = sessionRoles == null
                        ? assignments.stream()
                                .filter(TenantRoleAssignment::active)
                                .filter(a -> staffHospitalId.equals(a.hospitalId()))
                                .map(TenantRoleAssignment::roleCode)
                                .filter(code -> code != null && !code.isBlank())
                                .findFirst()
                                .orElse(null)
                        : SessionStaffRecord.roleAt(staff, workRows);
                // Use staff hospital as primary when no explicit primary from assignments
                if (primaryHospitalId == null) {
                    primaryHospitalId = staffHospitalId;
                    primaryHospitalName = staff.getHospital().getName();
                }
            }
            if (staff.getDepartment() != null) {
                departmentId = staff.getDepartment().getId();
                departmentName = staff.getDepartment().getName();
            }
        }

        // Patient profile (optional)
        Patient patient = patientRepository.findByUserId(user.getId()).orElse(null);
        UUID patientId = patient != null ? patient.getId() : null;

        Instant lastOidcLoginAt = user.getLastOidcLoginAt() != null
                ? user.getLastOidcLoginAt().toInstant()
                : null;

        log.debug("[BOOTSTRAP] Resolved session roles={} primaryHospital={}", roles, primaryHospitalId);

        return SessionBootstrapResponseDTO.builder()
                .userId(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .firstName(user.getFirstName())
                .lastName(user.getLastName())
                .profileImageUrl(user.getProfileImageUrl())
                .authSource(user.getAuthSource())
                .roles(roles)
                .superAdmin(isSuperAdmin)
                .hospitalAdmin(isHospitalAdmin)
                // The confinement rule itself, over the assignments already read.
                .providerUser(ProviderConfinementPolicy.isConfined(
                        ActingScopeResolver.liveContext(user.getId(), user.getUsername(), assignments)))
                .primaryHospitalId(primaryHospitalId)
                .primaryHospitalName(primaryHospitalName)
                .permittedHospitalIds(permittedHospitalIds)
                .workHospitals(workHospitals)
                .staffId(staffId)
                .staffRecords(sessionRecords.stream()
                        .filter(s -> s.getHospital() != null)
                        .map(s -> new SessionBootstrapResponseDTO.StaffRecordRef(s.getHospital().getId(), s.getId()))
                        .toList())
                .staffRoleCode(staffRoleCode)
                .departmentId(departmentId)
                .departmentName(departmentName)
                .patientId(patientId)
                .lastOidcLoginAt(lastOidcLoginAt)
                .build();
    }

    /** The session's hospitals with their names, in the order of {@code hospitalIds}. */
    private List<SessionBootstrapResponseDTO.HospitalRef> workHospitals(List<UUID> hospitalIds) {
        if (hospitalIds.isEmpty()) {
            return List.of();
        }
        java.util.Map<UUID, String> names = new java.util.HashMap<>();
        hospitalRepository.findAllById(hospitalIds)
                .forEach(hospital -> names.put(hospital.getId(), hospital.getName()));
        return hospitalIds.stream()
                .filter(names::containsKey)
                .map(id -> new SessionBootstrapResponseDTO.HospitalRef(id, names.get(id)))
                .toList();
    }

    /** PATIENT, with or without the ROLE_ prefix. */
    private static boolean isPatientRole(String roleCode) {
        if (roleCode == null) {
            return false;
        }
        String code = roleCode.trim().toUpperCase(java.util.Locale.ROOT);
        return "ROLE_PATIENT".equals(code) || "PATIENT".equals(code);
    }
}
