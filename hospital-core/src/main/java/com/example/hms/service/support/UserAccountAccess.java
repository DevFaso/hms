package com.example.hms.service.support;

import com.example.hms.config.SecurityConstants;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.RoleExpansion;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who may read, change, delete or create a user ACCOUNT through {@code /users}.
 *
 * <p>Before this existed, {@code GET/PUT/DELETE /users/{id}} and the directory
 * reads carried no guard at all: any authenticated principal, a patient's
 * mobile token included, could set another account's password, rename,
 * deactivate or delete it, and list every account; and any registrar could
 * register an account in ANY role at ANY hospital, a platform super-admin
 * included. The rules live here, in the service layer, so a future
 * controller over {@code UserService} cannot route around them.
 *
 * <p>The decisions:
 * <ul>
 *   <li><b>Administer</b> (edit another account, delete, restore): a
 *       super-admin; or a hospital admin whose target holds NO admin role
 *       (super-admin, hospital admin or admin, active or not), has every one
 *       of its hospital assignments at hospitals the caller administers, and,
 *       if it has a patient record, every registration of that record (any
 *       status) there too. "Every", not "any": a patient here who is an admin,
 *       or registered, elsewhere must not be handed to this hospital's admin,
 *       who could reset the password and sign in as them. Admins are
 *       administered by the super-admin only, so one hospital admin cannot
 *       take over a peer.</li>
 *   <li><b>Grant</b> (admin-register): a super-admin grants any role at any
 *       hospital; a hospital admin grants non-admin roles at hospitals they
 *       administer; an organisation admin ({@code ADMIN}) grants staff roles
 *       (never an admin role, never PATIENT) at any hospital of its own
 *       organisation ({@link #organisationHospitalIds}); every other registrar
 *       grants PATIENT only, at a hospital where they hold a registrar role.
 *       Nobody grants themselves a role
 *       ({@code UserRoleHospitalAssignmentServiceImpl.requireNotSelfGrant}).</li>
 *   <li><b>Self</b>: any principal may read their own account, and edit its
 *       contact fields. The credential and status fields go through their own
 *       endpoints (see {@code UserServiceImpl.updateUser}).</li>
 *   <li><b>Discard an unclaimed patient account</b>: the compensation the
 *       patient-registration form sends when the patient row fails after the
 *       account was created (see {@link #canDelete}).</li>
 *   <li><b>Directory</b> (list / search): administrators only (QA D790),
 *       meaning a caller holding an active HOSPITAL_ADMIN or ADMIN
 *       assignment, or a super-admin. Decided from the
 *       assignment table, not from token authorities: a Keycloak token also
 *       carries realm noise such as {@code ROLE_OFFLINE_ACCESS}. A super-admin
 *       sees every account; an administrator only the accounts assigned at a
 *       hospital they administer (see {@link #requireDirectoryAccess}). The
 *       chat's colleague picker is the staff-wide, minimal variant
 *       ({@link #requireColleagueDirectoryAccess}).</li>
 * </ul>
 *
 * <p>Role codes are compared after {@link RoleExpansion}, on the token's
 * authorities and on the caller's assignment codes alike, so a surgeon who is
 * admitted as DOCTOR by the annotation is a DOCTOR here too.
 *
 * <p>Each public decision builds the caller once. Callers answer a refused
 * id-based request exactly as they answer a missing one, so the refusal is not
 * an existence oracle.
 */
@Component
@RequiredArgsConstructor
public class UserAccountAccess {

    /**
     * How long after its assignments were created the registration form's
     * compensation may still discard the account. The compensation fires
     * within the same form submit; the window only bounds how stale an orphan
     * it can reach. Measured on the assignments, not the account:
     * re-registering an account a previous compensation soft-deleted restores
     * the OLD row but creates fresh assignments (the delete removed them), and
     * that retry must still be able to compensate.
     */
    static final Duration UNCLAIMED_ACCOUNT_WINDOW = Duration.ofMinutes(30);

    private static final String SUPER_ADMIN = "SUPER_ADMIN";
    private static final String HOSPITAL_ADMIN = "HOSPITAL_ADMIN";
    private static final String PATIENT = "PATIENT";
    /**
     * The organisation's administrator (platform admin rules 2026-11-20, rule 1a): registers staff
     * and creates or switches off assignments at every hospital of its own organisation, never
     * another one's. An administrative role: it reads no patient and no clinical record.
     */
    private static final String ORGANISATION_ADMIN = "ADMIN";
    /** The administrator of an external provider facility (provider plan §6.3). */
    private static final String PROVIDER_ADMIN = "PROVIDER_ADMIN";

    /**
     * QA D790: the hospital administrators who page the user directory. A provider
     * facility's administrator manages its staff through the provider pages.
     */
    private static final Set<String> DIRECTORY_ADMIN_ROLES = Set.of(HOSPITAL_ADMIN, ORGANISATION_ADMIN);

    /** Roles only a super-admin grants, and whose holders only a super-admin administers. Bare codes. */
    public static final Set<String> ADMIN_ROLES =
        Set.of(SUPER_ADMIN, HOSPITAL_ADMIN, ORGANISATION_ADMIN, PROVIDER_ADMIN);

    /** The admin-register roles, bare; the same constant feeds the annotations and SecurityConfig. */
    static final Set<String> REGISTRAR_ROLES = Arrays.stream(
            SecurityConstants.authorities(SecurityConstants.USER_REGISTRAR_AUTHORITIES))
        .map(UserAccountAccess::bare)
        .collect(Collectors.toUnmodifiableSet());

    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final StaffRepository staffRepository;
    private final RoleValidator roleValidator;

    /**
     * The caller as one decision sees them, built once per decision.
     *
     * @param activeAssignments the caller's ACTIVE assignments; empty for a
     *                          super-admin, whom no rule needs them for
     */
    private record Caller(UUID id, boolean superAdmin, Set<String> bareAuthorities,
                          List<UserRoleHospitalAssignment> activeAssignments) {

        boolean presentsAny(Set<String> bareRoles) {
            return bareAuthorities.stream().anyMatch(bareRoles::contains);
        }

        /** Hospitals where the caller actively holds one of these roles, after RoleExpansion. */
        Set<UUID> hospitalsWhereHolding(Set<String> bareRoles) {
            return activeAssignments.stream()
                .filter(a -> expandedCodes(a.getRole()).stream().anyMatch(bareRoles::contains))
                .map(UserAccountAccess::hospitalIdOf)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        }
    }

    /**
     * The caller's HMS user id, from {@link RoleValidator#getCurrentUserId()}.
     * That resolver reads the password-login principal only; a Keycloak token
     * is not identified yet (the resolver work is batch 2), so on the OIDC
     * path self-service and the directory fail closed.
     */
    public Optional<UUID> currentUserId() {
        return Optional.ofNullable(roleValidator.getCurrentUserId());
    }

    /**
     * QA D919/D920: deleted accounts are the super-admin's. Anyone else is
     * answered about a deleted account exactly as about a missing one.
     */
    public boolean callerSeesDeletedAccounts() {
        return roleValidator.isSuperAdminFromJwtClaim();
    }

    public boolean isSelf(User target) {
        return target != null && currentUserId().map(target.getId()::equals).orElse(false);
    }

    /**
     * May the caller read this account's full record? Self; a super-admin; or
     * a hospital admin of any hospital the account is assigned to, unless the
     * account is a super-admin's.
     */
    public boolean canView(User target) {
        if (target == null) {
            return false;
        }
        Caller caller = caller();
        if (caller.superAdmin() || target.getId().equals(caller.id())) {
            return true;
        }
        Set<UUID> administered = administeredHospitals(caller);
        if (administered.isEmpty()) {
            return false;
        }
        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findByUserId(target.getId());
        if (holdsAny(target, assignments, Set.of(SUPER_ADMIN))) {
            return false;
        }
        // An ACTIVE assignment here always counts. An inactive one counts
        // only while the account is active nowhere else: a pending invitation
        // or a former employee stays visible to the hospital that holds it,
        // but someone now working at hospital B is B's to read, not A's
        // through a stale row left at A (QA D190).
        boolean activeHere = assignments.stream()
            .filter(a -> Boolean.TRUE.equals(a.getActive()))
            .map(UserAccountAccess::hospitalIdOf)
            .anyMatch(administered::contains);
        if (activeHere) {
            return true;
        }
        boolean activeElsewhere = assignments.stream()
            .filter(a -> Boolean.TRUE.equals(a.getActive()))
            .map(UserAccountAccess::hospitalIdOf)
            .anyMatch(hospitalId -> hospitalId == null || !administered.contains(hospitalId));
        return !activeElsewhere
            && assignments.stream().map(UserAccountAccess::hospitalIdOf).anyMatch(administered::contains);
    }

    /**
     * The hospitals whose assignments of {@code target} the caller may read; empty when all of them. An admin reads
     * the roles held at the hospitals they administer, never those a person holds at another one.
     */
    public Optional<Set<UUID>> readableAssignmentHospitals(User target) {
        Caller caller = caller();
        if (caller.superAdmin() || (target != null && target.getId().equals(caller.id()))) {
            return Optional.empty();
        }
        return Optional.of(administeredHospitals(caller));
    }

    /**
     * QA D838: may the caller read the details of the target's staff profile
     * held at {@code hospitalId} (hospital, job title, employment type)? Self;
     * a super-admin; or an admin of THAT hospital. {@link #canView} admits a
     * hospital admin for an account active at their hospital, but the staff
     * profile can belong to another hospital, whose details are not theirs.
     */
    public boolean canViewStaffDetailsAt(User target, UUID hospitalId) {
        if (target == null) {
            return false;
        }
        Caller caller = caller();
        if (caller.superAdmin() || target.getId().equals(caller.id())) {
            return true;
        }
        return hospitalId != null && administeredHospitals(caller).contains(hospitalId);
    }

    /** May the caller edit another person's account, or restore it? */
    public boolean canAdminister(User target) {
        if (target == null) {
            return false;
        }
        Caller caller = caller();
        return caller.superAdmin()
            || administers(caller, target, assignmentRepository.findByUserId(target.getId()));
    }

    /**
     * May the caller delete this account? An administrator of it may. So may a
     * registrar discarding the unclaimed patient account its own failed
     * registration just made: patient-form creates the account, then the
     * patient row, and deletes the account when the second call fails. That
     * requires every sign that the account is that orphan:
     * <ul>
     *   <li>the caller presents a registrar role (the roles admin-register admits);</li>
     *   <li>the account is live and has never signed in;</li>
     *   <li>it holds only PATIENT roles, and every assignment is at a hospital
     *       where the caller actively holds a REGISTRAR role (the caller's own
     *       patient assignments do not count) and was created within
     *       {@link #UNCLAIMED_ACCOUNT_WINDOW};</li>
     *   <li>no patient row and no staff row points at it.</li>
     * </ul>
     * An existing identity that admin-register merely re-used fails at least
     * one of these (it has signed in, or has a patient row, or another role).
     */
    public boolean canDelete(User target) {
        if (target == null) {
            return false;
        }
        Caller caller = caller();
        if (caller.superAdmin()) {
            return true;
        }
        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findByUserId(target.getId());
        return administers(caller, target, assignments) || isUnclaimedOrphan(caller, target, assignments);
    }

    /**
     * May the caller register an account in these roles? Checked in two steps
     * over one caller: this one, on the role set alone, runs before anything
     * about the request is looked up; {@link Grant#requireAt} then checks the
     * hospital the registration resolves to.
     * <ul>
     *   <li>super-admin: any role, any hospital (or none);</li>
     *   <li>hospital admin: no admin role, at a hospital where they hold an
     *       active HOSPITAL_ADMIN assignment;</li>
     *   <li>any other registrar: PATIENT only, at a hospital where they
     *       actively hold a registrar role;</li>
     *   <li>provider admin: no admin role and never PATIENT, at a provider
     *       facility where they hold an active PROVIDER_ADMIN assignment;</li>
     *   <li>organisation admin: no admin role and never PATIENT, at a hospital
     *       of an organisation where they hold an active ADMIN assignment.</li>
     * </ul>
     *
     * @throws AccessDeniedException when no hospital could make this role set allowed
     */
    public Grant requireMayGrant(Collection<String> requestedRoles) {
        Caller caller = caller();
        if (caller.superAdmin()) {
            return new Grant(true, false, Set.of(), false, Set.of());
        }
        Set<String> roles = requestedRoles.stream()
            .filter(Objects::nonNull)
            .map(UserAccountAccess::bare)
            .collect(Collectors.toSet());
        boolean nonAdminRoles = !roles.isEmpty() && roles.stream().noneMatch(ADMIN_ROLES::contains);
        boolean patientOnly = roles.equals(Set.of(PATIENT));
        Set<UUID> adminHospitals = administeredHospitals(caller);
        Set<UUID> registrarHospitals = caller.presentsAny(REGISTRAR_ROLES)
            ? caller.hospitalsWhereHolding(REGISTRAR_ROLES)
            : Set.of();
        // A provider admin registers staff at its own facility only, like a
        // hospital admin, and never a PATIENT account: PROVIDER_ADMIN is on
        // PROVIDER_REGISTRAR_AUTHORITIES, not on the patient registrar list.
        // What may be held there is the facility guard's to say (a 400).
        boolean staffRoles = nonAdminRoles && !roles.contains(PATIENT);
        Set<UUID> providerHospitals = staffRoles ? providerAdministeredHospitals(caller) : Set.of();
        // An organisation admin registers staff across its organisation, and
        // never a patient: registering one writes a patient record, and this
        // role reads none (platform admin rules, rule 1b).
        Set<UUID> organisationHospitals = staffRoles ? organisationHospitals(caller) : Set.of();
        Set<UUID> grantHospitals = java.util.stream.Stream.of(adminHospitals, providerHospitals, organisationHospitals)
            .flatMap(Set::stream)
            .collect(Collectors.toUnmodifiableSet());
        boolean asAdmin = nonAdminRoles && !grantHospitals.isEmpty();
        boolean asRegistrar = patientOnly && !registrarHospitals.isEmpty();
        if (!asAdmin && !asRegistrar) {
            throw new AccessDeniedException("Access denied");
        }
        return new Grant(false, asAdmin, grantHospitals, asRegistrar, registrarHospitals);
    }

    /** What {@link #requireMayGrant} allowed, waiting for the hospital the registration resolves to. */
    public static final class Grant {
        private final boolean anywhere;
        private final boolean asAdmin;
        private final Set<UUID> adminHospitals;
        private final boolean asRegistrar;
        private final Set<UUID> registrarHospitals;

        /**
         * QA D1592: PATIENT at the delivering hospital only, for the baby a
         * recorded delivery registers (UserService.createNewbornPatientAccount).
         */
        public static Grant newbornPatientAt(UUID deliveringHospitalId) {
            Objects.requireNonNull(deliveringHospitalId, "deliveringHospitalId");
            return new Grant(false, false, Set.of(), true, Set.of(deliveringHospitalId));
        }

        private Grant(boolean anywhere, boolean asAdmin, Set<UUID> adminHospitals,
                      boolean asRegistrar, Set<UUID> registrarHospitals) {
            this.anywhere = anywhere;
            this.asAdmin = asAdmin;
            this.adminHospitals = adminHospitals;
            this.asRegistrar = asRegistrar;
            this.registrarHospitals = registrarHospitals;
        }

        /**
         * @return {@code hospitalId}, when the grant holds there
         * @throws AccessDeniedException otherwise; a {@code null} hospital
         *                               (a global assignment) is the super-admin's only
         */
        public UUID requireAt(UUID hospitalId) {
            boolean allowed = anywhere || (hospitalId != null
                && ((asAdmin && adminHospitals.contains(hospitalId))
                    || (asRegistrar && registrarHospitals.contains(hospitalId))));
            if (!allowed) {
                throw new AccessDeniedException("Access denied");
            }
            return hospitalId;
        }
    }

    /**
     * Which existing hospital assignments the caller may read and change
     * through {@code /assignments/{id}} and its siblings (get, update,
     * regenerate the code, resend the invitation, the registrar's confirm,
     * deactivate, delete, retire a user's rows). The same people
     * {@link #requireMayGrant} lets grant there:
     * <ul>
     *   <li>a super-admin (the verified context flag): every row, global rows
     *       included;</li>
     *   <li>a hospital admin: the rows at hospitals where they hold an ACTIVE
     *       HOSPITAL_ADMIN assignment; to change one, its role must not be an
     *       admin role, because admin roles are granted (and so administered)
     *       by the super-admin only;</li>
     *   <li>an organisation admin: the same, at every hospital of its own
     *       organisation ({@link #organisationHospitalIds});</li>
     *   <li>anyone else, a provider admin included: nothing. A provider
     *       admin's own path is {@link #providerStaffScope()}, used by the
     *       provider staff page only.</li>
     * </ul>
     * Callers answer a row outside the scope exactly as they answer a missing
     * id, so the refusal is not an existence oracle.
     */
    public AssignmentScope assignmentScope() {
        Caller caller = caller();
        if (caller.superAdmin()) {
            return AssignmentScope.SUPER_ADMIN_SCOPE;
        }
        // The organisation's hospitals are staff-only: a PATIENT row there is a
        // patient's name and contact, which this role never reads (rule 1b).
        return new AssignmentScope(false, administeredHospitals(caller), organisationHospitals(caller));
    }

    /**
     * Platform admin rules 2026-11-20, rule 1a: the hospitals of the caller's
     * own organisation(s), when the caller acts as an organisation admin: an
     * ACTIVE {@code ADMIN} assignment at a hospital, the role presented on the
     * token, and then every clinical hospital that shares that hospital's
     * organisation. Empty for anyone else, a super-admin included (whose scope
     * is everything and is decided elsewhere). Never another organisation's
     * hospital: the set is derived from the caller's own assignments, on every
     * request, and from nothing the request says.
     */
    public Set<UUID> organisationHospitalIds() {
        return organisationHospitals(caller());
    }

    /**
     * QA D4020: which EXISTING accounts the caller may name as the holder of a
     * new staff assignment, and whose name and contact a pending invitation
     * may show it. Built once per decision from the caller's own active
     * assignments, never from anything the request says (an absent or a
     * different {@code X-Hospital-Id} neither widens nor narrows it).
     *
     * <ul>
     *   <li>A super-admin: every account.</li>
     *   <li>Anyone else: the hospitals where it registers staff (those it
     *       administers, its organisation's, the provider facilities it
     *       administers), and there an account that already holds a staff
     *       (non-patient) assignment it accepted or that is live (a former
     *       employee's included). A pending invitation counts only for a
     *       person whose every row is in reach (one the caller registered). An
     *       account known only to another hospital or organisation is not.</li>
     *   <li>A hospital admin also names a patient of a hospital it
     *       administers (a PATIENT row there): its own patient, whom it
     *       already reads. Never another hospital's patient, and never
     *       through an organisation or provider scope.</li>
     * </ul>
     */
    public HolderReach holderReach() {
        Caller caller = caller();
        if (caller.superAdmin()) {
            return HolderReach.EVERYWHERE;
        }
        Set<UUID> administered = administeredHospitals(caller);
        Set<UUID> hospitals = new java.util.HashSet<>(administered);
        hospitals.addAll(organisationHospitals(caller));
        hospitals.addAll(providerAdministeredHospitals(caller));
        return new HolderReach(false, hospitals, administered);
    }

    /** What {@link #holderReach} allows. */
    public static final class HolderReach {

        static final HolderReach EVERYWHERE = new HolderReach(true, Set.of(), Set.of());

        private final boolean everywhere;
        private final Set<UUID> hospitals;
        /** The hospitals whose own patients the caller may name: those it administers as HOSPITAL_ADMIN. */
        private final Set<UUID> patientHospitals;

        HolderReach(boolean everywhere, Set<UUID> hospitals, Set<UUID> patientHospitals) {
            this.everywhere = everywhere;
            this.hospitals = Set.copyOf(hospitals);
            this.patientHospitals = Set.copyOf(patientHospitals);
        }

        public boolean everywhere() {
            return everywhere;
        }

        /** The hospitals where the caller registers staff (empty for the super-admin, who reaches everything). */
        public Set<UUID> hospitals() {
            return hospitals;
        }

        /** The hospitals whose own patients the caller may name ({@link #isOwnPatient}). */
        public Set<UUID> patientHospitals() {
            return patientHospitals;
        }

        /**
         * May the caller name this existing account as the holder of a new
         * staff assignment?
         *
         * @param holderRows every assignment the account holds, active or not
         */
        public boolean mayName(List<UserRoleHospitalAssignment> holderRows) {
            if (everywhere) {
                return true;
            }
            // A pending staff row counts only when every row of the holder is in
            // reach (a person the caller registered): a pending invitation sent to
            // someone of another hospital, accepted by nobody, establishes nothing.
            boolean allInReach = !holderRows.isEmpty() && allInReach(holderRows);
            return holderRows.stream()
                    .anyMatch(row -> isStaffRowAt(row, hospitals) && (isAccepted(row) || allInReach))
                || isOwnPatient(holderRows);
        }

        private boolean allInReach(List<UserRoleHospitalAssignment> rows) {
            return rows.stream().allMatch(row -> {
                UUID hospitalId = hospitalIdOf(row);
                return hospitalId != null && hospitals.contains(hospitalId);
            });
        }

        /** A row its holder accepted (its code confirmed, before a new one was issued too), or one that is live. */
        private static boolean isAccepted(UserRoleHospitalAssignment row) {
            return row.everVerified() || Boolean.TRUE.equals(row.getActive());
        }

        /**
         * Is this account a patient of a hospital the caller administers (a
         * PATIENT row there, active or not)? Never true for a super-admin's
         * reach: the super-admin does not make a patient staff.
         *
         * @param holderRows every assignment the account holds, active or not
         */
        public boolean isOwnPatient(List<UserRoleHospitalAssignment> holderRows) {
            return holderRows.stream().anyMatch(row -> {
                UUID hospitalId = hospitalIdOf(row);
                return hospitalId != null && patientHospitals.contains(hospitalId)
                    && PATIENT.equals(roleCode(row.getRole()));
            });
        }

        /**
         * May the caller see who holds this row (name, e-mail) and send it an
         * invitation again? A row verified now or before its present code, a patient row, or one whose holder
         * the caller could name without it ({@link #mayName} over the holder's
         * OTHER rows), or whose every row is in reach (a person the caller
         * registered). A pending staff row given to someone known only to
         * another hospital is not: its holder has not accepted anything.
         *
         * @param holderRows every assignment the row's holder holds, the row included
         */
        public boolean knowsHolderOf(UserRoleHospitalAssignment row, List<UserRoleHospitalAssignment> holderRows) {
            if (everywhere || row == null || row.everVerified()
                    || PATIENT.equals(roleCode(row.getRole()))) {
                return true;
            }
            List<UserRoleHospitalAssignment> others = holderRows.stream()
                .filter(other -> other != row && (other.getId() == null || !other.getId().equals(row.getId())))
                .toList();
            return mayName(others) || allInReach(others);
        }
    }

    /**
     * QA D4020: an account that is a patient and nothing else (a patient role
     * or record, and no staff assignment anywhere). An {@code /assignments}
     * write gives such an account a staff role only when the caller is the
     * hospital admin of a hospital where it is a patient
     * ({@link HolderReach#isOwnPatient}); never otherwise, whoever asks.
     *
     * @param holderRows every assignment the account holds, active or not
     */
    public boolean isPatientOnly(User account, List<UserRoleHospitalAssignment> holderRows) {
        if (account == null) {
            return false;
        }
        boolean staffSomewhere = holderRows.stream()
            .anyMatch(row -> !roleCode(row.getRole()).isEmpty() && !PATIENT.equals(roleCode(row.getRole())));
        if (staffSomewhere) {
            return false;
        }
        return holdsAny(account, holderRows, Set.of(PATIENT))
            || (account.getId() != null && patientRepository.existsByUserId(account.getId()));
    }

    private static boolean isStaffRowAt(UserRoleHospitalAssignment row, Set<UUID> hospitals) {
        UUID hospitalId = hospitalIdOf(row);
        return hospitalId != null && hospitals.contains(hospitalId) && !PATIENT.equals(roleCode(row.getRole()));
    }

    /**
     * The rows a provider admin may change from the provider staff page
     * ({@code /provider/staff}, provider plan AC-6), and nothing else uses
     * it: the rows at the provider facilities where they administer
     * ({@link #providerAdministeredFacilities()}), never an admin role's row.
     * Kept apart from {@link #assignmentScope()} on purpose, so no other
     * assignment mutator (update, delete, the code paths, the user retire)
     * accepts a provider admin even if a handler were reachable. A
     * super-admin gets nothing here: they use {@link #assignmentScope()}.
     */
    public AssignmentScope providerStaffScope() {
        return new AssignmentScope(false, providerAdministeredHospitals(caller()));
    }

    /**
     * What {@link #assignmentScope} allows.
     *
     * @param everywhere  the super-admin's scope: every row
     * @param hospitalIds otherwise, the hospitals the caller administers; empty means none
     */
    public record AssignmentScope(boolean everywhere, Set<UUID> hospitalIds, Set<UUID> staffOnlyHospitalIds) {

        static final AssignmentScope SUPER_ADMIN_SCOPE = new AssignmentScope(true, Set.of());

        public AssignmentScope {
            hospitalIds = Set.copyOf(hospitalIds);
            staffOnlyHospitalIds = Set.copyOf(staffOnlyHospitalIds);
        }

        /** A scope with no staff-only hospital: every row at {@code hospitalIds}. */
        public AssignmentScope(boolean everywhere, Set<UUID> hospitalIds) {
            this(everywhere, hospitalIds, Set.of());
        }

        /**
         * May the caller read this row? A global (hospital-less) row is the
         * super-admin's. At a staff-only hospital (an organisation admin's
         * reach) a PATIENT row is not covered: it would be a patient list.
         */
        public boolean covers(UserRoleHospitalAssignment assignment) {
            if (everywhere) {
                return true;
            }
            UUID hospitalId = assignment == null ? null : hospitalIdOf(assignment);
            if (hospitalId == null) {
                return false;
            }
            return hospitalIds.contains(hospitalId)
                || (staffOnlyHospitalIds.contains(hospitalId) && !PATIENT.equals(roleCode(assignment.getRole())));
        }

        /** May the caller change this row? Covered, and not an admin role's row unless a super-admin. */
        public boolean mayChange(UserRoleHospitalAssignment assignment) {
            return covers(assignment) && (everywhere || !ADMIN_ROLES.contains(roleCode(assignment.getRole())));
        }

        /**
         * Is this account out of the caller's reach altogether? A super-admin's
         * account is (any trace of the role, active or not): a hospital admin
         * retires none of its rows, not even ones at their own hospital.
         */
        public boolean shields(User target, List<UserRoleHospitalAssignment> assignments) {
            return !everywhere && target != null && holdsAny(target, assignments, Set.of(SUPER_ADMIN));
        }
    }

    /**
     * The provider facilities the caller administers: an ACTIVE PROVIDER_ADMIN
     * assignment there, and the role presented. The one rule for "is the
     * provider admin here": {@link #requireMayGrant} and {@link #providerStaffScope}
     * grant and change staff at exactly these facilities, and the provider
     * admin pages ({@code ProviderSeatResolver}) open for exactly these.
     */
    public Set<UUID> providerAdministeredFacilities() {
        return providerAdministeredHospitals(caller());
    }

    /**
     * The user directory (list and search) is the administrators' tool (QA
     * D790): before it, any staff role (a lab technician, a pharmacist, a
     * nurse, the reception) paged through every account of its hospital with
     * names, roles and active/deleted flags. Throws {@link AccessDeniedException}
     * for everyone else, other staff and patients included. Pickers that need
     * names use their own scoped endpoints ({@link #requireColleagueDirectoryAccess}
     * for the chat's colleagues).
     *
     * <ul>
     *   <li>A super-admin (the verified context flag) sees every account.</li>
     *   <li>A holder of an ACTIVE HOSPITAL_ADMIN or ADMIN assignment sees the accounts that hold an
     *       assignment, in any role and active or not, at a hospital where the
     *       caller administers. The caller's other assignments do not widen it:
     *       a hospital admin at A who is a nurse at B does not see B's staff.</li>
     * </ul>
     *
     * <p>The target's assignment counts whether active or not because every
     * admin-registered account starts with INACTIVE assignments until its
     * holder verifies the emailed code (option A, 2026-09-02): the staff
     * page's account picker must still offer the nurse the hospital admin
     * registered five minutes ago. A former employee whose assignment was
     * switched off stays visible to the hospital that employed them, which
     * already holds that account; what is closed is the cross-tenant view.
     * A global assignment (no hospital) matches no hospital, so platform
     * accounts are the super-admin's to see.
     *
     * @return the scope the directory query must apply
     */
    public DirectoryScope requireDirectoryAccess() {
        Caller caller = caller();
        if (caller.superAdmin()) {
            return DirectoryScope.ALL_ACCOUNTS;
        }
        List<UserRoleHospitalAssignment> adminAssignments = caller.activeAssignments().stream()
            .filter(a -> DIRECTORY_ADMIN_ROLES.contains(roleCode(a.getRole())))
            .toList();
        if (adminAssignments.isEmpty()) {
            throw new AccessDeniedException("Access denied");
        }
        // QA D125: only a hospital administrator reads patients' contact details
        // from the directory, and only at the hospitals they ADMINISTER. The
        // flag is one for the whole page, so it is decided per hospital here:
        // a HOSPITAL_ADMIN at A who is an ADMIN at C gets A's directory (patients
        // and contacts) and nothing of C, never C's patients through A's role.
        Set<UUID> administered = hospitalIdsOf(adminAssignments.stream()
            .filter(a -> HOSPITAL_ADMIN.equals(roleCode(a.getRole())))
            .toList());
        if (!administered.isEmpty()) {
            return new DirectoryScope(false, administered, true);
        }
        // An organisation admin's directory is its organisation's STAFF (rule 1a):
        // no patient account, no contact detail (the staff-only query, QA D430).
        Set<UUID> staffOnly = new java.util.HashSet<>(hospitalIdsOf(adminAssignments));
        staffOnly.addAll(organisationHospitals(caller));
        return new DirectoryScope(false, staffOnly, false);
    }

    /**
     * QA D790: the chat's new-conversation picker, which needs a colleague's id,
     * name and role and nothing else. Any caller holding an ACTIVE assignment
     * in a role other than PATIENT, scoped to the hospitals of those
     * assignments; never patients' contact details. Patients have their own
     * pickers (care team, appointment clinicians) and are refused here.
     */
    public DirectoryScope requireColleagueDirectoryAccess() {
        Caller caller = caller();
        if (caller.superAdmin()) {
            return new DirectoryScope(true, Set.of(), false);
        }
        List<UserRoleHospitalAssignment> staffAssignments = caller.activeAssignments().stream()
            .filter(a -> {
                String code = roleCode(a.getRole());
                return !code.isEmpty() && !PATIENT.equals(code);
            })
            .toList();
        if (staffAssignments.isEmpty()) {
            throw new AccessDeniedException("Access denied");
        }
        return new DirectoryScope(false, hospitalIdsOf(staffAssignments), false);
    }

    private static Set<UUID> hospitalIdsOf(List<UserRoleHospitalAssignment> assignments) {
        return assignments.stream()
            .map(UserAccountAccess::hospitalIdOf)
            .filter(Objects::nonNull)
            .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Which accounts a directory read may return.
     *
     * @param everyone    the super-admin's view: every account, the deleted
     *                    view included when the caller asks for it
     * @param hospitalIds otherwise, only live accounts holding an assignment
     *                    at one of these hospitals; empty means none at all
     * @param seesPatientContacts whether the e-mail and username of a non-staff
     *                    (patient) account may be returned — administrators only (QA D125)
     */
    public record DirectoryScope(boolean everyone, Set<UUID> hospitalIds, boolean seesPatientContacts) {

        static final DirectoryScope ALL_ACCOUNTS = new DirectoryScope(true, Set.of(), true);

        public DirectoryScope {
            hospitalIds = Set.copyOf(hospitalIds);
        }

        public DirectoryScope(boolean everyone, Set<UUID> hospitalIds) {
            this(everyone, hospitalIds, everyone);
        }
    }

    private Caller caller() {
        UUID id = currentUserId().orElse(null);
        boolean superAdmin = roleValidator.isSuperAdminFromJwtClaim();
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        Set<String> authorities = auth == null ? Set.of() : RoleExpansion.expand(auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(Objects::nonNull)
                .map(UserAccountAccess::prefixed)
                .toList())
            .stream()
            .map(UserAccountAccess::bare)
            .collect(Collectors.toSet());
        List<UserRoleHospitalAssignment> active = superAdmin || id == null
            ? List.of()
            : assignmentRepository.findByUser_IdAndActiveTrue(id);
        return new Caller(id, superAdmin, authorities, atTheHospitalActedAt(active));
    }

    /**
     * What the caller administers, grants and lists follows the hospital the request acts at: a
     * person of several hospitals who selected one is, for this request, a person of that hospital
     * alone. An organisation administrator's own role is kept whatever the hospital selected: its
     * reach is the organisation, by rule 1a. With no hospital selected the rows are all kept.
     */
    private static List<UserRoleHospitalAssignment> atTheHospitalActedAt(List<UserRoleHospitalAssignment> active) {
        com.example.hms.security.context.HospitalContext context =
            com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty();
        if (!com.example.hms.security.tenant.ActingScopeResolver.actsAtAnotherHospital(context)) {
            return active;
        }
        UUID acting = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOf(context);
        return active.stream()
            .filter(row -> ORGANISATION_ADMIN.equals(roleCode(row.getRole())) || acting.equals(hospitalIdOf(row)))
            .toList();
    }

    /** Hospitals where the caller holds an ACTIVE hospital-admin assignment, if they present the role at all. */
    private static Set<UUID> administeredHospitals(Caller caller) {
        if (caller.id() == null || !caller.presentsAny(Set.of(HOSPITAL_ADMIN))) {
            return Set.of();
        }
        return caller.hospitalsWhereHolding(Set.of(HOSPITAL_ADMIN));
    }

    /**
     * The hospitals an organisation admin administers staff at: the clinical
     * hospitals where they hold an ACTIVE {@code ADMIN} assignment (the role
     * itself, never one that merely implies it), and every clinical hospital of
     * the same organisation. A hospital attached to no organisation stands alone.
     */
    private Set<UUID> organisationHospitals(Caller caller) {
        if (caller.id() == null || !caller.presentsAny(Set.of(ORGANISATION_ADMIN))) {
            return Set.of();
        }
        Set<UUID> own = caller.activeAssignments().stream()
            .filter(a -> ORGANISATION_ADMIN.equals(roleCode(a.getRole())))
            .map(UserAccountAccess::hospitalIdOf)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (own.isEmpty()) {
            return Set.of();
        }
        // The query returns the caller's own hospitals too, when they are clinical:
        // an ADMIN assignment at a pharmacy or a laboratory opens nothing here.
        Set<UUID> organisation = assignmentRepository.findClinicalHospitalIdsInOrganisationsOf(own);
        return organisation == null ? Set.of() : Set.copyOf(organisation);
    }

    /** Provider facilities where the caller holds an ACTIVE PROVIDER_ADMIN assignment, if they present the role at all. */
    private static Set<UUID> providerAdministeredHospitals(Caller caller) {
        if (caller.id() == null || !caller.presentsAny(Set.of(PROVIDER_ADMIN))) {
            return Set.of();
        }
        return caller.hospitalsWhereHolding(Set.of(PROVIDER_ADMIN));
    }

    private boolean administers(Caller caller, User target, List<UserRoleHospitalAssignment> assignments) {
        Set<UUID> administered = administeredHospitals(caller);
        if (!administersByAssignments(administered, target, assignments)) {
            return false;
        }
        // A patient's footprint is also its registrations: one assignment here
        // and a registration elsewhere would let this admin reset the password
        // and read the other hospital's records as the patient.
        return registrationRepository.findHospitalIdsByPatientUserId(target.getId()).stream()
            .allMatch(hospitalId -> hospitalId != null && administered.contains(hospitalId));
    }

    /** Every assignment at a hospital the caller administers, and no admin role anywhere. */
    private static boolean administersByAssignments(Set<UUID> administered, User target,
                                                    List<UserRoleHospitalAssignment> assignments) {
        if (administered.isEmpty() || assignments.isEmpty() || holdsAny(target, assignments, ADMIN_ROLES)) {
            return false;
        }
        return assignments.stream()
            .map(UserAccountAccess::hospitalIdOf)
            .allMatch(hospitalId -> hospitalId != null && administered.contains(hospitalId));
    }

    /**
     * QA D914: of these directory rows, the accounts the caller may edit or
     * delete, decided for the whole page at once (the caller and the rows'
     * assignments are each read once). It reads assignments and admin roles
     * only: whether a patient is also registered at another hospital is not
     * the caller's to learn from a list, so such an account still shows its
     * actions and its save gets the neutral refusal.
     */
    public Set<UUID> manageableAmong(java.util.Collection<User> targets) {
        if (targets == null || targets.isEmpty()) {
            return Set.of();
        }
        Set<UUID> ids = targets.stream().map(User::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        Caller caller = caller();
        if (caller.superAdmin()) {
            return ids;
        }
        Set<UUID> administered = administeredHospitals(caller);
        if (administered.isEmpty()) {
            return Set.of();
        }
        java.util.Map<UUID, List<UserRoleHospitalAssignment>> byUser = assignmentRepository.findByUserIdIn(ids).stream()
            .filter(a -> a.getUser() != null)
            .collect(Collectors.groupingBy(a -> a.getUser().getId()));
        return targets.stream()
            .filter(t -> administersByAssignments(administered, t, byUser.getOrDefault(t.getId(), List.of())))
            .map(User::getId)
            .collect(Collectors.toSet());
    }

    private boolean isUnclaimedOrphan(Caller caller, User target, List<UserRoleHospitalAssignment> assignments) {
        if (caller.id() == null || caller.id().equals(target.getId()) || target.isDeleted()
                || !caller.presentsAny(REGISTRAR_ROLES)) {
            return false;
        }
        if (target.getLastLoginAt() != null || target.getLastOidcLoginAt() != null || assignments.isEmpty()) {
            return false;
        }
        boolean onlyPatientGlobalRoles = target.getUserRoles().stream()
            .map(UserRole::getRole)
            .allMatch(role -> PATIENT.equals(roleCode(role)));
        if (!onlyPatientGlobalRoles) {
            return false;
        }
        Set<UUID> registrarHospitals = caller.hospitalsWhereHolding(REGISTRAR_ROLES);
        LocalDateTime windowStart = LocalDateTime.now().minus(UNCLAIMED_ACCOUNT_WINDOW);
        boolean freshPatientAssignmentsHere = assignments.stream().allMatch(a ->
            PATIENT.equals(roleCode(a.getRole()))
                && hospitalIdOf(a) != null
                && registrarHospitals.contains(hospitalIdOf(a))
                && isRecent(a, windowStart));
        return freshPatientAssignmentsHere
            && !patientRepository.existsByUserId(target.getId())
            && !staffRepository.existsByUserId(target.getId());
    }

    /**
     * Does the target hold an admin role ({@link #ADMIN_ROLES}: SUPER_ADMIN,
     * HOSPITAL_ADMIN, ADMIN, PROVIDER_ADMIN) anywhere, active or not, by
     * assignment or by global role? Such an account is administered by the
     * super-admin only: a hospital or provider admin never changes it.
     *
     * @param assignments every assignment the target holds, active or not
     */
    public static boolean holdsAdminRole(User target, List<UserRoleHospitalAssignment> assignments) {
        return target != null && holdsAny(target, assignments, ADMIN_ROLES);
    }

    /** Any trace of these roles on the target, active or not, global role or assignment. */
    private static boolean holdsAny(User target, List<UserRoleHospitalAssignment> assignments, Set<String> bareRoles) {
        boolean viaAssignment = assignments.stream()
            .anyMatch(a -> bareRoles.contains(roleCode(a.getRole())));
        boolean viaGlobalRole = target.getUserRoles() != null && target.getUserRoles().stream()
            .anyMatch(ur -> bareRoles.contains(roleCode(ur.getRole())));
        return viaAssignment || viaGlobalRole;
    }

    private static boolean isRecent(UserRoleHospitalAssignment assignment, LocalDateTime windowStart) {
        LocalDateTime created = assignment.getCreatedAt() != null
            ? assignment.getCreatedAt()
            : assignment.getAssignedAt();
        return created != null && !created.isBefore(windowStart);
    }

    private static UUID hospitalIdOf(UserRoleHospitalAssignment assignment) {
        return assignment.getHospital() == null ? null : assignment.getHospital().getId();
    }

    /**
     * A role and what {@link RoleExpansion} implies by it, bare (a surgeon is
     * also a DOCTOR): for decisions about what the role may do. The one
     * normalisation every role decision here and in the provider services uses.
     */
    public static Set<String> expandedCodes(Role role) {
        String code = roleCode(role);
        if (code.isEmpty()) {
            return Set.of();
        }
        return RoleExpansion.expand(List.of(prefixed(code))).stream()
            .map(UserAccountAccess::bare)
            .collect(Collectors.toSet());
    }

    /**
     * The role's code (else its name) without its {@code ROLE_} prefix,
     * upper-case; "" when unknown. For decisions about WHICH role a row holds
     * (PATIENT, PROVIDER_ADMIN, an admin role); {@link #expandedCodes} for
     * what it may do.
     */
    public static String roleCode(Role role) {
        if (role == null) {
            return "";
        }
        String raw = role.getCode() != null ? role.getCode() : role.getName();
        return raw == null ? "" : bare(raw);
    }

    private static String bare(String role) {
        String upper = role.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper.substring("ROLE_".length()) : upper;
    }

    private static String prefixed(String role) {
        String upper = role.trim().toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_") ? upper : "ROLE_" + upper;
    }
}
