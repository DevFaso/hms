package com.example.hms.repository;

import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface UserRoleHospitalAssignmentRepository extends JpaRepository<UserRoleHospitalAssignment, UUID>,
    JpaSpecificationExecutor<UserRoleHospitalAssignment> {

    long countByActiveTrue();

    long countByHospitalIsNull();

    long countByHospitalIsNullAndActiveTrue();

    /**
     * QA D418: claims the anonymous re-send of a pending activation code, in
     * the database so the cooldown holds across instances. Succeeds (returns
     * 1) only for a row still waiting for its code (inactive, code not
     * revoked) whose last code went out before {@code cooldownCutoff}; it then
     * stores a fresh code and stamps the send, so the re-sent code is valid
     * for the full expiry window even when the first one had lapsed. Two
     * parallel claims update the row once: the second sees the new stamp.
     *
     * <p>QA D789: never for a row at a hospital in one of {@code closedStates}
     * ({@code FacilityAssignmentGuard.CLOSED_STATES}): an archived hospital's
     * invitation is neither rotated nor re-sent. A global row (no hospital)
     * is never at a closed one.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE UserRoleHospitalAssignment a SET a.confirmationCode = :code, a.confirmationSentAt = :now "
        + "WHERE a.id = :id AND a.active = false AND a.confirmationCode IS NOT NULL "
        + "AND (a.confirmationSentAt IS NULL OR a.confirmationSentAt < :cooldownCutoff) "
        + "AND NOT EXISTS (SELECT h.id FROM Hospital h WHERE h.id = a.hospital.id "
        + "AND h.lifecycleState IN :closedStates)")
    int claimActivationResend(@Param("id") UUID id, @Param("code") String code,
                              @Param("now") java.time.LocalDateTime now,
                              @Param("cooldownCutoff") java.time.LocalDateTime cooldownCutoff,
                              @Param("closedStates")
                              java.util.Collection<com.example.hms.enums.HospitalLifecycleState> closedStates);

    /** Under the row lock, rotate a desk code only if the last accepted SMS is outside its window.
     * Email-only invitations continue using their code issuance time. */
    // "The account has a phone number" is read as "the stored text is not blank". That holds whether the
    // number is stored readable or encrypted: a blank is never encrypted, and an encrypted number is never
    // blank. It is the only comparison of an account identifier this statement makes.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE UserRoleHospitalAssignment a SET a.confirmationCode = :code, a.confirmationSentAt = :now "
        + "WHERE a.id = :id AND a.active = false AND a.confirmationVerifiedAt IS NULL "
        + "AND (a.activationSmsAcceptedAt IS NULL OR a.activationSmsAcceptedAt <= :cooldownCutoff) "
        + "AND (a.confirmationCode IS NULL OR a.confirmationSentAt IS NULL OR a.confirmationSentAt <= :cooldownCutoff "
        + "OR EXISTS (SELECT u.id FROM User u WHERE u.id = a.user.id AND trim(u.phoneNumber) <> '')) "
        + "AND NOT EXISTS (SELECT h.id FROM Hospital h WHERE h.id = a.hospital.id "
        + "AND h.lifecycleState IN :closedStates)")
    int claimDeskActivationResend(@Param("id") UUID id, @Param("code") String code,
                              @Param("now") java.time.LocalDateTime now,
                              @Param("cooldownCutoff") java.time.LocalDateTime cooldownCutoff,
                              @Param("closedStates")
                              java.util.Collection<com.example.hms.enums.HospitalLifecycleState> closedStates);

    /**
     * QA r70 review of #1281: burns a pending invitation's code after too many wrong tries (the code is cleared; a
     * new code must be issued). A verified row is left alone.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE UserRoleHospitalAssignment a SET a.confirmationCode = NULL "
        + "WHERE a.id = :id AND a.confirmationVerifiedAt IS NULL")
    int burnPendingConfirmationCode(@Param("id") UUID id);

    /** Serialize the original after-commit notification with a desk or public resend. */
    @Query(value = "SELECT id FROM security.user_role_hospital_assignment WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<UUID> lockActivationDelivery(@Param("id") UUID id);

    /* ------------ Basic lookups ------------ */
    List<UserRoleHospitalAssignment> findByUserId(UUID userId);

    /** Prefer this over Optional for multi-row relation */
    List<UserRoleHospitalAssignment> findAllByUserId(UUID userId);

    /**
     * The ACTIVE, non-patient assignments a user holds at one hospital, oldest
     * first. An inactive row (a pending invitation, a retired grant, or a
     * ROLE_PATIENT a patient registration attached to a staff account) never
     * counts as the user's working role there, and a user may hold several
     * roles at one hospital, so this is a list, never a unique lookup.
     * Review of #1746: a patient role is excluded whether its code is stored as ROLE_PATIENT or PATIENT.
     */
    @Query("""
        SELECT a FROM UserRoleHospitalAssignment a
        WHERE a.user.id = :userId AND a.hospital.id = :hospitalId
          AND a.active = true AND UPPER(a.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
        ORDER BY a.createdAt ASC
        """)
    List<UserRoleHospitalAssignment> findActiveStaffAssignments(@Param("userId") UUID userId,
                                                                @Param("hospitalId") UUID hospitalId);

    /**
     * QA r111 P3-05: the live accounts that hold an active staff role (any role but ROLE_PATIENT) at the hospital:
     * the ones a staff record there can be linked to. A patient account, a newborn's included, never appears.
     * Review of #1746: a patient role is excluded whether its code is stored as ROLE_PATIENT or PATIENT.
     */
    @Query("""
        SELECT DISTINCT a.user FROM UserRoleHospitalAssignment a
        WHERE a.hospital.id = :hospitalId
          AND a.active = true AND UPPER(a.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
          AND a.user.isActive = true AND a.user.isDeleted = false
        """)
    List<com.example.hms.model.User> findStaffEligibleUsers(@Param("hospitalId") UUID hospitalId);

    /** The first of {@link #findActiveStaffAssignments}: the role a staff member works under at a hospital. */
    default Optional<UserRoleHospitalAssignment> findActiveStaffAssignment(UUID userId, UUID hospitalId) {
        return findActiveStaffAssignments(userId, hospitalId).stream().findFirst();
    }

    Optional<UserRoleHospitalAssignment> findByUserUsernameAndHospitalIdAndRoleCodeIgnoreCase(
        String username, UUID hospitalId, String roleCode);

    Optional<UserRoleHospitalAssignment> findFirstByUserIdAndActiveTrueOrderByCreatedAtDesc(UUID userId);

    Optional<UserRoleHospitalAssignment> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);

    Optional<UserRoleHospitalAssignment> findFirstByUser_IdAndHospital_IdAndActiveTrue(UUID userId, UUID hospitalId);

    /**
     * QA D1632: every active assignment the user holds at one hospital, so the
     * caller can pick the one whose role the request is ACTING under
     * ({@code ActingAssignments}). The role is EAGER; nothing else is read.
     */
    List<UserRoleHospitalAssignment> findAllByUser_IdAndHospital_IdAndActiveTrue(UUID userId, UUID hospitalId);

    /** QA D516: an active assignment at the hospital holding one of these role codes (oldest first). */
    Optional<UserRoleHospitalAssignment> findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
        UUID hospitalId, Collection<String> roleCodes);

    List<UserRoleHospitalAssignment> findByUser_IdAndActiveTrue(UUID userId);

    /**
     * QA D4801: the names and codes of the establishments an account is active
     * in, and of their organisations (one row per assignment: hospital name,
     * hospital code, organisation name, organisation code; any may be null).
     * Read by the password rule only; nothing of it is returned to a caller.
     */
    @Query("SELECT h.name, h.code, o.name, o.code FROM UserRoleHospitalAssignment a JOIN a.hospital h "
        + "LEFT JOIN h.organization o WHERE a.user.id = :userId AND a.active = true")
    List<Object[]> findPlaceNamesOfUser(@Param("userId") UUID userId);

    /** QA D4801: the same four names for one establishment (an account being created there). */
    @Query("SELECT h.name, h.code, o.name, o.code FROM Hospital h LEFT JOIN h.organization o WHERE h.id = :hospitalId")
    List<Object[]> findPlaceNamesOfHospital(@Param("hospitalId") UUID hospitalId);

    /**
     * Platform admin rules 2026-11-20, rule 1a: every CLINICAL hospital that
     * shares an organisation with one of these hospitals. The organisation
     * admin's scope ({@code UserAccountAccess.organisationHospitalIds}) is
     * built from it: from the hospitals of the caller's own ADMIN assignments,
     * never from a hospital or an organisation the request names. Clinical
     * hospitals only, on both sides: a pharmacy or laboratory row is never
     * returned, and an assignment held at one opens nothing. A clinical
     * hospital with no organisation returns itself alone.
     */
    @Query("SELECT h2.id FROM Hospital h2 "
        + "WHERE h2.facilityType = com.example.hms.enums.FacilityType.HOSPITAL "
        + "AND (h2.id IN :hospitalIds OR h2.organization.id IN ("
        + "SELECT h.organization.id FROM Hospital h WHERE h.id IN :hospitalIds "
        + "AND h.facilityType = com.example.hms.enums.FacilityType.HOSPITAL))")
    java.util.Set<UUID> findClinicalHospitalIdsInOrganisationsOf(
        @Param("hospitalIds") java.util.Collection<UUID> hospitalIds);

    Optional<UserRoleHospitalAssignment> findFirstByUserIdAndRole_CodeIgnoreCaseAndActiveTrue(UUID userId, String roleCode);

    List<UserRoleHospitalAssignment> findByRoleId(UUID roleId);

    /** Whether any assignment, live or retired, still carries this role. */
    boolean existsByRoleId(UUID roleId);

    Optional<UserRoleHospitalAssignment> findFirstByHospitalIdAndRole_Name(UUID hospitalId, String roleName);

    /**
     * Review of #1246: how many HOSPITAL_ADMIN assignments this hospital has, activated or still waiting
     * for their code. The onboarding checklist's first step: a department is filed under one of them.
     */
    @Query("SELECT COUNT(a) FROM UserRoleHospitalAssignment a WHERE a.hospital.id = :hospitalId "
        + "AND UPPER(a.role.code) IN ('ROLE_HOSPITAL_ADMIN', 'HOSPITAL_ADMIN')")
    long countHospitalAdminAssignmentsAt(@Param("hospitalId") UUID hospitalId);

    /** Usernames of the live hospital-administrator assignments at one hospital, and only that hospital. */
    @Query("SELECT DISTINCT a.user.username FROM UserRoleHospitalAssignment a WHERE a.hospital.id = :hospitalId "
        + "AND a.active = true AND a.user.isActive = true AND a.user.isDeleted = false AND UPPER(a.role.code) IN ('ROLE_HOSPITAL_ADMIN', 'HOSPITAL_ADMIN')")
    List<String> findHospitalAdminUsernamesAt(@Param("hospitalId") UUID hospitalId);

    Optional<UserRoleHospitalAssignment> findByUserIdAndHospitalIdAndRole_Name(UUID userId, UUID hospitalId, String roleName);

    @EntityGraph(attributePaths = {"user", "hospital", "role"})
    Optional<UserRoleHospitalAssignment> findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
        UUID userId, UUID hospitalId, String roleCode);

    /* Global role (hospital = null) helpers */
    Optional<UserRoleHospitalAssignment> findByUserIdAndRoleIdAndHospitalIsNull(UUID userId, UUID roleId);
    Optional<UserRoleHospitalAssignment> findFirstByUserIdAndRoleIdAndHospitalIsNull(UUID userId, UUID roleId);
    boolean existsByUserIdAndRoleIdAndHospitalIsNull(UUID userId, UUID roleId);
    boolean existsByUserIdAndRoleIdAndHospitalIsNullAndActiveTrue(UUID userId, UUID roleId);

    boolean existsByAssignmentCode(String assignmentCode);

    Optional<UserRoleHospitalAssignment> findByAssignmentCode(String assignmentCode);

    /* ------------ Existence checks ------------ */
    boolean existsByUserIdAndHospitalIdAndActiveTrue(UUID userId, UUID hospitalId);

    /** A hospital the user held once: an inactive assignment there (ActingScopeResolver's NO_LONGER_PERMITTED). */
    boolean existsByUserIdAndHospitalIdAndActiveFalse(UUID userId, UUID hospitalId);

    boolean existsByUserIdAndActiveTrue(UUID userId);

    /** Any assignment, active or not, whose role is not the given one (QA D24: is this a staff account?). */
    boolean existsByUserIdAndRole_CodeNot(UUID userId, String roleCode);

    /** Locks one row, and nothing it points at, until the transaction ends; empty when it is gone. */
    @Query(value = "SELECT CAST(a.id AS varchar) FROM security.user_role_hospital_assignment a WHERE a.id = :id FOR UPDATE",
        nativeQuery = true)
    Optional<String> lockRow(@Param("id") UUID id);

    boolean existsByUserIdAndHospitalIdAndRoleId(UUID userId, UUID hospitalId, UUID roleId);

    boolean existsByUserIdAndHospitalIdAndRoleIdAndActiveTrue(UUID userId, UUID hospitalId, UUID roleId);

    boolean existsByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(UUID userId, UUID hospitalId, String roleCode);

    boolean existsByUserIdAndHospitalIdAndRole_NameIgnoreCaseAndActiveTrue(UUID userId, UUID hospitalId, String roleName);

    /** QA D4087: one hospital a user holds a role at, by id and name. */
    interface HeldHospital {
        UUID getHospitalId();

        String getHospitalName();
    }

    /** QA D4087: the hospitals where the user holds an active assignment with one of these role codes. */
    @Query("""
        SELECT DISTINCT a.hospital.id AS hospitalId, a.hospital.name AS hospitalName
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.id = :userId
          AND a.hospital IS NOT NULL
          AND UPPER(a.role.code) IN (:roleCodes)
    """)
    List<HeldHospital> findActiveHospitalsByUserAndAnyRoleCode(@Param("userId") UUID userId,
                                                               @Param("roleCodes") Set<String> roleCodes);

    /* ------------ JPQL: any-of role codes ------------ */
    @Query("""
        SELECT (COUNT(a) > 0)
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.id = :userId
          AND a.hospital.id = :hospitalId
          AND UPPER(a.role.code) IN (:roleCodes)
    """)
    boolean existsActiveByUserAndHospitalAndAnyRoleCode(@Param("userId") UUID userId,
                                                        @Param("hospitalId") UUID hospitalId,
                                                        @Param("roleCodes") Set<String> roleCodes);

    /**
     * QA D314: how many distinct people hold a role at a hospital. A lab with
     * a single director cannot have its QA review and its director approval
     * done by two different directors. QA D523: only people who can still
     * sign in count - a disabled or deleted director left with an active
     * assignment must not block the only working one.
     */
    @Query("""
        SELECT COUNT(DISTINCT a.user.id)
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isActive = TRUE
          AND a.user.isDeleted = FALSE
          AND a.hospital.id = :hospitalId
          AND UPPER(a.role.code) = :roleCode
    """)
    long countActiveUsersWithRoleCodeAtHospital(@Param("hospitalId") UUID hospitalId,
                                                @Param("roleCode") String roleCode);

    /**
     * QA D902: every live assignment holding one of these role codes (active,
     * on an active, undeleted account). Not a lock by itself: a caller that
     * decides "another one remains" from it first takes
     * {@link RoleRepository#lockRolesWithCodes} on those codes, so the count
     * is read after any racing removal has committed.
     */
    @Query("""
        SELECT a
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isActive = TRUE
          AND a.user.isDeleted = FALSE
          AND UPPER(a.role.code) IN (:roleCodes)
    """)
    List<UserRoleHospitalAssignment> findLiveAssignmentsWithRoleCodes(@Param("roleCodes") Set<String> roleCodes);

    /**
     * QA D157 (#891 review): a controlled-substance witness must be an active,
     * undeleted account as well as hold an active assignment.
     */
    @Query("""
        SELECT (COUNT(a) > 0)
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isActive = TRUE
          AND a.user.isDeleted = FALSE
          AND a.user.id = :userId
          AND a.hospital.id = :hospitalId
          AND UPPER(a.role.code) IN (:roleCodes)
    """)
    boolean existsActiveWitness(@Param("userId") UUID userId,
                                @Param("hospitalId") UUID hospitalId,
                                @Param("roleCodes") Set<String> roleCodes);

    /** The live holders of these roles at one hospital; the same test {@link #existsActiveWitness} applies. */
    @Query("""
        SELECT a.user
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isActive = TRUE
          AND a.user.isDeleted = FALSE
          AND a.hospital.id = :hospitalId
          AND UPPER(a.role.code) IN (:roleCodes)
    """)
    List<com.example.hms.model.User> findLiveUsersAtHospitalWithRoleCodes(@Param("hospitalId") UUID hospitalId,
                                                                          @Param("roleCodes") Set<String> roleCodes);

    /**
     * QA D1610: the staff of ONE hospital, each once: an active, non-patient assignment there on an
     * undeleted account. An announcement made at a hospital notifies these people and nobody else.
     */
    @Query("""
        SELECT DISTINCT a.user
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isDeleted = FALSE
          AND a.hospital.id = :hospitalId
          AND UPPER(a.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
    """)
    List<com.example.hms.model.User> findLiveStaffUsersAtHospital(@Param("hospitalId") UUID hospitalId);

    /**
     * QA D1610: the staff of EVERY hospital, each once. Only a platform-wide announcement, posted by a
     * super-admin in global view, may fan out to them; {@code NotificationFanOutScopeGuardTest} holds that.
     */
    @Query("""
        SELECT DISTINCT a.user
        FROM UserRoleHospitalAssignment a
        WHERE a.active = TRUE
          AND a.user.isDeleted = FALSE
          AND UPPER(a.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
    """)
    List<com.example.hms.model.User> findLiveStaffUsersPlatformWide();

    /**
     * QA D4320: whether two accounts are colleagues - each holds an active,
     * non-patient role at one same hospital.
     */
    @Query("""
        SELECT COUNT(a) > 0
        FROM UserRoleHospitalAssignment a, UserRoleHospitalAssignment b
        WHERE a.user.id = :firstUserId
          AND b.user.id = :secondUserId
          AND a.hospital.id = b.hospital.id
          AND a.active = TRUE
          AND b.active = TRUE
          AND UPPER(a.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
          AND UPPER(b.role.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
    """)
    boolean sharesActiveHospital(@Param("firstUserId") UUID firstUserId, @Param("secondUserId") UUID secondUserId);

    /* ------------ Fetch graphs for DTO mapping ------------ */

    /** Deep enough for most response DTOs (user/hospital/role/registeredBy). */
    @EntityGraph(attributePaths = {"user", "hospital", "role", "registeredBy"})
    @NonNull
    Optional<UserRoleHospitalAssignment> findById(@NonNull UUID id);

    /** Page through assignments with their associations eagerly loaded. */
    @EntityGraph(attributePaths = {"user", "hospital", "role", "registeredBy"})
    @NonNull
    Page<UserRoleHospitalAssignment> findAll(@NonNull Pageable pageable);

    @Override
    @EntityGraph(attributePaths = {"user", "hospital", "role", "registeredBy"})
    @NonNull
    Page<UserRoleHospitalAssignment> findAll(@Nullable Specification<UserRoleHospitalAssignment> spec,
                                             @NonNull Pageable pageable);

    /** For collecting all assignments for a user when building a rich profile DTO. */
    @EntityGraph(attributePaths = {"hospital", "role"})
    Set<UserRoleHospitalAssignment> findByUser(User user);

    Optional<UserRoleHospitalAssignment> findByUserIdAndHospitalIdAndRoleId(UUID id, UUID id1, UUID id2);

    Optional<UserRoleHospitalAssignment> findFirstByUserIdAndActiveTrue(UUID id);

    Optional<UserRoleHospitalAssignment> findFirstByUserIdAndHospitalIdAndRoleId(UUID id, UUID id1, UUID roleId);

    Optional<UserRoleHospitalAssignment> findFirstByUserUsernameAndRoleCodeIgnoreCaseAndActiveTrue(String username, String roleCode);

    /* ------------ Role counts ------------ */

    /** Count DISTINCT roles across all assignments for a user (active+inactive). */
    @Query("""
    select count(distinct a.role.id)
    from UserRoleHospitalAssignment a
    where a.user.id = :userId
""")
    long countDistinctRolesByUserId(@Param("userId") UUID userId);

    /** Count DISTINCT ACTIVE roles across assignments for a user. */
    @Query("""
    select count(distinct a.role.id)
    from UserRoleHospitalAssignment a
    where a.user.id = :userId and a.active = true
""")
    long countDistinctActiveRolesByUserId(@Param("userId") UUID userId);

    /** Count DISTINCT roles for a user within a specific hospital. */
    @Query("""
    select count(distinct a.role.id)
    from UserRoleHospitalAssignment a
    where a.user.id = :userId and a.hospital.id = :hospitalId
""")
    long countDistinctRolesByUserIdAndHospitalId(@Param("userId") UUID userId,
                                                 @Param("hospitalId") UUID hospitalId);

    /** Count DISTINCT ACTIVE roles for a user within a specific hospital. */
    @Query("""
    select count(distinct a.role.id)
    from UserRoleHospitalAssignment a
    where a.user.id = :userId and a.hospital.id = :hospitalId and a.active = true
""")
    long countDistinctActiveRolesByUserIdAndHospitalId(@Param("userId") UUID userId,
                                                       @Param("hospitalId") UUID hospitalId);

    Optional<UserRoleHospitalAssignment> findByUserIdAndRoleNameAndHospitalName(UUID id, String roleName, String hospitalName);

    /**
     * Every assignment at one facility, active or not, with its holder and
     * role: a provider facility's staff page (provider plan AC-6).
     */
    @EntityGraph(attributePaths = {"user", "role"})
    @Query("SELECT a FROM UserRoleHospitalAssignment a WHERE a.hospital.id = :hospitalId")
    List<UserRoleHospitalAssignment> findStaffRowsByHospitalId(@Param("hospitalId") UUID hospitalId);

    /** D4021: assignment state for one directory page, constrained to its authorised hospital scope. */
    @EntityGraph(attributePaths = {"role", "hospital"})
    @Query("SELECT a FROM UserRoleHospitalAssignment a LEFT JOIN a.hospital h "
         + "WHERE a.user.id IN :userIds AND (:allHospitals = true OR h.id IN :hospitalIds)")
    List<UserRoleHospitalAssignment> findDirectoryAssignments(@Param("userIds") Set<UUID> userIds,
        @Param("allHospitals") boolean allHospitals, @Param("hospitalIds") Collection<UUID> hospitalIds);

    /** Batch-fetch assignments for multiple users (avoids N+1 on paged endpoints). */
    @EntityGraph(attributePaths = {"role"})
    @Query("SELECT a FROM UserRoleHospitalAssignment a WHERE a.user.id IN :userIds")
    List<UserRoleHospitalAssignment> findByUserIdIn(@Param("userIds") Set<UUID> userIds);

    /**
     * MVP-7b — distinct active user ids for one hospital, used by
     * {@code EmergencyControlService.forceMfaReenrol} to narrow an MFA
     * reset to one site instead of every enrolled user platform-wide.
     */
    @Query("""
        select distinct a.user.id
          from UserRoleHospitalAssignment a
         where a.active = true
           and a.hospital.id = :hospitalId
        """)
    Set<UUID> findActiveUserIdsByHospitalId(@Param("hospitalId") UUID hospitalId);

    /* ------------ Lightweight projection for lists (optional) ------------ */

    interface AssignmentSummary {
        UUID getId();
        Boolean getActive();
        java.time.LocalDate getStartDate();
        /* role */
        @org.springframework.beans.factory.annotation.Value("#{target.role.name}")
        String getRoleName();
        @org.springframework.beans.factory.annotation.Value("#{target.role.code}")
        String getRoleCode();
        /* hospital */
        @org.springframework.beans.factory.annotation.Value("#{target.hospital != null ? target.hospital.id : null}")
        UUID getHospitalId();
        @org.springframework.beans.factory.annotation.Value("#{target.hospital != null ? target.hospital.code : null}")
        String getHospitalCode();
        @org.springframework.beans.factory.annotation.Value("#{target.hospital != null ? target.hospital.name : null}")
        String getHospitalName();
        /* user */
        @org.springframework.beans.factory.annotation.Value("#{target.user.id}")
        UUID getUserId();
        @org.springframework.beans.factory.annotation.Value("#{target.user.username}")
        String getUsername();
        @org.springframework.beans.factory.annotation.Value("#{target.user.email}")
        String getUserEmail();
    }

    @Query("""
        SELECT a FROM UserRoleHospitalAssignment a
        JOIN FETCH a.user u
        LEFT JOIN FETCH a.hospital h
        JOIN FETCH a.role r
        WHERE u.id = :userId
        ORDER BY a.createdAt DESC
    """)
    List<UserRoleHospitalAssignment> findAllDetailedByUserId(@Param("userId") UUID userId);

    @Query("""
        SELECT a FROM UserRoleHospitalAssignment a
        JOIN a.user u
        LEFT JOIN a.hospital h
        JOIN a.role r
        WHERE u.id = :userId
        ORDER BY a.createdAt DESC
    """)
    List<UserRoleHospitalAssignment> findAllShallowByUserId(@Param("userId") UUID userId);

    @Query("""
    select a
    from UserRoleHospitalAssignment a
    join a.role r
    where a.user.id = :userId
      and upper(r.code) = 'ROLE_PATIENT'
    order by a.createdAt desc
""")
    List<UserRoleHospitalAssignment> findPatientAssignmentsDesc(@Param("userId") UUID userId);

    default Optional<UserRoleHospitalAssignment> findLatestPatientAssignment(UUID userId) {
        var list = findPatientAssignmentsDesc(userId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    Optional<UserRoleHospitalAssignment> findByUser_IdAndRole_NameIgnoreCaseAndHospital_NameIgnoreCase(
        UUID userId, String roleName, String hospitalName);

    @Query(value = """
    SELECT CASE WHEN COUNT(*) > 0 THEN TRUE ELSE FALSE END
    FROM security.user_role_hospital_assignment a
    JOIN security.roles r ON r.id = a.role_id
    WHERE a.is_active = TRUE
      AND a.user_id = :userId
      AND a.hospital_id = :hospitalId
      AND r.code ILIKE ANY(:codes)
""", nativeQuery = true)
    boolean existsActiveByUserAndHospitalAndAnyRoleCodeNative(@Param("userId") UUID userId,
                                                              @Param("hospitalId") UUID hospitalId,
                                                              @Param("codes") List<String> codes);

    /**
     * The account each of these assignments belongs to, as {@code [assignment id, user id]} pairs: what
     * an audit row about an assignment is checked against before its text is read as naming that account.
     */
    @Query("select a.id, a.user.id from UserRoleHospitalAssignment a where a.id in :ids")
    List<Object[]> findUserIdsByIdIn(@Param("ids") Collection<UUID> ids);
}
