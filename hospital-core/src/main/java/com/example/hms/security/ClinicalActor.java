package com.example.hms.security;

import com.example.hms.config.SecurityConstants;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.context.ImpersonationContextHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * User decision 2026-11-14 (imaging access): a clinical act is done through a clinical role the
 * caller holds on their own, never through an administrative one.
 *
 * <p>{@link RoleExpansion#SUPER_ADMIN_INHERITS} gives every super-admin ROLE_DOCTOR and ROLE_NURSE
 * on every request, so {@code hasAnyRole('DOCTOR')} admits a super-admin who has never been a
 * doctor. {@link #holdsOwnRole} answers with the roles the super-admin rule did not add: the
 * caller's live assignments ({@link HospitalContext#getAssignedRoles()}) plus every token role
 * outside the inheritance list, with the doctor equivalence. For anyone else it is their
 * authorities as they are.
 *
 * <p>Static, so a {@code @PreAuthorize} reaches it with {@code T(...)} and no
 * {@code @WebMvcTest} slice needs a bean for it.
 */
public final class ClinicalActor {

    /** The administrative roles that may read imaging but never act on it. */
    public static final Set<String> ADMIN_ROLES = Set.of(
        SecurityConstants.ROLE_SUPER_ADMIN, SecurityConstants.ROLE_HOSPITAL_ADMIN, SecurityConstants.ROLE_ADMIN);

    /** The clinical roles any imaging act or full imaging read goes through. */
    public static final Set<String> IMAGING_CLINICAL_ROLES = Set.of(
        SecurityConstants.ROLE_DOCTOR, SecurityConstants.ROLE_NURSE, SecurityConstants.ROLE_MIDWIFE,
        SecurityConstants.ROLE_RADIOLOGIST);

    /**
     * QA D5020 (class of D4152, coordinator's decision 2026-11-28): the roles that read a lab result value.
     * An administrator holding none of them on their own reads which test, for whom and when, never the value.
     */
    public static final Set<String> LAB_VALUE_READER_ROLES = Set.of(
        SecurityConstants.ROLE_DOCTOR, SecurityConstants.ROLE_NURSE, SecurityConstants.ROLE_MIDWIFE,
        SecurityConstants.ROLE_SURGEON, SecurityConstants.ROLE_ANESTHESIOLOGIST, SecurityConstants.ROLE_RADIOLOGIST,
        SecurityConstants.ROLE_PHARMACIST, SecurityConstants.ROLE_LAB_TECHNICIAN, SecurityConstants.ROLE_LAB_SCIENTIST,
        SecurityConstants.ROLE_LAB_MANAGER, SecurityConstants.ROLE_LAB_DIRECTOR, SecurityConstants.ROLE_QUALITY_MANAGER);

    /**
     * QA D2120 review: the request attribute a refused clinical gate leaves for the 403 handler,
     * so the clinical sentence is used only when this gate is what refused. Its value is
     * {@link #REFUSED_ROLE} or {@link #REFUSED_IMPERSONATION}.
     */
    public static final String REFUSAL_ATTRIBUTE = ClinicalActor.class.getName() + ".refused";
    public static final String REFUSED_ROLE = "ROLE";
    public static final String REFUSED_IMPERSONATION = "IMPERSONATION";
    /** Lane K-W12: {@link #actsWithOwnRole} refused a platform administrator (a desk, money, stock or records act). */
    public static final String REFUSED_OWN_ROLE = "OWN_ROLE";
    /** Lane K-W12: {@link #actsWithOwnRole} refused a support session. */
    public static final String REFUSED_IMPERSONATION_ACT = "IMPERSONATION_ACT";

    /** R1754-03: {@link #dispensesWithOwnRole} refused an administrator who holds no pharmacy role here. */
    public static final String REFUSED_DISPENSING = "DISPENSING";

    /**
     * R1754-03: the roles a medicine leaves the pharmacy through. An administrator alone reads the queue and the
     * fills; they do not see the patient's allergies while dispensing, so they never dispense.
     */
    public static final Set<String> DISPENSING_ROLES = Set.of(
        SecurityConstants.ROLE_PHARMACIST, SecurityConstants.ROLE_PHARMACY_VERIFIER);

    /**
     * R1754-03: the roles that book the return of a medicine a patient or a customer was given: the pharmacy and
     * its stores. A hospital administrator alone keeps the movements that name no patient's fill.
     */
    public static final Set<String> PATIENT_RETURN_ROLES = Set.of(
        SecurityConstants.ROLE_PHARMACIST, SecurityConstants.ROLE_PHARMACY_VERIFIER,
        SecurityConstants.ROLE_INVENTORY_CLERK, SecurityConstants.ROLE_STORE_MANAGER);

    static final String DISPENSING_ROLE_REQUIRED_KEY = "error.access.dispensingRoleRequired";
    static final String PATIENT_RETURN_ROLE_REQUIRED_KEY = "error.access.patientReturnRoleRequired";

    /**
     * Writes the audit row of a clinical act refused during a support session; set once at start-up
     * by {@code ClinicalActorAuditRegistrar}. Null in a test without a context: nothing is written.
     */
    private static final java.util.concurrent.atomic.AtomicReference<Consumer<String>> IMPERSONATION_AUDIT =
        new java.util.concurrent.atomic.AtomicReference<>();

    private ClinicalActor() {
    }

    /** Called by the registrar bean at start-up (and by tests). */
    public static void setImpersonationAudit(Consumer<String> audit) {
        IMPERSONATION_AUDIT.set(audit);
    }

    /**
     * Whether the caller holds one of {@code roles} (bare, {@code 'DOCTOR'}, or prefixed) on their
     * own — not only because they are a super-admin.
     */
    public static boolean holdsOwnRole(Authentication authentication, String... roles) {
        // QA D2120 review: a support session acting as a clinician never acts clinically for them.
        if (ImpersonationContextHolder.isImpersonating()) {
            markRefused(REFUSED_IMPERSONATION);
            Consumer<String> audit = IMPERSONATION_AUDIT.get();
            if (audit != null) {
                audit.accept(String.join(",", roles));
            }
            return false;
        }
        if (holdsOwnRoleQuietly(authentication, roles)) {
            return true;
        }
        if (authorities(authentication).contains(SecurityConstants.ROLE_SUPER_ADMIN)) {
            markRefused(REFUSED_ROLE);
        }
        return false;
    }

    /**
     * Lane K-W12, the 2026-11-14 decision carried past the clinical record: a payment, a stock movement, a
     * record-release decision, an appointment or a registration change is made through a role the caller holds
     * where the request acts, never through the platform administrator's inherited ones. The same answer as
     * {@link #holdsOwnRole}; only the sentence of the refusal differs, since these acts are not clinical.
     */
    public static boolean actsWithOwnRole(Authentication authentication, String... roles) {
        if (ImpersonationContextHolder.isImpersonating()) {
            markRefused(REFUSED_IMPERSONATION_ACT);
            Consumer<String> audit = IMPERSONATION_AUDIT.get();
            if (audit != null) {
                audit.accept(String.join(",", roles));
            }
            return false;
        }
        if (holdsOwnRoleQuietly(authentication, roles)) {
            return true;
        }
        if (authorities(authentication).contains(SecurityConstants.ROLE_SUPER_ADMIN)) {
            markRefused(REFUSED_OWN_ROLE);
        }
        return false;
    }

    /**
     * R1754-03 (owner rule of 2026-11-14: a clinical act needs a clinical role, never an administrative one alone):
     * the gate of every write that dispenses, prepares, hands over, cancels, routes or sells a medicine. The same
     * answer as {@link #holdsOwnRole}; a refused administrator, hospital or platform, reads which role it takes.
     */
    public static boolean dispensesWithOwnRole(Authentication authentication, String... roles) {
        if (ImpersonationContextHolder.isImpersonating()) {
            return holdsOwnRole(authentication, roles);
        }
        if (holdsOwnRoleQuietly(authentication, roles)) {
            return true;
        }
        if (authorities(authentication).stream().anyMatch(ADMIN_ROLES::contains)) {
            markRefused(REFUSED_DISPENSING);
        }
        return false;
    }

    /** The dispensing services' own check, behind the gate of their endpoints: 403 without a dispensing role. */
    public static void requireDispensingRole() {
        requireOwnRole(DISPENSING_ROLES, DISPENSING_ROLE_REQUIRED_KEY);
    }

    /** 403 when the caller may not book back a medicine a patient or a customer was given. */
    public static void requirePatientReturnRole() {
        requireOwnRole(PATIENT_RETURN_ROLES, PATIENT_RETURN_ROLE_REQUIRED_KEY);
    }

    private static void requireOwnRole(Set<String> roles, String messageKey) {
        if (!holdsOwnRoleWhereTheRequestActs(SecurityContextHolder.getContext().getAuthentication(), roles)) {
            throw new ClientSafeAccessDeniedException(messageKey);
        }
    }

    /**
     * {@link #holdsOwnRole} for a service deciding what a caller may write (QA D2120 review: a
     * patient's clinical fields), with no refusal recorded: false during a support session.
     */
    public static boolean holdsOwnRoleQuietly(Authentication authentication, String... roles) {
        if (ImpersonationContextHolder.isImpersonating()) {
            return false;
        }
        // #1604 review (Rex F1): the roles held WHERE the request acts. A super-admin's token keeps every
        // role they hold anywhere; a pharmacist at A must not receive stock, take a payment or sign at B.
        Set<String> own = ownRolesWhereTheRequestActs(authentication);
        for (String role : roles) {
            if (role != null && own.contains(role.startsWith("ROLE_") ? role : "ROLE_" + role)) {
                return true;
            }
        }
        return false;
    }

    private static void markRefused(String reason) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(REFUSAL_ATTRIBUTE, reason, RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** Why the clinical gate refused this request, or null when it did not. */
    public static String refusalOf(RequestAttributes request) {
        Object reason = request == null ? null : request.getAttribute(REFUSAL_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return reason instanceof String text ? text : null;
    }

    /**
     * The current caller reads imaging as an administrator only: they hold an administrative role
     * and no clinical imaging role of their own. Such a caller sees orders and released reports of
     * the hospitals they act at, nothing in progress and nothing across hospitals.
     */
    public static boolean isAdministrativeImagingReader() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // QA D5020 review (F4): the roles held where the request acts, so a radiologist at A is an
        // administrator when acting at B, where they only administer.
        Set<String> own = ownRolesWhereTheRequestActs(authentication);
        boolean admin = authorities(authentication).stream().anyMatch(ADMIN_ROLES::contains);
        return admin && own.stream().noneMatch(IMAGING_CLINICAL_ROLES::contains);
    }

    /**
     * QA D5020 (class of D4152): the current caller reads lab results as an administrator only: they hold an
     * administrative role (hospital admin, super-admin, organisation admin) and no {@link #LAB_VALUE_READER_ROLES
     * lab-value role} of their own where the request acts. Such a caller gets every lab result without its value,
     * unit, range, flag or notes.
     *
     * <p>Review of #1481: a role a super-admin only inherits ({@link RoleExpansion#SUPER_ADMIN_INHERITS}) is not
     * their own (F1); a role held at another hospital does not count where the request acts (F4); and a support
     * session reads as an administrator whatever the target's roles, since the one acting is a super-admin (F3).
     */
    public static boolean isAdministrativeLabReader() {
        if (ImpersonationContextHolder.isImpersonating()) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean admin = authorities(authentication).stream().anyMatch(ADMIN_ROLES::contains);
        return admin && !holdsOwnRoleWhereTheRequestActs(authentication, LAB_VALUE_READER_ROLES);
    }

    /** QA D160: the laboratory roles, the only ones that see a result before its release. */
    private static final Set<String> UNRELEASED_LAB_RESULT_READERS = Set.of(
        SecurityConstants.ROLE_LAB_TECHNICIAN, SecurityConstants.ROLE_LAB_SCIENTIST, SecurityConstants.ROLE_LAB_MANAGER,
        SecurityConstants.ROLE_LAB_DIRECTOR, SecurityConstants.ROLE_QUALITY_MANAGER);

    /**
     * Whether the caller sees lab results before their release. The laboratory role must be their own where the
     * request acts (QA D5020 review, F1): one a super-admin inherits, or one the user holds but is not signed in
     * with, never opens unreleased values. Reading and signing both ask this.
     */
    public static boolean readsUnreleasedLabResults(Authentication authentication) {
        return authentication != null && holdsOwnRoleWhereTheRequestActs(authentication, UNRELEASED_LAB_RESULT_READERS);
    }

    /**
     * Whether the caller holds one of {@code roles} (prefixed) on their own where the request acts: false during a
     * support session; never through super-admin inheritance; with per-hospital roles in the context, only the
     * roles at the hospital the request is pinned to (plus those bound to no hospital).
     */
    public static boolean holdsOwnRoleWhereTheRequestActs(Authentication authentication, Set<String> roles) {
        if (ImpersonationContextHolder.isImpersonating()) {
            return false;
        }
        Set<String> own = ownRolesWhereTheRequestActs(authentication);
        return roles.stream().anyMatch(own::contains);
    }

    /**
     * Review of #1481 (F4): {@link #ownRoles} keeps every token role of a caller who is not a super-admin, so a
     * doctor at A who is hospital admin at B counted as a doctor at B. With per-hospital roles in the context the
     * roles are read where the request acts, widened by the doctor equivalence only (never the super-admin
     * inheritance); without them, {@link #ownRoles}.
     */
    static Set<String> ownRolesWhereTheRequestActs(Authentication authentication) {
        if (authorities(authentication).isEmpty()) {
            return Collections.emptySet();
        }
        HospitalContext context = HospitalContextHolder.getContext().orElse(null);
        boolean perHospital = context != null && ((context.getHospitalRoles() != null && !context.getHospitalRoles().isEmpty())
            || (context.getGlobalRoles() != null && !context.getGlobalRoles().isEmpty()));
        if (!perHospital) {
            return ownRoles(authentication);
        }
        List<String> here = rolesWhereTheRequestActs(context).stream()
            .filter(role -> !SecurityConstants.ROLE_SUPER_ADMIN.equals(role))
            .toList();
        return RoleExpansion.expand(here);
    }

    static Set<String> ownRoles(Authentication authentication) {
        List<String> authorities = authorities(authentication);
        if (authorities.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> assigned = HospitalContextHolder.getContext()
            .map(ClinicalActor::rolesWhereTheRequestActs)
            .orElse(Collections.emptySet());
        // verifiedSuperAdmin=false: reconcile then drops every role only the super-admin rule gave.
        return RoleExpansion.reconcile(authorities, false, assigned);
    }

    /**
     * QA D2120 review: the assignments that count are those at the hospital the request acts at
     * (plus any bound to no hospital): a super-admin who is a doctor at A acts as a doctor at A
     * only, never at B. A context built without per-hospital roles (an older producer, a test)
     * falls back to every live assignment.
     */
    static Set<String> rolesWhereTheRequestActs(HospitalContext context) {
        boolean perHospital = context.getHospitalRoles() != null && !context.getHospitalRoles().isEmpty();
        boolean global = context.getGlobalRoles() != null && !context.getGlobalRoles().isEmpty();
        if (!perHospital && !global) {
            return context.getAssignedRoles() == null ? Set.of() : context.getAssignedRoles();
        }
        Set<String> roles = new LinkedHashSet<>(global ? context.getGlobalRoles() : Set.of());
        java.util.UUID acting = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOf(context);
        if (acting != null && perHospital) {
            roles.addAll(context.getHospitalRoles().getOrDefault(acting, Set.of()));
        }
        return roles;
    }

    private static List<String> authorities(Authentication authentication) {
        if (authentication == null || authentication.getAuthorities() == null) {
            return List.of();
        }
        return authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .filter(Objects::nonNull)
            .toList();
    }
}
