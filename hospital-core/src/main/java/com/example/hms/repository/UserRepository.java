package com.example.hms.repository;

import com.example.hms.model.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {

    /**
     * Claims the issuing of an account's first password at activation: succeeds (1) only while the password is
     * still the one read ({@code readAt}), so of two simultaneous activations one issues a password and the other
     * gets 0 and issues none (no password shown that a second one already replaced).
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("UPDATE User u SET u.passwordChangedAt = :claimedAt WHERE u.id = :id AND u.passwordChangedAt = :readAt")
    int claimFirstPassword(@Param("id") UUID id, @Param("readAt") java.time.LocalDateTime readAt,
                           @Param("claimedAt") java.time.LocalDateTime claimedAt);

    /** As {@link #claimFirstPassword}, for an account with no password change recorded. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("UPDATE User u SET u.passwordChangedAt = :claimedAt WHERE u.id = :id AND u.passwordChangedAt IS NULL")
    int claimFirstPasswordNeverChanged(@Param("id") UUID id, @Param("claimedAt") java.time.LocalDateTime claimedAt);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query(value = "DELETE FROM security.mobile_push_devices WHERE user_id = :userId", nativeQuery = true)
    int purgeMobileDevices(@Param("userId") UUID userId);

    /** Serialize every preference writer, including the insertion of the first choice. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> lockForNotificationPreferences(@Param("id") UUID id);

    interface ClinicalActorName {
        UUID getId();
        String getFirstName();
        String getLastName();
        String getUsername();
    }

    @Query("SELECT u.id AS id, u.firstName AS firstName, u.lastName AS lastName, u.username AS username "
        + "FROM User u WHERE u.id IN :ids")
    java.util.List<ClinicalActorName> findClinicalActorNames(@Param("ids") java.util.Collection<UUID> ids);

    /**
     * QA r73 D3700: the names a staff reader at {@code hospitalId} may see - only the accounts among {@code ids}
     * that hold (or held) a staff assignment at that hospital. Another facility's staff member is simply absent,
     * so their name never leaves the database for this reader.
     */
    @Query("SELECT u.id AS id, u.firstName AS firstName, u.lastName AS lastName, u.username AS username "
        + "FROM User u WHERE u.id IN :ids AND EXISTS (SELECT a.id FROM UserRoleHospitalAssignment a "
        + "LEFT JOIN a.role r WHERE a.user.id = u.id AND a.hospital.id = :hospitalId "
        + "AND (r.code IS NULL OR UPPER(r.code) <> 'ROLE_PATIENT'))")
    java.util.List<ClinicalActorName> findStaffActorNamesAtHospital(@Param("ids") java.util.Collection<UUID> ids,
                                                                    @Param("hospitalId") UUID hospitalId);

  /* ---------- Lightweight counts for dashboards ---------- */
  long countByIsDeletedFalse();
  long countByIsActiveTrueAndIsDeletedFalse();

    /*
     * Login throttle key (LoginAttemptService): the id of every account whose
     * username matches case-insensitively, deleted accounts included, the same
     * rows the login lookup (findByUsernameIgnoreCase) can land on. Ids only,
     * so no entity is loaded or decrypted on the unauthenticated path.
     */
    @Query("select u.id from User u where lower(u.username) = lower(CAST(:username AS string))")
    List<UUID> findIdsByUsernameIgnoreCase(@Param("username") String username);

    /* ---------- Existence checks (case-insensitive where it matters) ---------- */
    @Query("select (count(u) > 0) from User u where lower(u.username) = lower(CAST(:username AS string))")
    Boolean existsByUsername(@Param("username") String username);

    @Query("select (count(u) > 0) from User u where lower(u.email) = lower(CAST(:email AS string))")
    Boolean existsByEmail(@Param("email") String email);

    /**
     * Does ANOTHER account (deleted ones included) hold this username, ignoring
     * case? Login resolves usernames case-insensitively while uq_user_username
     * does not, so a case variant would make both accounts unresolvable.
     */
    @Query("select (count(u) > 0) from User u where lower(u.username) = lower(CAST(:username AS string)) and u.id <> :id")
    boolean existsUsernameOnOtherAccount(@Param("username") String username, @Param("id") UUID id);

    /** The same question for an email. */
    @Query("select (count(u) > 0) from User u where lower(u.email) = lower(CAST(:email AS string)) and u.id <> :id")
    boolean existsEmailOnOtherAccount(@Param("email") String email, @Param("id") UUID id);

    /* ---------- Simple finders ---------- */
    @Query("select u from User u where lower(u.email) = lower(CAST(:email AS string))")
    Optional<User> findByEmail(@Param("email") String email);

    boolean existsByPhoneNumberInAndIdNot(java.util.Collection<String> forms, UUID id);

    Optional<User> findByPhoneNumber(String phoneNumber);

    @Query("select max(u.phoneNumber) from User u where u.phoneNumber like concat(CAST(:prefix AS string), '%')")
    Optional<String> findMaxPhoneNumberWithPrefix(@Param("prefix") String prefix);

    @Query("select u.username from User u where lower(u.username) like lower(concat(CAST(:prefix AS string), '%'))")
    List<String> findUsernamesByPrefix(@Param("prefix") String prefix);

  @Query("select u from User u where lower(u.email) in :emails")
  List<User> findByEmailInIgnoreCase(@Param("emails") List<String> emails);

  @Query("select u from User u where lower(u.username) in :usernames")
  List<User> findByUsernameInIgnoreCase(@Param("usernames") List<String> usernames);

    /* Case-insensitive username finders with roles pre-fetched (for auth) */
    @EntityGraph(attributePaths = {"userRoles", "userRoles.role"})
    @Query("select u from User u where lower(u.username) = lower(CAST(:username AS string))")
    Optional<User> findByUsername(@Param("username") String username);

    @EntityGraph(attributePaths = {"userRoles", "userRoles.role"})
    Optional<User> findByUsernameIgnoreCase(String username);

    /* Login identifier: email (ci) or phone (exact) */
    @Query("""
        select u from User u
        where u.isDeleted = false
          and (lower(u.email) = lower(CAST(:identifier AS string)) or u.phoneNumber = :identifier)
    """)
    Optional<User> findActiveByEmailOrPhone(@Param("identifier") String identifier);

    /* ---------- Rich fetch for mapping a single user (roles + profiles) ---------- */
  
    @EntityGraph(attributePaths = {
        "userRoles", "userRoles.role",
        "staffProfile",
        "patientProfile"
    })
    @Query("select u from User u where u.id = :id and u.isDeleted = false")
    Optional<User> findByIdWithRolesAndProfiles(@Param("id") UUID id);

    /* ---------- OIDC / Keycloak identity link ---------- */
    Optional<User> findByKeycloakSubject(String keycloakSubject);

    /* Keep this for places you already use it */
    @EntityGraph(attributePaths = { "userRoles", "userRoles.role", "staffProfile" })
    Optional<User> findWithRolesById(UUID id);

    /* ---------- Search & paging ---------- */


    /*
     * NOTE on the cast(... as string) wrappers:
     * PostgreSQL cannot infer the JDBC type of an unknown bind parameter
     * surrounded only by untyped string literals (e.g. ('%' || ? || '%')).
     * In that situation the planner fell back to bytea and failed the call
     * with `function lower(bytea) does not exist` (Position 824 in the
     * generated SQL). The explicit cast(:param as string) anchors each
     * parameter to text so PostgreSQL keeps the LOWER overload on text and
     * the LIKE pattern is built correctly. This affects PostgreSQL only —
     * H2 (used by tests) handles untyped binds without complaint, so this
     * 500 surfaces only in the dev/UAT/prod profiles.
     */
    /*
     * The directory (GET /users, /users/search), one WHERE clause shared by
     * each value query and its count, so a filter is fixed once and a page's
     * total can never count rows its content would not show.
     *
     * Scope (UserAccountAccess.requireDirectoryAccess): with :scoped = false
     * (the super-admin) every account, the deleted view included on request.
     * With :scoped = true only LIVE accounts holding an ACTIVE assignment at
     * one of :hospitalIds, or an inactive one there while active nowhere
     * else (a pending invitation or a former employee), the same rule as
     * UserAccountAccess.canView: someone now working at B is not listed by
     * A through a stale row left at A (QA D190). EXISTS, not a join, so an
     * account assigned at two of those hospitals is one row. The scope is in
     * the query: filtering a global page in memory would load other tenants'
     * rows and break the paging. An unscoped call passes DIRECTORY_UNSCOPED,
     * a sentinel no hospital has, because an empty IN list is not portable.
     *
     * QA D3062 (r68): a scoped directory never lists a platform super-admin
     * account (an assignment or a global role of SUPER_ADMIN, active or not),
     * the rule UserAccountAccess.canView already applied to the single read.
     * A super-admin given a row at a hospital for set-up showed in that
     * hospital's « Utilisateur » picker with its personal e-mail address. Every
     * picker reading the directory (GET /users, /users/search, the chat
     * recipients) goes through this clause.
     */
    String DIRECTORY_VISIBLE = """
        WHERE ((:onlyDeleted = true AND u.isDeleted = true)
           OR (:onlyDeleted = false AND (:includeDeleted = true OR u.isDeleted = false)))
          AND (:scoped = false
               OR (u.isDeleted = false
                   AND (EXISTS (
                           SELECT 1 FROM UserRoleHospitalAssignment ha
                           WHERE ha.user = u
                             AND ha.active = true
                             AND ha.hospital.id IN :hospitalIds)
                        OR (EXISTS (
                               SELECT 1 FROM UserRoleHospitalAssignment hi
                               WHERE hi.user = u
                                 AND hi.hospital.id IN :hospitalIds)
                            AND NOT EXISTS (
                               SELECT 1 FROM UserRoleHospitalAssignment ho
                               LEFT JOIN ho.hospital hoh
                               WHERE ho.user = u
                                 AND ho.active = true
                                 AND (hoh IS NULL OR hoh.id NOT IN :hospitalIds))))
                   AND NOT EXISTS (
                       SELECT 1 FROM UserRoleHospitalAssignment px JOIN px.role pxr
                       WHERE px.user = u
                         AND UPPER(pxr.code) IN ('ROLE_SUPER_ADMIN', 'SUPER_ADMIN'))
                   AND NOT EXISTS (
                       SELECT 1 FROM UserRole pu JOIN pu.role pur
                       WHERE pu.id.userId = u.id
                         AND UPPER(pur.code) IN ('ROLE_SUPER_ADMIN', 'SUPER_ADMIN'))))
        """;

    /*
     * The search filters. When scoped, the role must be held through an
     * assignment at one of the caller's hospitals, and a global UserRole does
     * not count: otherwise a nurse at A searching role=HOSPITAL_ADMIN would
     * find A's receptionist because that account administers hospital B,
     * which is another tenant's fact. Active or not, as the list's scope is:
     * an admin-registered nurse whose assignment waits for her emailed code
     * is listed by GET /users and must be found by role=NURSE too.
     * Unscoped (the super-admin), the role filter is unchanged: an active
     * assignment anywhere, or a global UserRole.
     * QA D198: the username, e-mail and phone are matched only on rows whose
     * contacts the caller can read, the same rule UserServiceImpl.directoryRow
     * masks by: every row for a caller who may read contact details
     * (contactSearch), otherwise only staff accounts holding no patient
     * profile. A masked e-mail cannot be confirmed by searching for it, and a
     * colleague's visible e-mail is still searchable.
     */
    String DIRECTORY_SEARCH_FILTERS = """
          AND ( :name IS NULL
                OR LOWER(COALESCE(u.firstName, '')) LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                OR LOWER(COALESCE(u.lastName,  '')) LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                OR ( ( :contactSearch = true
                     OR ( EXISTS (SELECT 1 FROM Staff sv WHERE sv.user = u)
                          AND NOT EXISTS (SELECT 1 FROM Patient pv WHERE pv.user = u) ) )
                     AND ( LOWER(u.username)            LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                           OR LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                           OR ( :phoneDigits IS NOT NULL
                                AND u.phoneNumber LIKE CONCAT('%', cast(:phoneDigits AS string), '%') ) ) )
              )
          AND ( :email IS NULL
                OR ( ( :contactSearch = true
                     OR ( EXISTS (SELECT 1 FROM Staff sv WHERE sv.user = u)
                          AND NOT EXISTS (SELECT 1 FROM Patient pv WHERE pv.user = u) ) )
                     AND LOWER(u.email) LIKE LOWER(CONCAT('%', cast(:email AS string), '%')) )
              )
          AND ( :role IS NULL
                OR EXISTS (
                    SELECT 1 FROM UserRoleHospitalAssignment a
                    JOIN a.role r
                    WHERE a.user = u
                      AND ((:scoped = false AND a.active = true)
                           OR (:scoped = true AND a.hospital.id IN :hospitalIds))
                      AND (LOWER(r.code) = LOWER(cast(:role AS string)) OR LOWER(r.name) = LOWER(cast(:role AS string)))
                )
                OR (:scoped = false
                    AND EXISTS (
                        SELECT 1 FROM UserRole ur
                        JOIN ur.role r2
                        WHERE ur.id.userId = u.id
                          AND (LOWER(r2.code) = LOWER(cast(:role AS string)) OR LOWER(r2.name) = LOWER(cast(:role AS string)))
                    ))
              )
        """;

    /** The hospital set an unscoped directory call passes: a sentinel no hospital has. */
    java.util.Set<UUID> DIRECTORY_UNSCOPED = java.util.Set.of(new UUID(0L, 0L));

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS)
    Page<User> searchUsers(@Param("name") String name,
                           @Param("phoneDigits") String phoneDigits,
                           @Param("role") String role,
                           @Param("email") String email,
                           @Param("contactSearch") boolean contactSearch,
                           @Param("includeDeleted") boolean includeDeleted,
                           @Param("onlyDeleted") boolean onlyDeleted,
                           @Param("scoped") boolean scoped,
                           @Param("hospitalIds") Collection<UUID> hospitalIds,
                           Pageable pageable);

    /**
     * The admin list. {@code includeDeleted=true} surfaces soft-deleted rows
     * — the portal has had a Deleted filter and a Restore button since the
     * users screen shipped, and both were unreachable because this query
     * always filtered them out: a deleted user still holds their unique
     * email (uq_user_email has no isDeleted carve-out), so "already
     * registered" pointed at a row nobody could see or restore. Scoped as
     * {@link #DIRECTORY_VISIBLE} says; a scoped caller never sees the
     * deleted view.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE)
    Page<User> findAllPaged(@Param("includeDeleted") boolean includeDeleted,
                            @Param("onlyDeleted") boolean onlyDeleted,
                            @Param("scoped") boolean scoped,
                            @Param("hospitalIds") Collection<UUID> hospitalIds,
                            Pageable pageable);

    /**
     * QA D430 (D347): a non-administrator's directory lists colleagues only.
     * Chat and hand-offs need staff ids and names; a patient-only account (no
     * staff row) is no business of a nurse's, pharmacist's or receptionist's
     * directory. A colleague is an account with a staff row or a non-patient
     * role assignment (an admin-registered nurse waiting for her code has the
     * assignment before the staff row). A staff member who is also a patient is
     * still a colleague.
     */
    String DIRECTORY_STAFF_ONLY = """
          AND ( EXISTS (SELECT 1 FROM Staff sd WHERE sd.user = u)
                OR EXISTS (SELECT 1 FROM UserRoleHospitalAssignment sa JOIN sa.role sr
                           WHERE sa.user = u AND UPPER(sr.code) <> 'ROLE_PATIENT') )
        """;

    /**
     * QA D4308: the accounts a platform item is addressed to - every live,
     * active account holding the platform administrator role by an active
     * assignment, the same test that makes a caller a platform administrator.
     * The account's role link alone is not enough: it outlives a deactivated
     * assignment.
     */
    @Query("SELECT u FROM User u WHERE u.isDeleted = false AND u.isActive = true AND EXISTS "
        + "(SELECT 1 FROM UserRoleHospitalAssignment a WHERE a.user = u AND a.active = true "
        + "AND UPPER(a.role.code) IN ('ROLE_SUPER_ADMIN', 'SUPER_ADMIN'))")
    java.util.List<User> findActivePlatformAdministrators();

    interface DirectoryProfile { UUID getId(); String getProfileType(); }

    @Query("SELECT u.id AS id, CASE WHEN EXISTS (SELECT 1 FROM Staff s WHERE s.user = u) THEN 'STAFF' "
        + "WHEN EXISTS (SELECT 1 FROM Patient p WHERE p.user = u) THEN 'PATIENT' ELSE null END AS profileType "
        + "FROM User u WHERE u.id IN :ids")
    java.util.List<DirectoryProfile> findDirectoryProfiles(@Param("ids") Collection<UUID> ids);

    @Query("SELECT u.id FROM User u WHERE u.id IN :ids AND (EXISTS "
        + "(SELECT 1 FROM UserRoleHospitalAssignment a WHERE a.user = u AND a.active = true "
        + "AND UPPER(a.role.code) IN ('ROLE_SUPER_ADMIN', 'SUPER_ADMIN')) OR EXISTS "
        + "(SELECT 1 FROM UserRole ur WHERE ur.id.userId = u.id "
        + "AND UPPER(ur.role.code) IN ('ROLE_SUPER_ADMIN', 'SUPER_ADMIN')))")
    java.util.Set<UUID> findPrivilegedDirectoryIds(@Param("ids") Collection<UUID> ids);

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY
        + " AND u.isActive = true AND EXISTS (SELECT 1 FROM UserRoleHospitalAssignment live "
        + "WHERE live.user = u AND live.active = true AND UPPER(live.role.code) NOT IN ('PATIENT','ROLE_PATIENT') AND (:scoped = false OR live.hospital.id IN :hospitalIds))")
    Page<User> findLiveChatRecipients(@Param("scoped") boolean scoped,
        @Param("hospitalIds") Collection<UUID> hospitalIds, @Param("includeDeleted") boolean includeDeleted,
        @Param("onlyDeleted") boolean onlyDeleted, Pageable pageable);

    /** {@link #findAllPaged} for a non-administrator: staff accounts only (QA D430). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY)
    Page<User> findStaffDirectoryPaged(@Param("scoped") boolean scoped,
                                       @Param("hospitalIds") Collection<UUID> hospitalIds,
                                       @Param("includeDeleted") boolean includeDeleted,
                                       @Param("onlyDeleted") boolean onlyDeleted,
                                       Pageable pageable);

    /** {@link #searchUsers} for a non-administrator: staff accounts only (QA D430). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchStaffDirectory(@Param("name") String name,
                                    @Param("phoneDigits") String phoneDigits,
                                    @Param("role") String role,
                                    @Param("email") String email,
                                    @Param("contactSearch") boolean contactSearch,
                                    @Param("includeDeleted") boolean includeDeleted,
                                    @Param("onlyDeleted") boolean onlyDeleted,
                                    @Param("scoped") boolean scoped,
                                    @Param("hospitalIds") Collection<UUID> hospitalIds,
                                    Pageable pageable);

    /*
     * QA D6302 (r94): the Actif / Inactif chips of the directory, as a filter of the query, so the page, its count
     * and its pager are the filtered set. They filtered the 20 rows of the loaded page in the browser: « 1
     * utilisateur · 210 au total », « Page 1 sur 11 », while the platform had 63 active accounts.
     *
     * The rule is the row's own (UserMapper.toSummaryDTO(user, visibleAssignments) and the portal's
     * isDirectoryActive): the ACCOUNT is on (u.isActive) and it holds an ACTIVE assignment with a role in the
     * scope the row is shown in (UserRoleHospitalAssignmentRepository.findDirectoryAssignments: every hospital
     * unscoped, the caller's hospitals scoped). Inactive is exactly its negation; a deleted account is neither.
     * :directoryStatus is ALL, ACTIVE or INACTIVE; ALL leaves the list as it was.
     */
    String DIRECTORY_STATUS = """
          AND ( :directoryStatus = 'ALL'
                OR ( :directoryStatus = 'ACTIVE' AND u.isDeleted = false AND u.isActive = true
                     AND EXISTS (SELECT 1 FROM UserRoleHospitalAssignment da LEFT JOIN da.hospital dh
                                 WHERE da.user = u AND da.active = true AND da.role IS NOT NULL
                                   AND (:scoped = false OR dh.id IN :hospitalIds)) )
                OR ( :directoryStatus = 'INACTIVE' AND u.isDeleted = false
                     AND ( u.isActive = false
                           OR NOT EXISTS (SELECT 1 FROM UserRoleHospitalAssignment di LEFT JOIN di.hospital dih
                                          WHERE di.user = u AND di.active = true AND di.role IS NOT NULL
                                            AND (:scoped = false OR dih.id IN :hospitalIds)) ) )
              )
        """;

    /** The values of {@code :directoryStatus}. */
    String DIRECTORY_STATUS_ALL = "ALL";
    String DIRECTORY_STATUS_ACTIVE = "ACTIVE";
    String DIRECTORY_STATUS_INACTIVE = "INACTIVE";

    /** {@link #findAllPaged} narrowed to the accounts of one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STATUS)
    Page<User> findAllPagedByStatus(@Param("includeDeleted") boolean includeDeleted,
                                    @Param("onlyDeleted") boolean onlyDeleted,
                                    @Param("scoped") boolean scoped,
                                    @Param("hospitalIds") Collection<UUID> hospitalIds,
                                    @Param("directoryStatus") String directoryStatus,
                                    Pageable pageable);

    /** {@link #findStaffDirectoryPaged} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY + DIRECTORY_STATUS)
    Page<User> findStaffDirectoryPagedByStatus(@Param("scoped") boolean scoped,
                                               @Param("hospitalIds") Collection<UUID> hospitalIds,
                                               @Param("includeDeleted") boolean includeDeleted,
                                               @Param("onlyDeleted") boolean onlyDeleted,
                                               @Param("directoryStatus") String directoryStatus,
                                               Pageable pageable);

    /** {@link #searchUsers} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STATUS)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchUsersByStatus(@Param("name") String name,
                                   @Param("phoneDigits") String phoneDigits,
                                   @Param("role") String role,
                                   @Param("email") String email,
                                   @Param("contactSearch") boolean contactSearch,
                                   @Param("includeDeleted") boolean includeDeleted,
                                   @Param("onlyDeleted") boolean onlyDeleted,
                                   @Param("scoped") boolean scoped,
                                   @Param("hospitalIds") Collection<UUID> hospitalIds,
                                   @Param("directoryStatus") String directoryStatus,
                                   Pageable pageable);

    /** {@link #searchStaffDirectory} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"staffProfile", "patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY
        + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY
        + DIRECTORY_STATUS)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchStaffDirectoryByStatus(@Param("name") String name,
                                            @Param("phoneDigits") String phoneDigits,
                                            @Param("role") String role,
                                            @Param("email") String email,
                                            @Param("contactSearch") boolean contactSearch,
                                            @Param("includeDeleted") boolean includeDeleted,
                                            @Param("onlyDeleted") boolean onlyDeleted,
                                            @Param("scoped") boolean scoped,
                                            @Param("hospitalIds") Collection<UUID> hospitalIds,
                                            @Param("directoryStatus") String directoryStatus,
                                            Pageable pageable);

  List<User> findByIsDeletedFalse();

    /* ---------- Data-quality helpers ---------- */

    /**
     * Users who were given 'patient' role but no Patient row exists.
     * Good for repair scripts.
     */
    @Query("""
        SELECT DISTINCT u FROM User u
        WHERE u.isDeleted = false
          AND EXISTS (
              SELECT 1 FROM UserRoleHospitalAssignment a
              JOIN a.role r
              WHERE a.user = u
                AND a.active = true
                AND (LOWER(r.code) = 'role_patient' OR LOWER(r.name) = 'patient')
          )
          AND NOT EXISTS (
              SELECT 1 FROM Patient p WHERE p.user = u
          )
        """)
    List<User> findUsersWithRolePatientButNoPatientEntry();

    Optional<User> findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(
        String username, String email, String phoneNumber
    );

    /**
     * Null-safe identity lookup for phone-first (email-less) registrations.
     * NEVER pass a null email to the 3-way variant above — Spring Data rewrites
     * a null argument into an {@code email IS NULL} predicate, which matches
     * EVERY email-less user in the system.
     */
    Optional<User> findFirstByUsernameIgnoreCaseOrPhoneNumber(String username, String phoneNumber);

    @Query("select (count(u) > 0) from User u where u.phoneNumber = :phone")
    Boolean existsByPhoneNumber(@Param("phone") String phone);


    /** The account behind an activation link's token (the stored form: see {@code ActivationTokens}). */
    Optional<User> findByActivationToken(String activationToken);
}
