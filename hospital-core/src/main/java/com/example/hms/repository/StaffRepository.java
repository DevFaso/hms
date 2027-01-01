package com.example.hms.repository;

import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.index.UserSearchIndex;
import com.example.hms.utility.PatientMatchKeys;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface StaffRepository extends JpaRepository<Staff, UUID> {

    /**
     * Review of #1788: a query for one clinician's work names their staff record ({@code :staffId}) and matches the
     * PERSON, at the hospital given: never at the record's own, which another request may be moving. A person has a
     * record per hospital, and a record can move to another one: matched by
     * record, their work at the former hospital shows at the new one, and stays unanswered where it was done.
     * {@code StaffKeyedReadsGuardTest} fails on a new query that matches the record.
     */
    String PERSON = " = (SELECT own.user.id FROM Staff own WHERE own.id = :staffId)";


    /**
     * Where a staff record belongs and whose it is: one row of
     * {@code [hospital id, user id]}, none for an unknown id. Ids only, so a
     * caller can measure a staff id against its own hospital without loading
     * the record.
     */
    @org.springframework.data.jpa.repository.Query(
        "select h.id, u.id from Staff s join s.hospital h left join s.user u where s.id = :staffId")
    java.util.List<Object[]> findHospitalIdAndUserIdById(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId);

    /**
     * QA D282: the staff row with a write lock held to the end of the
     * transaction, so two shift submissions for the same person run one after
     * the other and the second one's overlap check sees the first one's shift.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Staff s WHERE s.id = :id")
    Optional<Staff> findLockedById(@Param("id") UUID id);

    /**
     * Review of #1788: every staff record of the person of {@code id}, locked in id order: two hospitals booking the
     * same person at once wait for each other.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Staff s WHERE s.user.id = (SELECT own.user.id FROM Staff own WHERE own.id = :id) ORDER BY s.id")
    List<Staff> lockAllOfSamePerson(@Param("id") UUID id);

    /**
     * The same for several people at once, all in one id order. A transaction that goes on to
     * {@link #lockAllOfSamePerson} takes these first: holding one record alone, it would wait for another that a
     * booking of the same person holds while waiting for this one.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Staff s WHERE s.user.id IN (SELECT own.user.id FROM Staff own WHERE own.id IN :ids) ORDER BY s.id")
    List<Staff> lockAllOfSamePeople(@Param("ids") Collection<UUID> ids);

    /**
     * QA r112 R112-02: staff rows no longer active for new work (the rule of {@link #isActivePractitionerNow},
     * negated) that still have work at their own hospital a deactivation hands over: a free slot, an active weekly
     * template, a scheduled shift, or an open visit not yet flagged « à réaffecter ». Staff switched off before
     * #1732, or by any path that skipped the hand-over, are found here. {@code sinceDate}/{@code since} reach back
     * a day so no hospital's clock is ahead of the cut; the hand-over itself keeps to that hospital's clock, so a
     * row listed here whose work turns out to be past changes nothing. In id order, the lock order.
     */
    @Query("SELECT s.id FROM Staff s LEFT JOIN s.user u LEFT JOIN s.assignment asg"
        + " WHERE (s.active = false OR (u IS NOT NULL AND (u.isActive = false OR u.isDeleted = true))"
        + " OR (asg IS NOT NULL AND asg.active = false))"
        + " AND (EXISTS (SELECT 1 FROM AppointmentSlot sl WHERE sl.staff.id = s.id AND sl.hospital.id = s.hospital.id"
        + " AND sl.startAt > :since AND sl.status IN :free)"
        + " OR EXISTS (SELECT 1 FROM SessionTemplate t WHERE t.staff.id = s.id AND t.hospital.id = s.hospital.id"
        + " AND t.active = true)"
        + " OR EXISTS (SELECT 1 FROM StaffShift sh WHERE sh.staff.id = s.id AND sh.hospital.id = s.hospital.id"
        + " AND sh.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED AND sh.shiftDate >= :sinceDate)"
        + " OR EXISTS (SELECT 1 FROM Appointment a WHERE a.staff.id = s.id AND a.hospital.id = s.hospital.id"
        + " AND a.needsReassignment = false AND a.status IN :open AND a.appointmentDate >= :sinceDate))"
        + " ORDER BY s.id")
    java.util.List<UUID> findNoLongerActiveWithWorkLeft(
        @Param("since") java.time.LocalDateTime since, @Param("sinceDate") java.time.LocalDate sinceDate,
        @Param("free") java.util.Collection<com.example.hms.enums.SlotStatus> free,
        @Param("open") java.util.Collection<com.example.hms.enums.AppointmentStatus> open);

    /**
     * Review of #1732: is this staff member active for new work, read from the database now (never from a copy
     * already loaded in this transaction)? The same rule as {@code ActivePractitionerGuard.isActive}: the record
     * on, its account on and not deleted, its assignment not switched off. Asked under {@link #findLockedById},
     * it sees a deactivation that committed while the caller waited for the lock.
     */
    @Query("SELECT COUNT(s) > 0 FROM Staff s LEFT JOIN s.user u LEFT JOIN s.assignment a WHERE s.id = :id"
        + " AND s.active = true AND (u IS NULL OR (u.isActive = true AND u.isDeleted = false))"
        + " AND (a IS NULL OR a.active IS NULL OR a.active = true)")
    boolean isActivePractitionerNow(@Param("id") UUID id);

    /**
     * Review of #1739 (Rex): does this staff row belong to this hospital, read from the database now (never from a
     * copy already loaded in this transaction)? Asked under {@link #findLockedById}, it sees a move to another
     * hospital that committed while the caller waited for the lock.
     */
    @Query("SELECT COUNT(s) > 0 FROM Staff s WHERE s.id = :id AND s.hospital.id = :hospitalId")
    boolean belongsToHospitalNow(@Param("id") UUID id, @Param("hospitalId") UUID hospitalId);

    /**
     * Review of #1734: the hospital this staff row belongs to, read from the database now (never from a copy already
     * loaded in this transaction). Asked under {@link #findLockedById}, it sees a move that committed while the
     * caller waited for the lock.
     */
    @Query("SELECT s.hospital.id FROM Staff s WHERE s.id = :id")
    Optional<UUID> findHospitalIdNow(@Param("id") UUID id);

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    @Query("SELECT s FROM Staff s WHERE s.user.isDeleted = false")
    List<Staff> findAllExcludingDeletedUsers();

    @Query("SELECT s FROM Staff s WHERE s.user.username = :identifier OR s.licenseNumber = :identifier OR s.assignment.role.code = :identifier")
    List<Staff> findAllByUsernameOrLicenseOrRoleCode(@Param("identifier") String identifier);

    /**
     * The person this names, by their record at {@code hospitalId}, else their oldest. A role code several people
     * hold names nobody in particular, and is refused as before.
     */
    default Optional<Staff> findByUsernameOrLicenseOrRoleCode(String identifier, UUID hospitalId) {
        List<Staff> found = findAllByUsernameOrLicenseOrRoleCode(identifier);
        long people = found.stream().map(Staff::getUser).map(User::getId).distinct().count();
        if (people > 1) {
            throw new org.springframework.dao.IncorrectResultSizeDataAccessException(1, found.size());
        }
        return com.example.hms.service.support.StaffRecords.pick(found, hospitalId);
    }

    @Query("SELECT s FROM Staff s JOIN s.user u WHERE " + UserRepository.EMAIL_IS + " AND u.isDeleted = false")
    List<Staff> findByUserEmailEntry(@Param("email") String email,
                                     @Param("emailEntries") Collection<String> emailEntries,
                                     @Param("indexed") boolean indexed);

    /** Staff by the account's e-mail address (excludes deleted users); see {@link UserRepository#EMAIL_IS}. */
    default List<Staff> findByUserEmail(String email) {
        return findByUserEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }

    @Query("SELECT s FROM Staff s JOIN s.user u WHERE " + UserRepository.PHONE_IS + " AND u.isDeleted = false")
    List<Staff> findByUserPhoneEntry(@Param("phone") String phone,
                                     @Param("phoneEntries") Collection<String> phoneEntries,
                                     @Param("indexed") boolean indexed);

    /** Staff by the account's phone number (excludes deleted users); see {@link UserRepository#PHONE_IS}. */
    default List<Staff> findByUserPhoneNumber(String phone) {
        return findByUserPhoneEntry(phone, UserSearchIndex.phoneEntries(phone), UserSearchIndex.indexed());
    }


    List<Staff> findByUserId(UUID userId);

    /** Is any staff row linked to this account? Answered without loading (and decrypting) a Staff row. */
    boolean existsByUserId(UUID userId);

    Optional<Staff> findByIdAndActiveTrue(UUID id);
    boolean existsByIdAndActiveTrue(UUID id);

    boolean existsByIdAndHospital_IdAndActiveTrue(UUID id, UUID hospitalId);

    /** Review of #1732, round 12: is this staff member of this hospital (active or not)? Asked before locking them. */
    boolean existsByIdAndHospital_Id(UUID id, UUID hospitalId);

    /** Whether the record is this account's own, at whatever hospital it is now; ask {@code StaffRecords.isTheirs}. */
    boolean existsByIdAndUser_Id(UUID id, UUID userId);

    /** QA D4282: an active staff row, only when it belongs to {@code hospitalId}. */
    Optional<Staff> findByIdAndHospital_IdAndActiveTrue(UUID id, UUID hospitalId);

    boolean existsByLicenseNumberAndUserId(String licenseNumber, UUID userId);
    /** Does somebody else hold this licence number? The same person's record at another hospital is no duplicate. */
    boolean existsByLicenseNumberAndUserIdNot(String licenseNumber, UUID userId);

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    @Query("SELECT s FROM Staff s WHERE s.hospital.id = :hospitalId AND s.user.isDeleted = false")
    Page<Staff> findByHospitalIdExcludingDeletedUsers(@Param("hospitalId") UUID hospitalId, Pageable pageable);

    /**
     * The role this staff record stands for is current: its assignment has not been switched off. The same rule as
     * {@code ActivePractitionerGuard.isActive} and the staff list's « inactive », so a list of people to give new
     * work to offers exactly the people the write accepts. {@code CurrentRoleRecipientQueryGuardTest} keeps it on
     * every query here that reads active staff.
     */
    String ROLE_NOT_ENDED_JPQL = " AND s.assignment.active = true ";

    /**
     * The account ({@code u}) holds {@code :roleCode} at the staff record's hospital now, by an assignment that is
     * switched on: the one the staff record is linked to or another one there. A role that was ended reaches
     * nobody, and a role held beside the one the staff record was created under still counts.
     */
    String HOLDS_ROLE_NOW_JPQL = " AND EXISTS (SELECT 1 FROM UserRoleHospitalAssignment held"
        + " WHERE held.user.id = u.id AND held.hospital.id = s.hospital.id AND held.active = true"
        + " AND UPPER(held.role.code) = UPPER(CAST(:roleCode AS string))) ";

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    // active staff = an active row of an activated, undeleted account (D221) whose role here was not ended
    @Query("SELECT s FROM Staff s WHERE s.hospital.id = :hospitalId AND s.active = true AND s.user.isActive = true"
        + " AND s.user.isDeleted = false" + ROLE_NOT_ENDED_JPQL)
    Page<Staff> findByHospitalIdAndActiveTrueExcludingDeletedUsers(@Param("hospitalId") UUID hospitalId, Pageable pageable);

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    @Query("SELECT s FROM Staff s WHERE s.hospital.id IN :hospitalIds AND s.user.isDeleted = false")
    List<Staff> findByHospitalIdInExcludingDeletedUsers(@Param("hospitalIds") Collection<UUID> hospitalIds);

    Optional<Staff> findByUserIdAndHospitalId(UUID userId, UUID hospitalId);

    /**
     * QA D3301 (r70): the staff of the departments one person heads at one hospital, with their accounts: the
     * prescribers a designated cover may answer for ({@code RenewalAlertRouting} decides which).
     */
    @EntityGraph(attributePaths = {"user", "user.patientProfile", "department",
        "department.headOfDepartment"})
    @Query("""
        SELECT s FROM Staff s
        WHERE s.hospital.id = :hospitalId AND s.department.headOfDepartment.id = :headStaffId
        """)
    List<Staff> findInDepartmentsHeadedBy(@Param("headStaffId") UUID headStaffId, @Param("hospitalId") UUID hospitalId);

    Optional<Staff> findFirstByUserIdOrderByCreatedAtAsc(UUID userId);

    boolean existsByAssignment_Id(UUID assignmentId);

    /** QA D907: the staff records an assignment stands for. */
    List<Staff> findByAssignment_Id(UUID assignmentId);

    /** The one person holding this licence: their records at several hospitals carry the same number. */
    @Query("select distinct s.user.id from Staff s where lower(s.licenseNumber) = lower(CAST(:license AS string))")
    Optional<UUID> findUserIdByLicense(@Param("license") String license);

    /**
     * Usernames of active staff holding a role at a hospital.
     *
     * <p>Added for critical-value escalation (P0 #5), which has to reach
     * somebody OTHER than the ordering provider once that provider has failed to
     * respond — the previous escalation re-notified the same person and then
     * went silent.
     *
     * <p>The role must be current at the hospital ({@link #HOLDS_ROLE_NOW_JPQL}): a role that was ended there
     * reaches nobody.
     */
    @Query("""
        SELECT DISTINCT u.username FROM Staff s
        JOIN s.user u
        WHERE s.hospital.id = :hospitalId
          AND s.active = true
          AND u.isDeleted = false
          AND u.isActive = true
    """ + HOLDS_ROLE_NOW_JPQL)
    List<String> findActiveUsernamesByHospitalAndRole(@Param("hospitalId") UUID hospitalId,
                                                      @Param("roleCode") String roleCode);

    @Query("""
        SELECT DISTINCT u.username FROM Staff s
        JOIN s.user u
        JOIN s.assignment a
        WHERE s.hospital.id = :hospitalId AND a.hospital.id = :hospitalId
          AND u.id = :authorId AND a.user.id = :authorId
          AND s.active = true AND a.active = true AND u.isActive = true AND u.isDeleted = false
    """)
    java.util.Optional<String> findActiveResultAuthor(@Param("hospitalId") UUID hospitalId,
                                                      @Param("authorId") UUID authorId);

    /**
     * QA D3862: the same, within one department of the hospital: the care team of a patient's ward, who an urgent
     * early-warning alert of that patient reaches before anybody else at the hospital.
     */
    @Query("""
        SELECT DISTINCT u.username FROM Staff s
        JOIN s.user u
        WHERE s.hospital.id = :hospitalId
          AND s.department.id = :departmentId
          AND s.active = true
          AND u.isDeleted = false
          AND u.isActive = true
    """ + HOLDS_ROLE_NOW_JPQL)
    List<String> findActiveUsernamesByHospitalDepartmentAndRole(@Param("hospitalId") UUID hospitalId,
                                                                @Param("departmentId") UUID departmentId,
                                                                @Param("roleCode") String roleCode);

    /*
     * A row that is not indexed (every row while no index key is configured) is matched in the query, on
     * its name, its account's name, username and e-mail address. An indexed row's name and address may be
     * encrypted, so the query returns every indexed row of the hospital and role and
     * findActiveByHospitalAndRoleAndIdentifier matches them on the values it has read: the same
     * comparison, on a set one hospital's staff bounds.
     */
    @Query("""
        SELECT s FROM Staff s
        JOIN FETCH s.user u
        JOIN FETCH s.assignment a
        JOIN FETCH a.role r
        WHERE s.hospital.id = :hospitalId
          AND s.active = true
          AND a.active = true
          AND u.isDeleted = false
          AND (:roleCode IS NULL OR UPPER(r.code) = UPPER(CAST(:roleCode AS string)))
          AND (
                (:indexed = true AND u.searchIndexKeyId IS NOT NULL)
             OR LOWER(COALESCE(s.name, '')) = LOWER(CAST(:identifier AS string))
             OR LOWER(CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))) = LOWER(CAST(:identifier AS string))
             OR LOWER(u.username) = LOWER(CAST(:identifier AS string))
             OR LOWER(COALESCE(u.email, '')) = LOWER(CAST(:identifier AS string))
          )
    """)
    List<Staff> findActiveByHospitalAndRoleAndIdentifierCandidates(@Param("hospitalId") UUID hospitalId,
                                                                   @Param("roleCode") String roleCode,
                                                                   @Param("identifier") String identifier,
                                                                   @Param("indexed") boolean indexed);

    /**
     * The active staff of a hospital (and role) whose name, account name, username or e-mail address is
     * {@code identifier}, case aside.
     */
    default List<Staff> findActiveByHospitalAndRoleAndIdentifier(UUID hospitalId, String roleCode, String identifier) {
        boolean indexed = UserSearchIndex.indexed();
        List<Staff> candidates =
            findActiveByHospitalAndRoleAndIdentifierCandidates(hospitalId, roleCode, identifier, indexed);
        if (!indexed) {
            return candidates;
        }
        List<Staff> matches = new ArrayList<>();
        for (Staff staff : candidates) {
            User user = staff.getUser();
            if (user == null || user.getSearchIndexKeyId() == null || namedBy(staff, user, identifier)) {
                matches.add(staff);
            }
        }
        return matches;
    }

    private static boolean namedBy(Staff staff, User user, String identifier) {
        String accountName = (user.getFirstName() == null ? "" : user.getFirstName()) + " "
            + (user.getLastName() == null ? "" : user.getLastName());
        return identifier != null && (identifier.equalsIgnoreCase(staff.getName() == null ? "" : staff.getName())
            || identifier.equalsIgnoreCase(accountName)
            || identifier.equalsIgnoreCase(user.getUsername())
            || identifier.equalsIgnoreCase(user.getEmail() == null ? "" : user.getEmail()));
    }

    // ----- Original derived queries retained for internal/backward compatibility -----
    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    Page<Staff> findByHospital_Id(UUID hospitalId, Pageable pageable);

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    Page<Staff> findByHospital_IdAndActiveTrue(UUID hospitalId, Pageable pageable);

    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    List<Staff> findByHospital_IdIn(Collection<UUID> hospitalIds);

    // ── MVP 19: License expiry alerts ───────────────────────────
    @EntityGraph(attributePaths = {"user","department","hospital"})
    @Query("""
        SELECT s FROM Staff s
        WHERE s.hospital.id = :hospitalId
          AND s.active = true
          AND s.user.isDeleted = false
          AND s.licenseExpiryDate IS NOT NULL
          AND s.licenseExpiryDate <= :cutoff
    """)
    List<Staff> findByHospitalIdAndLicenseExpiringBefore(
        @Param("hospitalId") UUID hospitalId,
        @Param("cutoff") LocalDate cutoff);

    /**
     * Every hospital's expiring licences, for the nightly sweep (Tier 2 item
     * 40).
     *
     * <p>Deliberately NOT scoped to one hospital: the sweep runs on a
     * scheduler with no request context, so there is no active tenant to scope
     * by. It is the only unscoped read of this data, and it never returns a
     * row to a user — it turns rows into notifications addressed to the
     * administrators of the row's own hospital.
     */
    @EntityGraph(attributePaths = {"user", "hospital"})
    @Query("""
        SELECT s FROM Staff s
        WHERE s.active = true
          AND s.user.isDeleted = false
          AND s.licenseExpiryDate IS NOT NULL
          AND s.licenseExpiryDate <= :cutoff
        ORDER BY s.licenseExpiryDate ASC
    """)
    List<Staff> findAllWithLicenseExpiringBefore(@Param("cutoff") LocalDate cutoff);

    /**
     * The roles a patient can book (QA D169), in JPQL. QA r70 D3204: a surgeon IS a doctor ({@code RoleExpansion}
     * grants both ROLE_PHYSICIAN and ROLE_SURGEON the doctor's rights), yet a surgeon's staff row is filed under
     * ROLE_SURGEON, so their Chirurgie slots were never offered and the checklist never counted them.
     * {@code BookableProviderRolesGuardTest} keeps every doctor-equivalent role here.
     */
    String BOOKABLE_PROVIDER_ROLES_JPQL =
        "('ROLE_DOCTOR','ROLE_PHYSICIAN','ROLE_SURGEON','ROLE_NURSE','ROLE_MIDWIFE')";

    // ── Portal: active providers by hospital + department (for patient booking) ──
    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    @Query("""
        SELECT s FROM Staff s
        WHERE s.hospital.id = :hospitalId
          AND s.department.id = :departmentId
          AND s.active = true
          AND s.user.isActive = true
          AND s.user.isDeleted = false
          AND UPPER(s.assignment.role.code) IN """ + BOOKABLE_PROVIDER_ROLES_JPQL + ROLE_NOT_ENDED_JPQL + """
        ORDER BY s.name ASC
    """)
    List<Staff> findActiveProvidersByHospitalAndDepartmentInStoredOrder(
        @Param("hospitalId") UUID hospitalId,
        @Param("departmentId") UUID departmentId);

    /**
     * The bookable providers of a department, by name. While names are stored readable the query sorts
     * them; once they are stored encrypted its order means nothing, and the list (one department's
     * providers) is sorted here on the names as read.
     */
    default List<Staff> findActiveProvidersByHospitalAndDepartment(UUID hospitalId, UUID departmentId) {
        List<Staff> providers = findActiveProvidersByHospitalAndDepartmentInStoredOrder(hospitalId, departmentId);
        if (!IdentifierEncryptionSwitch.isOn()) {
            return providers;
        }
        List<Staff> sorted = new ArrayList<>(providers);
        sorted.sort(BY_NAME);
        return sorted;
    }

    /** Staff by name as a reader sorts it: accents and case aside, a nameless row last. */
    Comparator<Staff> BY_NAME = Comparator.comparing(
        (Staff staff) -> PatientMatchKeys.foldName(staff.getName()), Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * Departments of a hospital that have at least one bookable provider, with
     * the same provider rule as {@link #findActiveProvidersByHospitalAndDepartment}
     * (QA D169: the booking form offered departments nobody could be booked in,
     * and a midwife was not bookable in maternity).
     */
    @Query("""
        SELECT DISTINCT s.department.id FROM Staff s
        WHERE s.hospital.id = :hospitalId
          AND s.department IS NOT NULL
          AND s.active = true
          AND s.user.isActive = true
          AND s.user.isDeleted = false
          AND UPPER(s.assignment.role.code) IN """ + BOOKABLE_PROVIDER_ROLES_JPQL + ROLE_NOT_ENDED_JPQL)
    java.util.Set<UUID> findDepartmentIdsWithActiveProviders(@Param("hospitalId") UUID hospitalId);

    /**
     * QA r65 D2731 (onboarding checklist): how many active staff ONE hospital
     * has, by the rule of the staff list (D221: an active row of an
     * activated, undeleted account).
     */
    @Query("SELECT COUNT(s) FROM Staff s WHERE s.hospital.id = :hospitalId AND s.active = true"
        + " AND s.user.isActive = true AND s.user.isDeleted = false" + ROLE_NOT_ENDED_JPQL)
    long countActiveByHospitalId(@Param("hospitalId") UUID hospitalId);

    /**
     * QA r70 D3203: {@link #countActiveByHospitalId} without the hospital's administrators. « Personnel » on the
     * onboarding checklist ticked as soon as the administrator existed, before any clinician was registered.
     */
    @Query("SELECT COUNT(s) FROM Staff s LEFT JOIN s.assignment a LEFT JOIN a.role r"
        + " WHERE s.hospital.id = :hospitalId AND s.active = true"
        + " AND s.user.isActive = true AND s.user.isDeleted = false" + ROLE_NOT_ENDED_JPQL
        + " AND (r.code IS NULL OR UPPER(r.code) <> 'ROLE_HOSPITAL_ADMIN')")
    long countActiveNonAdministratorsByHospitalId(@Param("hospitalId") UUID hospitalId);

    // ── MVP 3: Lab staff filtered by lab roles ──────────────────
    @EntityGraph(attributePaths = {"user","department","assignment","assignment.role","hospital"})
    @Query("""
        SELECT s FROM Staff s
        WHERE s.hospital.id = :hospitalId
          AND s.active = true
          AND s.user.isDeleted = false
          AND UPPER(s.assignment.role.code) IN :roleCodes
    """ + ROLE_NOT_ENDED_JPQL + """
        ORDER BY s.name ASC
    """)
    Page<Staff> findLabStaffByHospitalIdInStoredOrder(
        @Param("hospitalId") UUID hospitalId,
        @Param("roleCodes") Collection<String> roleCodes,
        Pageable pageable);

    /**
     * A hospital's laboratory staff, by name, one page. While names are stored readable the query sorts
     * and pages; once they are stored encrypted the whole list (one hospital's laboratory staff) is read,
     * sorted here on the names as read, and the page cut from it.
     */
    default Page<Staff> findLabStaffByHospitalId(UUID hospitalId, Collection<String> roleCodes, Pageable pageable) {
        if (!IdentifierEncryptionSwitch.isOn()) {
            return findLabStaffByHospitalIdInStoredOrder(hospitalId, roleCodes, pageable);
        }
        List<Staff> all = new ArrayList<>(
            findLabStaffByHospitalIdInStoredOrder(hospitalId, roleCodes, Pageable.unpaged()).getContent());
        all.sort(BY_NAME);
        if (pageable.isUnpaged()) {
            return new PageImpl<>(all);
        }
        int from = (int) Math.min(pageable.getOffset(), all.size());
        int to = Math.min(from + pageable.getPageSize(), all.size());
        return new PageImpl<>(all.subList(from, to), pageable, all.size());
    }


    /**
     * QA CX-002: staff per hospital for the super-admin analytics, with the
     * definition of {@code GET /staff/hospital/{id}}
     * ({@link #findByHospitalIdExcludingDeletedUsers}): every staff row of an
     * undeleted account, active or not.
     */
    @Query("SELECT s.hospital.id AS ownerId, COUNT(s) AS total FROM Staff s "
        + "WHERE s.user.isDeleted = false AND (:hospitalId IS NULL OR s.hospital.id = :hospitalId) "
        + "GROUP BY s.hospital.id")
    List<PlatformCountRows.IdCount> countPerHospitalExcludingDeletedUsers(@Param("hospitalId") UUID hospitalId);
}
