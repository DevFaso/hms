package com.example.hms.security;

import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.springframework.security.core.Authentication;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.example.hms.config.SecurityConstants.ROLE_DOCTOR;
import static com.example.hms.config.SecurityConstants.ROLE_PATIENT;
import static com.example.hms.config.SecurityConstants.ROLE_SUPER_ADMIN;
import static com.example.hms.config.SecurityConstants.ROLE_SURGEON;

/**
 * QA D5204: the one rule for where a role counts. A role held through an assignment at a hospital
 * counts at that hospital only, and a session acts only through the roles it was opened with.
 *
 * <p>Two steps, applied by every producer of a request's {@link HospitalContext} and by both auth
 * filters:
 * <ol>
 *   <li><b>The session's hospitals</b> ({@link #ofSession}): the assignments that build the context
 *       are those whose role the session carries. A session opened as doctor at A, by an account
 *       that also administers B, may act at A only; B is not one of its hospitals, so naming it is
 *       refused like any hospital the caller does not hold.</li>
 *   <li><b>The roles where the request acts</b> ({@link #authoritiesAt}): once the request is pinned
 *       to a hospital, a role the account holds only at other hospitals is dropped from the
 *       request's authorities, so no {@code @PreAuthorize} or matcher can admit it there. A session
 *       carrying several roles (an identity-provider token lists all of them) keeps, at each
 *       hospital, only those held there.</li>
 * </ol>
 *
 * <p>Patient rows are never narrowed: where a staff caller is only a patient is the r81 rule's
 * ({@code HospitalContextRequestOverrides.actsOnlyAsPatientAt}). A verified super-admin keeps their
 * inherited roles; their clinical acts are {@link ClinicalActor}'s. A role bound to no hospital (a
 * global row, a legacy account-level role) counts everywhere.
 *
 * <p>{@code ActingHospitalRolesGuardTest} fails if a context producer stops applying it.
 */
public final class ActingHospitalRoles {

    private static final String ROLE_PREFIX = "ROLE_";

    private ActingHospitalRoles() {
    }

    /**
     * The roles a session was opened with: the {@code ROLE_*} authorities of its token (already
     * widened by {@link RoleExpansion#expand}), as the auth filter received them, before this request's
     * narrowing ({@link SuperAdminAuthorities#sessionAuthoritiesOf}). A scope and listing input only:
     * what the request may do is decided by its narrowed authorities. {@code null} when there is no session role set to
     * narrow by: no authentication, or the MFA challenge token, which is confined to the MFA step
     * and carries no role.
     */
    // null, not empty: "no session to narrow by" keeps every assignment, while an empty role set
    // keeps none (ofSession).
    @SuppressWarnings("java:S1168")
    public static Set<String> sessionRolesOf(Authentication authentication) {
        if (authentication == null || MfaChallengeScope.isChallengeSession(authentication)) {
            return null;
        }
        // The session's roles, not this request's narrowed authorities: which hospitals the session may
        // act at does not depend on the hospital this request happens to act at.
        Set<String> roles = new LinkedHashSet<>();
        for (String authority : SuperAdminAuthorities.sessionAuthoritiesOf(authentication)) {
            String role = normalize(authority);
            if (role != null) {
                roles.add(role);
            }
        }
        return roles;
    }

    /**
     * The assignments a session acts through: patient rows, and every row whose role the session
     * carries (a physician's or surgeon's row through a doctor session too: the login offers DOCTOR
     * for them). {@code sessionRoles == null} keeps them all (no session to narrow by).
     */
    public static List<TenantRoleAssignment> ofSession(List<TenantRoleAssignment> assignments,
                                                      Set<String> sessionRoles) {
        if (assignments == null || sessionRoles == null) {
            return assignments;
        }
        return assignments.stream()
            .filter(assignment -> carriedBy(assignment.roleCode(), sessionRoles))
            .toList();
    }

    /**
     * The session role set of the roles a token was minted with (the sign-in's, a refresh's), widened
     * as {@link JwtTokenProvider} widens them: what {@link #sessionRolesOf} reads from the request.
     */
    public static Set<String> sessionRoles(Collection<String> tokenRoles) {
        Set<String> roles = new LinkedHashSet<>();
        if (tokenRoles != null) {
            for (String role : RoleExpansion.expand(tokenRoles.stream()
                    .filter(Objects::nonNull)
                    .map(ActingHospitalRoles::assignmentRoleCode)
                    .filter(Objects::nonNull)
                    .toList())) {
                roles.add(role);
            }
        }
        return roles;
    }

    /**
     * The role a session carrying {@code sessionRoles} acts as through an assignment of
     * {@code assignmentRole}: the assignment's own role when the session carries it (or it is the
     * patient role, or there is no session to narrow by), else {@code ROLE_DOCTOR} for a
     * physician's or surgeon's row of a doctor session (the login offers DOCTOR for them). What
     * the session answers report, so a session opened as doctor says doctor.
     */
    public static String sessionRoleOf(String assignmentRole, Set<String> sessionRoles) {
        String role = assignmentRoleCode(assignmentRole);
        if (role == null || sessionRoles == null || ROLE_PATIENT.equals(role) || sessionRoles.contains(role)) {
            return assignmentRole;
        }
        if ((RoleExpansion.ROLE_PHYSICIAN.equals(role) || ROLE_SURGEON.equals(role))
            && sessionRoles.contains(ROLE_DOCTOR)) {
            return ROLE_DOCTOR;
        }
        return assignmentRole;
    }

    /** Whether a session carrying {@code sessionRoles} acts through {@code assignment}. */
    public static boolean carries(com.example.hms.model.UserRoleHospitalAssignment assignment,
                                  Set<String> sessionRoles) {
        return assignment != null && assignment.getRole() != null
            && carriedBy(assignment.getRole().getCode(), sessionRoles);
    }

    private static boolean carriedBy(String assignmentRole, Set<String> sessionRoles) {
        String role = assignmentRoleCode(assignmentRole);
        if (role == null) {
            return false;
        }
        if (ROLE_PATIENT.equals(role) || sessionRoles.contains(role)) {
            return true;
        }
        return (RoleExpansion.ROLE_PHYSICIAN.equals(role) || ROLE_SURGEON.equals(role))
            && sessionRoles.contains(ROLE_DOCTOR);
    }

    /**
     * {@code authorities} less every role that does not count where the request acts:
     * <ul>
     *   <li>pinned to a hospital: every role the caller holds only at other hospitals;</li>
     *   <li>pinned to none while working at several (no hospital named): every role not held at
     *       ALL of them, since the request may read any of them ({@link ClinicalActor} refuses the
     *       same way). A session of one role held at each keeps it.</li>
     * </ul>
     * {@code verifiedSuperAdmin} is the context's live super-admin flag, as {@link SuperAdminAuthorities}
     * read it. Unchanged for a verified super-admin, a caller who works nowhere (a patient, global view),
     * a context without per-hospital roles, and every authority that is not a role, is the patient role
     * (bounded by ownership, not by a hospital) or is a role bound to no hospital.
     */
    public static Set<String> authoritiesAt(Collection<String> authorities, HospitalContext context,
                                            boolean verifiedSuperAdmin) {
        Set<String> current = new LinkedHashSet<>(authorities);
        if (context == null || verifiedSuperAdmin) {
            return current;
        }
        Map<UUID, Set<String>> byHospital = context.getHospitalRoles();
        if (byHospital == null || byHospital.isEmpty()) {
            return current;
        }
        java.util.Optional<Set<String>> counting = rolesCountingWhereTheRequestActs(context, byHospital);
        if (counting.isEmpty()) {
            return current;
        }
        Set<String> here = counting.get();
        Set<String> global = widened(context.getGlobalRoles());
        Set<String> bound = new HashSet<>();
        for (Set<String> roles : byHospital.values()) {
            bound.addAll(widened(roles));
        }
        bound.removeAll(global);
        bound.remove(ROLE_PATIENT);
        current.removeIf(authority -> bound.contains(authority) && !here.contains(authority));
        return current;
    }

    /**
     * The hospital-bound roles that count for this request: those held at the pinned hospital, else
     * those held at every hospital where the caller works; empty when the caller works nowhere.
     */
    private static java.util.Optional<Set<String>> rolesCountingWhereTheRequestActs(HospitalContext context,
                                                               Map<UUID, Set<String>> byHospital) {
        UUID acting = ActingScopeResolver.pinnedHospitalIdOf(context);
        if (acting != null) {
            return java.util.Optional.of(widened(byHospital.getOrDefault(acting, Set.of())));
        }
        Set<UUID> worksAt = context.getStaffHospitalIds();
        if (worksAt == null || worksAt.isEmpty()) {
            return java.util.Optional.empty();
        }
        Set<String> everywhere = null;
        for (UUID hospital : worksAt) {
            Set<String> held = widened(byHospital.getOrDefault(hospital, Set.of()));
            if (everywhere == null) {
                everywhere = new HashSet<>(held);
            } else {
                everywhere.retainAll(held);
            }
        }
        return java.util.Optional.ofNullable(everywhere);
    }

    /** Roles widened by the doctor equivalence only: a super-admin row never lends its inherited roles. */
    private static Set<String> widened(Collection<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Set.of();
        }
        return RoleExpansion.expand(roles.stream()
            .map(ActingHospitalRoles::assignmentRoleCode)
            .filter(Objects::nonNull)
            .filter(role -> !ROLE_SUPER_ADMIN.equals(role))
            .toList());
    }

    /** An assignment's role code as the context carries it: upper case, {@code ROLE_}-prefixed. */
    private static String assignmentRoleCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith(ROLE_PREFIX) ? upper : ROLE_PREFIX + upper;
    }

    /** An authority that is a role, upper case; {@code null} for any other authority. */
    private static String normalize(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        if (!upper.startsWith(ROLE_PREFIX)) {
            return null;
        }
        return upper;
    }
}
