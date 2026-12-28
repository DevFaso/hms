package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;

import java.util.Objects;

/**
 * QA r111 P3-01/P3-02: a deactivated staff member could still be booked, put on a template, given a shift or named
 * on a referral, because each write resolved the staff member by id and checked only the hospital.
 *
 * <p>The one check every write that NAMES a practitioner goes through: an appointment, a weekly template, a shift,
 * an on-call slot, a referral, an admission, an order, a care-team assignment. It runs after the write's own
 * tenant check, so a caller who cannot see the staff member keeps the same 404. Which entry points call it, and
 * which name a practitioner without assigning work (who did what, recorded after the fact), is listed in
 * {@code ActivePractitionerGuardCoverageTest}, which fails until a new entry point is classified.
 *
 * <p>An update calls {@link #requireIfChanged}: work already assigned to someone who has since left stays editable
 * (it can be cancelled or handed over), and only naming them again for new work is refused.
 */
public final class ActivePractitionerGuard {

    public static final String INACTIVE_KEY = "practitioner.inactive";

    private ActivePractitionerGuard() {
    }

    /** Active for new work: the staff row and its hospital assignment are both active. */
    public static boolean isActive(Staff staff) {
        if (staff == null || !staff.isActive()) {
            return false;
        }
        if (staff.getUser() != null && (!staff.getUser().isActive() || staff.getUser().isDeleted())) {
            return false;
        }
        UserRoleHospitalAssignment assignment = staff.getAssignment();
        return assignment == null || !Boolean.FALSE.equals(assignment.getActive());
    }

    /**
     * Review of #1734: active for new work AT this hospital. A staff record moved to another hospital keeps its id
     * and stays active there; the slots and templates it left behind at the old one take no booking.
     */
    public static boolean servesAt(Staff staff, com.example.hms.model.Hospital hospital) {
        return isActive(staff) && hospital != null && hospital.getId() != null && staff.getHospital() != null
            && hospital.getId().equals(staff.getHospital().getId());
    }

    /**
     * Review of #1923: still the person to tell about a record of {@code hospital}. Active for new work, and the
     * staff record has not moved to another hospital since: a record that moved keeps its id and stays active
     * there, and what it left behind is not sent after it. A record or a hospital not known here says nothing
     * about a move.
     */
    public static boolean stillAt(Staff staff, com.example.hms.model.Hospital hospital) {
        return stillAt(staff, hospital == null ? null : hospital.getId());
    }

    /** {@link #stillAt(Staff, com.example.hms.model.Hospital)}, for a record that holds its hospital as an id. */
    public static boolean stillAt(Staff staff, java.util.UUID hospitalId) {
        if (!isActive(staff)) {
            return false;
        }
        if (hospitalId == null || staff.getHospital() == null || staff.getHospital().getId() == null) {
            return true;
        }
        return hospitalId.equals(staff.getHospital().getId());
    }

    /** {@link #require}, and the practitioner must belong to {@code hospital} (review of #1734). */
    public static Staff requireAt(Staff staff, com.example.hms.model.Hospital hospital, String field) {
        if (staff != null && !servesAt(staff, hospital)) {
            throw new FieldBusinessException(field, INACTIVE_KEY, displayName(staff));
        }
        return staff;
    }

    /**
     * Refuses new work for a practitioner who is not active.
     *
     * @param field the request field that named them, so the form shows the message beside it
     */
    public static Staff require(Staff staff, String field) {
        if (staff != null && !isActive(staff)) {
            throw new FieldBusinessException(field, INACTIVE_KEY, displayName(staff));
        }
        return staff;
    }

    /**
     * Review of #1732: {@link #require}, then the same rule again under the staff row's write lock, read fresh
     * from the database. Deactivation takes the same lock before it hands the work over, so a booking either
     * commits first (and its visit is then flagged « à réaffecter » with the others) or waits and is refused.
     * The lock lasts to the end of the caller's transaction.
     *
     * <p>Review of #1739: the practitioner must also belong to {@code hospitalId}, the hospital the work is done
     * at, both on the copy already loaded and as the database has the row once the lock is held. A move to another
     * hospital that committed while this waited for the lock is seen, and the work is refused at the old hospital.
     * There is no lock without a hospital: a null {@code hospitalId} is refused like a practitioner from elsewhere.
     */
    public static Staff requireUnderLock(com.example.hms.repository.StaffRepository staffRepository, Staff staff,
                                         java.util.UUID hospitalId, String field) {
        require(staff, field);
        if (staff == null) {
            return null;
        }
        if (hospitalId == null || staff.getHospital() == null
                || !hospitalId.equals(staff.getHospital().getId())) {
            throw new FieldBusinessException(field, INACTIVE_KEY, displayName(staff));
        }
        if (staff.getId() != null && !servesNowUnderLock(staffRepository, staff.getId(), hospitalId)) {
            throw new FieldBusinessException(field, INACTIVE_KEY, displayName(staff));
        }
        return staff;
    }

    /**
     * Review of #1739: takes the staff row's write lock (the one deactivation and a move to another hospital take),
     * then answers from the database as it is now: active for new work, and at {@code hospitalId}. For a path whose
     * refusal is not {@link #INACTIVE_KEY} (an unknown user answers 404 there); every other path calls
     * {@link #requireUnderLock}. The lock lasts to the end of the caller's transaction.
     */
    public static boolean servesNowUnderLock(com.example.hms.repository.StaffRepository staffRepository,
                                             java.util.UUID staffId, java.util.UUID hospitalId) {
        if (staffId == null || hospitalId == null) {
            return false;
        }
        staffRepository.lockAllOfSamePerson(staffId);
        staffRepository.findLockedById(staffId);
        return staffRepository.isActivePractitionerNow(staffId)
            && staffRepository.belongsToHospitalNow(staffId, hospitalId);
    }

    /**
     * {@link #requireIfChanged} under the staff row's lock: when an edit moves work to another practitioner, that
     * practitioner is checked again as the database has them now, at {@code hospitalId} (review of #1732, round 7;
     * review of #1739).
     */
    public static Staff requireIfChangedUnderLock(com.example.hms.repository.StaffRepository staffRepository,
                                                  Staff previous, Staff next, java.util.UUID hospitalId,
                                                  String field) {
        if (next != null && (previous == null || !Objects.equals(previous.getId(), next.getId()))) {
            requireUnderLock(staffRepository, next, hospitalId, field);
        }
        return next;
    }

    /** On an update: refuses only when the practitioner is new on this record. */
    public static Staff requireIfChanged(Staff previous, Staff next, String field) {
        if (next != null && (previous == null || !Objects.equals(previous.getId(), next.getId()))) {
            require(next, field);
        }
        return next;
    }

    /** The practitioner's name for a message: never an id or an e-mail. */
    public static String displayName(Staff staff) {
        String name = staff.getFullName();
        if (name == null || name.isBlank()) {
            name = staff.getName();
        }
        return name == null || name.isBlank() ? "—" : name;
    }
}
