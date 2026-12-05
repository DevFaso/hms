package com.example.hms.security;

import com.example.hms.security.auth.TenantRoleAssignment;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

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
     * widened by {@link RoleExpansion#expand}). {@code null} when there is no session role set to
     * narrow by: no authentication, or the MFA challenge token, which is confined to the MFA step
     * and carries no role.
     */
    public static Set<String> sessionRolesOf(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null
            || MfaChallengeScope.isChallengeSession(authentication)) {
            return null;
        }
        Set<String> roles = new LinkedHashSet<>();
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            String role = normalize(authority == null ? null : authority.getAuthority());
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

    /** Whether a session carrying {@code sessionRoles} acts through an assignment in {@code assignmentRole}. */
    static boolean carriedBy(String assignmentRole, Set<String> sessionRoles) {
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
     * {@code authorities} less every role the caller holds only at hospitals other than the one the
     * request is pinned to. {@code verifiedSuperAdmin} is the context's live super-admin flag, as
     * {@link SuperAdminAuthorities} read it. Unchanged for a verified super-admin, a request pinned to no hospital,
     * a context without per-hospital roles, and every authority that is not a role or is a role
     * bound to no hospital.
     */
    public static Set<String> authoritiesAt(Collection<String> authorities, HospitalContext context,
                                            boolean verifiedSuperAdmin) {
        Set<String> current = new LinkedHashSet<>(authorities);
        if (context == null || verifiedSuperAdmin) {
            return current;
        }
        Map<UUID, Set<String>> byHospital = context.getHospitalRoles();
        UUID acting = ActingScopeResolver.pinnedHospitalIdOf(context);
        if (acting == null || byHospital == null || byHospital.isEmpty()) {
            return current;
        }
        Set<String> global = widened(context.getGlobalRoles());
        Set<String> bound = new HashSet<>();
        for (Set<String> roles : byHospital.values()) {
            bound.addAll(widened(roles));
        }
        bound.removeAll(global);
        Set<String> here = widened(byHospital.getOrDefault(acting, Set.of()));
        current.removeIf(authority -> bound.contains(authority) && !here.contains(authority));
        return current;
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
