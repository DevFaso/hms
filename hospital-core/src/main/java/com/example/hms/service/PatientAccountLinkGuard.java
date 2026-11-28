package com.example.hms.service;

import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * QA D819: the account a patient record logs in with must be a patient-only
 * account. {@code POST /patients} took any {@code userId}, so a receptionist
 * linked a new patient to her own staff account, and that staff login became
 * the patient's portal login. Admin-register already refused a staff e-mail or
 * phone (QA D24), but the raw-{@code userId} paths never asked.
 *
 * <p>Every path that writes {@code Patient.user} (the create paths and an
 * update that changes the linked account) goes through here:
 * <ul>
 *   <li>no staff record, no role assignment other than PATIENT and no global
 *       role other than PATIENT on the account;</li>
 *   <li>no other patient record already linked to the account (one person,
 *       one record: a second hospital links the existing record through
 *       {@code POST /registrations}).</li>
 * </ul>
 * Both refusals are a translated 409 on the {@code userId} field.
 */
@Component
@RequiredArgsConstructor
public class PatientAccountLinkGuard {

    static final String STAFF_ACCOUNT_KEY = "userId:patient.account.staffAccount";
    static final String ALREADY_LINKED_KEY = "userId:patient.account.alreadyLinked";
    static final String EXISTING_NOT_LINKABLE_KEY = "identifier:linkedAccount.notLinkable";
    static final String EXISTING_NOT_STAFF_KEY = "identifier:linkedAccount.notStaffAccount";
    static final String EXISTING_STAFF_HERE_KEY = "identifier:linkedAccount.staffHere";
    static final String EXISTING_ALREADY_LINKED_KEY = "identifier:linkedAccount.alreadyLinked";
    private static final String PATIENT = "PATIENT";
    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final String USER_NOT_FOUND_KEY = "user.notFound";

    private final StaffRepository staffRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final PatientRepository patientRepository;

    /**
     * The account may be linked to the patient record {@code patientId}
     * ({@code null} for a record not created yet).
     *
     * @throws ConflictException when the account is a staff account, or is
     *                           already the login of another patient record
     */
    public void requireLinkable(User user, UUID patientId) {
        if (user == null || user.getId() == null) {
            return;
        }
        if (isStaffAccount(user)) {
            throw new ConflictException(STAFF_ACCOUNT_KEY);
        }
        boolean linkedElsewhere = patientId == null
            ? patientRepository.existsByUserId(user.getId())
            : patientRepository.existsByUser_IdAndIdNot(user.getId(), patientId);
        if (linkedElsewhere) {
            throw new ConflictException(ALREADY_LINKED_KEY);
        }
    }

    /**
     * {@link #requireLinkable(User, UUID)} for a record written at {@code hospitalId}: an account
     * that holds a role at another hospital must also hold one here, active or awaiting its
     * activation (the desk's registration gives it its PATIENT role at that hospital first); an
     * account bound to no hospital yet may be linked. Any other account answers 404, exactly as
     * an unknown id does, before the 409s, so the answer says nothing about an account outside
     * the hospital (r81).
     * A {@code null} hospital asks only {@link #requireLinkable(User, UUID)}.
     */
    public void requireLinkable(User user, UUID patientId, UUID hospitalId) {
        if (user != null && user.getId() != null && hospitalId != null && belongsElsewhere(user.getId(), hospitalId)) {
            throw new ResourceNotFoundException(USER_NOT_FOUND_KEY, user.getId());
        }
        requireLinkable(user, patientId);
    }

    /**
     * QA D4806 (r82): the one exception to "a patient record logs in with a patient-only account". The desk at
     * {@code hospitalId} registers a person who already holds a staff account at another hospital, after the person
     * was identified in person and read back a code sent to that account's phone
     * ({@code ExistingAccountPatientRegistrationService}, the only caller). The account then holds a PATIENT role
     * here and its staff roles elsewhere: here it acts only as a patient, there only as staff (r81 #1392).
     * Refused, as a 409 on {@code identifier}:
     * <ul>
     *   <li>an account that is not a staff account (a patient's own account links its record through
     *       {@code POST /registrations});</li>
     *   <li>an account with a staff record or a role other than PATIENT at this hospital: nobody is a patient of the
     *       hospital where they work through this path (D819 stays whole there);</li>
     *   <li>a super-admin's account;</li>
     *   <li>an account already the login of a patient record (one person, one record).</li>
     * </ul>
     */
    public void requireLinkableExistingStaffAccount(User user, UUID hospitalId) {
        if (user == null || user.getId() == null || hospitalId == null) {
            throw new ConflictException(EXISTING_NOT_LINKABLE_KEY);
        }
        if (!isStaffAccount(user)) {
            throw new ConflictException(EXISTING_NOT_STAFF_KEY);
        }
        UUID userId = user.getId();
        boolean staffHere = staffRepository.findByUserId(userId).stream()
            .anyMatch(staff -> staff.getHospital() != null && hospitalId.equals(staff.getHospital().getId()))
            || assignmentRepository.findByUserId(userId).stream()
                .anyMatch(a -> a.getHospital() != null && hospitalId.equals(a.getHospital().getId())
                    && a.getRole() != null && !isPatientRole(a.getRole()));
        if (staffHere) {
            throw new ConflictException(EXISTING_STAFF_HERE_KEY);
        }
        boolean superAdmin = assignmentRepository.findByUserId(userId).stream()
                .anyMatch(a -> a.getRole() != null && isSuperAdminRole(a.getRole()))
            || (user.getUserRoles() != null && user.getUserRoles().stream()
                .map(UserRole::getRole).filter(Objects::nonNull).anyMatch(PatientAccountLinkGuard::isSuperAdminRole));
        if (superAdmin) {
            throw new ConflictException(EXISTING_NOT_LINKABLE_KEY);
        }
        if (patientRepository.existsByUserId(userId)) {
            throw new ConflictException(EXISTING_ALREADY_LINKED_KEY);
        }
    }

    private static boolean isSuperAdminRole(Role role) {
        String code = role.getCode() != null ? role.getCode() : role.getName();
        if (code == null) {
            return false;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return "SUPER_ADMIN".equals(normalized) || "ROLE_SUPER_ADMIN".equals(normalized);
    }

    /** The account holds a role at some hospital, and none (active or awaiting activation) at this one. */
    private boolean belongsElsewhere(UUID userId, UUID hospitalId) {
        if (assignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(userId, hospitalId)
            || assignmentRepository.existsByUserIdAndHospitalIdAndActiveFalse(userId, hospitalId)) {
            return false;
        }
        return assignmentRepository.findByUserId(userId).stream().anyMatch(a -> a.getHospital() != null);
    }

    /**
     * A staff record, a role assignment other than PATIENT (active or not),
     * or a global role other than PATIENT (a super-admin holds no assignment).
     */
    public boolean isStaffAccount(User user) {
        UUID userId = user.getId();
        if (staffRepository.existsByUserId(userId)
            || assignmentRepository.existsByUserIdAndRole_CodeNot(userId, ROLE_PATIENT)) {
            return true;
        }
        Set<UserRole> globalRoles = user.getUserRoles();
        return globalRoles != null && globalRoles.stream()
            .map(UserRole::getRole)
            .filter(Objects::nonNull)
            .anyMatch(role -> !isPatientRole(role));
    }

    private static boolean isPatientRole(Role role) {
        String code = role.getCode() != null ? role.getCode() : role.getName();
        if (code == null) {
            return false;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return PATIENT.equals(normalized) || ROLE_PATIENT.equals(normalized);
    }
}
