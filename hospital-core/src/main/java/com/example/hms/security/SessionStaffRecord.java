package com.example.hms.security;

import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.security.auth.TenantRoleAssignment;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The one rule for whether the account's staff record describes a SESSION.
 *
 * <p>A staff member with several roles opens a session with one of them (and an identity-provider
 * session carries its token's roles). What a session answer says about the person at work (the
 * session bootstrap's {@code staffId} and {@code staffRoleCode}, the sign-in answer's
 * {@code staffId}, {@code profileType} and licence) is the session's: the account's staff record
 * counts only when the session works somewhere (a role other than PATIENT) and either at the
 * record's hospital or through a role bound to no hospital (a verified super-admin, a role held
 * everywhere). A nurse session at A is not described by a record at B, and a patient session by
 * none; the staff role code is the session's role at the record's hospital, never the account's
 * first row there.
 *
 * <p>{@code SessionDescriptorGuardTest} fails if a session answer sets a staff id without this rule.
 */
public final class SessionStaffRecord {

    private static final String ROLE_PATIENT = "ROLE_PATIENT";

    /** One active row a session works through: its hospital ({@code null}: bound to none) and role. */
    public record WorkRow(UUID hospitalId, String roleCode) {
    }

    private SessionStaffRecord() {
    }

    /**
     * The work rows of a session's assignments (already narrowed by
     * {@link ActingHospitalRoles#ofSession}): active, of a role other than PATIENT, each with the
     * role the session acts as through it ({@link ActingHospitalRoles#sessionRoleOf}).
     */
    public static List<WorkRow> workRows(Collection<TenantRoleAssignment> sessionAssignments,
                                         Set<String> sessionRoles) {
        if (sessionAssignments == null) {
            return List.of();
        }
        return sessionAssignments.stream()
            .filter(TenantRoleAssignment::active)
            .filter(a -> isWorkRole(a.roleCode()))
            .map(a -> new WorkRow(a.hospitalId(), ActingHospitalRoles.sessionRoleOf(a.roleCode(), sessionRoles)))
            .toList();
    }

    /**
     * The work rows of a session carrying {@code sessionRoles} ({@link ActingHospitalRoles#sessionRoles}),
     * read from the account's assignment entities.
     */
    public static List<WorkRow> workRowsOf(Collection<UserRoleHospitalAssignment> assignments,
                                           Set<String> sessionRoles) {
        if (assignments == null) {
            return List.of();
        }
        return assignments.stream()
            .filter(a -> Boolean.TRUE.equals(a.getActive()) && a.getRole() != null)
            .filter(a -> ActingHospitalRoles.carries(a, sessionRoles))
            .filter(a -> isWorkRole(a.getRole().getCode()))
            .map(a -> new WorkRow(a.getHospital() == null ? null : a.getHospital().getId(),
                ActingHospitalRoles.sessionRoleOf(a.getRole().getCode(), sessionRoles)))
            .toList();
    }

    /** Whether the account's staff record {@code staff} describes the session working through {@code work}. */
    public static boolean describes(Staff staff, List<WorkRow> work) {
        if (staff == null || work == null || work.isEmpty()) {
            return false;
        }
        boolean unbound = work.stream().anyMatch(row -> row.hospitalId() == null);
        UUID staffHospital = staff.getHospital() == null ? null : staff.getHospital().getId();
        return unbound || staffHospital != null
            && work.stream().map(WorkRow::hospitalId).anyMatch(staffHospital::equals);
    }

    /**
     * Of the account's records (one per hospital, V743), the one that describes the session: at
     * {@code hospitalId} (the session's first hospital) when it has one there, else at a hospital
     * the session works at, else the oldest that {@link #describes} it.
     */
    public static Optional<Staff> of(Collection<Staff> records, List<WorkRow> work, UUID hospitalId) {
        List<Staff> described = describing(records, work);
        List<Staff> worked = described.stream()
            .filter(staff -> work.stream().anyMatch(row -> staff.getHospital() != null
                && staff.getHospital().getId().equals(row.hospitalId())))
            .toList();
        return com.example.hms.service.support.StaffRecords.pick(worked.isEmpty() ? described : worked, hospitalId);
    }

    /** Every record of the account that {@link #describes} the session. */
    public static List<Staff> describing(Collection<Staff> records, List<WorkRow> work) {
        return records == null ? List.of() : records.stream().filter(staff -> describes(staff, work)).toList();
    }

    /**
     * The session's role at the staff record's hospital: a row held there first, else a row bound
     * to no hospital (which {@link #describes} also counts there, e.g. a super-admin's);
     * {@code null} when neither applies.
     */
    public static String roleAt(Staff staff, List<WorkRow> work) {
        if (staff == null || staff.getHospital() == null || work == null) {
            return null;
        }
        UUID staffHospital = staff.getHospital().getId();
        return work.stream()
            .filter(row -> staffHospital.equals(row.hospitalId()))
            .map(WorkRow::roleCode)
            .filter(Objects::nonNull)
            .findFirst()
            .or(() -> work.stream()
                .filter(row -> row.hospitalId() == null)
                .map(WorkRow::roleCode)
                .filter(Objects::nonNull)
                .findFirst())
            .orElse(null);
    }

    private static boolean isWorkRole(String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        return !ROLE_PATIENT.equals(upper) && !"PATIENT".equals(upper);
    }
}
