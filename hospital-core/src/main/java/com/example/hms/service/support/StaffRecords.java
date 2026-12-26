package com.example.hms.service.support;

import com.example.hms.model.Staff;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.tenant.ActingScopeResolver;

import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which staff record of a person a request means (review of #1772).
 *
 * <p>A person has one staff record per hospital they work at (V743): their department, title, prescriptions and
 * visits there are that record's. A lookup by account alone answered whichever record came first, so someone
 * working at two hospitals acted at one through the record of the other. Every lookup says at which hospital.
 *
 * <p>Someone with a role at a hospital but no record there yet (one record was all an account could have before
 * V743) keeps the answer they had: their oldest record. A write that needs a record of the hospital still refuses it.
 *
 * <p>{@code StaffRecordPerHospitalGuardTest} fails when other code picks a person's record by account alone.
 */
public final class StaffRecords {

    private static final Comparator<Staff> OLDEST_FIRST = Comparator.comparing(Staff::getCreatedAt,
        Comparator.nullsLast(Comparator.naturalOrder()));

    private StaffRecords() {
    }

    /** The person's record at {@code hospitalId}, else their oldest; {@code null} names no hospital. */
    public static Optional<Staff> at(StaffRepository records, UUID userId, UUID hospitalId) {
        if (userId == null) {
            return Optional.empty();
        }
        Optional<Staff> here = hospitalId == null ? Optional.empty()
            : records.findByUserIdAndHospitalId(userId, hospitalId);
        return here.isPresent() ? here : records.findFirstByUserIdOrderByCreatedAtAsc(userId);
    }

    /** {@link #at} the hospital the request acts at. */
    public static Optional<Staff> acting(StaffRepository records, UUID userId) {
        return at(records, userId, ActingScopeResolver.pinnedHospitalIdOrNull());
    }

    /**
     * The person's record at the hospital the request acts at, and no other: for what is the record's own (their
     * department, their title). Their patients and their work are read by {@link #work}. With no hospital named, their
     * oldest.
     */
    public static Optional<Staff> here(StaffRepository records, UUID userId) {
        UUID hospitalId = ActingScopeResolver.pinnedHospitalIdOrNull();
        return userId == null || hospitalId == null ? at(records, userId, null)
            : records.findByUserIdAndHospitalId(userId, hospitalId);
    }

    /**
     * A person's work at one hospital, as a query names it: {@code staffId} is any record of theirs and says WHO,
     * {@code hospitalId} says where.
     */
    public record Work(UUID staffId, UUID hospitalId) { }

    /**
     * The work of the person at the hospital the request acts at, whether or not they have a record there now: it may
     * have moved to another hospital, and what they did here still waits on them. With no hospital named, at their
     * oldest record's. Empty for somebody with no record at all.
     */
    public static Optional<Work> work(StaffRepository records, UUID userId) {
        UUID pinned = ActingScopeResolver.pinnedHospitalIdOrNull();
        return at(records, userId, pinned).map(staff -> new Work(staff.getId(), pinned != null || staff.getHospital() == null
            ? pinned : staff.getHospital().getId()));
    }

    /**
     * Whether {@code staffId}, an id a request names, is a record of the same account as {@code author}: theirs may be
     * of another hospital now. Anybody else's, like an unknown one, is not; the record itself is not read.
     */
    public static boolean isTheirs(StaffRepository records, Staff author, UUID staffId) {
        return staffId != null && author != null && author.getUser() != null && author.getUser().getId() != null
            && records.existsByIdAndUser_Id(staffId, author.getUser().getId());
    }

    /** {@code hospitalId}, or for a super-admin reading every hospital ({@code null}) the record's own. */
    public static UUID hospitalOr(StaffRepository records, UUID hospitalId, UUID staffId) {
        return hospitalId != null || staffId == null ? hospitalId : records.findHospitalIdNow(staffId).orElse(null);
    }

    /** Of one person's records, the one at {@code hospitalId}, else the oldest. */
    public static Optional<Staff> pick(Collection<Staff> records, UUID hospitalId) {
        if (records == null) {
            return Optional.empty();
        }
        return records.stream().filter(Objects::nonNull)
            .filter(staff -> hospitalId != null && staff.getHospital() != null
                && hospitalId.equals(staff.getHospital().getId()))
            .min(OLDEST_FIRST)
            .or(() -> records.stream().filter(Objects::nonNull).min(OLDEST_FIRST));
    }
}
