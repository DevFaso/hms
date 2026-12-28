package com.example.hms.repository;

import com.example.hms.model.User;
import com.example.hms.security.index.UserDirectoryTerms;
import com.example.hms.security.index.UserSearchIndex;
import org.springframework.data.domain.Limit;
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

    /*
     * How an account is found by its e-mail address or its phone number (V532).
     *
     * An indexed row (searchIndexKeyId set) is found through its blind-index entry: the keyed hash of the
     * normalised value (the address trimmed and lower-cased, the number as international digits however it
     * is typed), one candidate per index key. A row that is not indexed yet is found by comparing its
     * column, as every row was before: with no index key configured (:indexed = false) that is every row,
     * and the lookup is exactly the comparison it replaces. UserSearchIndex makes the candidates; with
     * nothing to look up it gives a text no entry can be, so the IN lists are never empty.
     *
     * Once the identifier columns are encrypted the comparison arm matches nothing (a row written
     * encrypted is always indexed), and the entry is the only way a row is found.
     */
    String NOT_INDEXED = "(:indexed = false OR u.searchIndexKeyId IS NULL)";

    /** The account's e-mail address is {@code :email} ({@code :emailEntries}, {@code :indexed}). */
    String EMAIL_IS = "(u.emailBidx IN :emailEntries OR (" + NOT_INDEXED
        + " AND lower(u.email) = lower(CAST(:email AS string))))";

    /** The account's phone number is {@code :phone} ({@code :phoneEntries}, {@code :indexed}). */
    String PHONE_IS = "(u.phoneE164Bidx IN :phoneEntries OR (" + NOT_INDEXED + " AND u.phoneNumber = :phone))";

    @Query("select (count(u) > 0) from User u where " + EMAIL_IS)
    boolean existsByEmailEntry(@Param("email") String email, @Param("emailEntries") Collection<String> emailEntries,
                               @Param("indexed") boolean indexed);

    default Boolean existsByEmail(String email) {
        return existsByEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }

    /**
     * Does ANOTHER account (deleted ones included) hold this username, ignoring
     * case? Login resolves usernames case-insensitively while uq_user_username
     * does not, so a case variant would make both accounts unresolvable.
     */
    @Query("select (count(u) > 0) from User u where lower(u.username) = lower(CAST(:username AS string)) and u.id <> :id")
    boolean existsUsernameOnOtherAccount(@Param("username") String username, @Param("id") UUID id);

    @Query("select (count(u) > 0) from User u where " + EMAIL_IS + " and u.id <> :id")
    boolean existsEmailEntryOnOtherAccount(@Param("email") String email,
                                           @Param("emailEntries") Collection<String> emailEntries,
                                           @Param("indexed") boolean indexed, @Param("id") UUID id);

    /** The same question for an email. */
    default boolean existsEmailOnOtherAccount(String email, UUID id) {
        return existsEmailEntryOnOtherAccount(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed(),
            id);
    }

    /* ---------- Simple finders ---------- */
    @Query("select u from User u where " + EMAIL_IS)
    Optional<User> findByEmailEntry(@Param("email") String email,
                                    @Param("emailEntries") Collection<String> emailEntries,
                                    @Param("indexed") boolean indexed);

    /** The account with this e-mail address, case and surrounding blanks aside. */
    default Optional<User> findByEmail(String email) {
        return findByEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }

    @Query("select (count(u) > 0) from User u where (u.phoneE164Bidx IN :phoneEntries OR (" + NOT_INDEXED
        + " AND u.phoneNumber IN :forms)) and u.id <> :id")
    boolean existsPhoneEntryOnOtherAccount(@Param("forms") Collection<String> forms,
                                           @Param("phoneEntries") Collection<String> phoneEntries,
                                           @Param("indexed") boolean indexed, @Param("id") UUID id);

    /** Does ANOTHER account hold this phone number, written in any of {@code forms}? */
    default boolean existsByPhoneNumberInAndIdNot(Collection<String> forms, UUID id) {
        if (forms == null || forms.isEmpty()) {
            return false;
        }
        java.util.Set<String> entries = new java.util.LinkedHashSet<>();
        for (String form : forms) {
            entries.addAll(UserSearchIndex.phoneEntries(form));
        }
        return existsPhoneEntryOnOtherAccount(forms, entries, UserSearchIndex.indexed(), id);
    }

    @Query("select u from User u where " + PHONE_IS)
    Optional<User> findByPhoneEntry(@Param("phone") String phone,
                                    @Param("phoneEntries") Collection<String> phoneEntries,
                                    @Param("indexed") boolean indexed);

    /**
     * The account with this phone number. A row not indexed yet is matched on the text exactly as stored;
     * an indexed row on the number itself, however it is written.
     */
    default Optional<User> findByPhoneNumber(String phoneNumber) {
        return findByPhoneEntry(phoneNumber, UserSearchIndex.phoneEntries(phoneNumber), UserSearchIndex.indexed());
    }

    @Query("select u.username from User u where lower(u.username) like lower(concat(CAST(:prefix AS string), '%'))")
    List<String> findUsernamesByPrefix(@Param("prefix") String prefix);

    @Query("select u from User u where u.emailBidx IN :emailEntries OR (" + NOT_INDEXED
        + " AND lower(u.email) in :emails)")
    List<User> findByEmailEntryIn(@Param("emails") Collection<String> emails,
                                  @Param("emailEntries") Collection<String> emailEntries,
                                  @Param("indexed") boolean indexed);

    /** The accounts holding one of these e-mail addresses, given in lower case. */
    default List<User> findByEmailInIgnoreCase(List<String> emails) {
        if (emails == null || emails.isEmpty()) {
            return List.of();
        }
        java.util.Set<String> entries = new java.util.LinkedHashSet<>();
        for (String email : emails) {
            entries.addAll(UserSearchIndex.emailEntries(email));
        }
        return findByEmailEntryIn(emails, entries, UserSearchIndex.indexed());
    }

  @Query("select u from User u where lower(u.username) in :usernames")
  List<User> findByUsernameInIgnoreCase(@Param("usernames") List<String> usernames);

    /* Case-insensitive username finders with roles pre-fetched (for auth) */
    @EntityGraph(attributePaths = {"userRoles", "userRoles.role"})
    @Query("select u from User u where lower(u.username) = lower(CAST(:username AS string))")
    Optional<User> findByUsername(@Param("username") String username);

    @EntityGraph(attributePaths = {"userRoles", "userRoles.role"})
    Optional<User> findByUsernameIgnoreCase(String username);

    /* Login identifier: email (ci) or phone (exact) */
    @Query("select u from User u where u.isDeleted = false and (" + EMAIL_IS + " or " + PHONE_IS + ")")
    Optional<User> findActiveByEmailOrPhoneEntry(@Param("email") String email,
                                                 @Param("emailEntries") Collection<String> emailEntries,
                                                 @Param("phone") String phone,
                                                 @Param("phoneEntries") Collection<String> phoneEntries,
                                                 @Param("indexed") boolean indexed);

    default Optional<User> findActiveByEmailOrPhone(String identifier) {
        return findActiveByEmailOrPhoneEntry(identifier, UserSearchIndex.emailEntries(identifier), identifier,
            UserSearchIndex.phoneEntriesOfIdentifier(identifier), UserSearchIndex.indexed());
    }

    /** Bounded, ambiguity-preserving sign-in lookup, also for rows not indexed yet. */
    @EntityGraph(attributePaths = {"userRoles", "userRoles.role"})
    @Query("select u from User u where u.isDeleted = false and u.isActive = true and "
        + "(u.emailBidx in :emailEntries or (" + NOT_INDEXED
        + " and lower(trim(u.email)) = :email) or u.phoneE164Bidx in :phoneEntries or (" + NOT_INDEXED
        + " and replace(replace(replace(replace(replace(u.phoneNumber, ' ', ''), '.', ''), '-', ''), '(', ''), ')', '') in :forms))")
    List<User> findLoginCandidates(@Param("email") String email,
        @Param("emailEntries") Collection<String> emailEntries,
        @Param("phoneEntries") Collection<String> phoneEntries,
        @Param("forms") Collection<String> forms, @Param("indexed") boolean indexed, Limit limit);

    /* ---------- Rich fetch for mapping a single user (roles + profiles) ---------- */
  
    @EntityGraph(attributePaths = {
        "userRoles", "userRoles.role",
        "patientProfile"
    })
    @Query("select u from User u where u.id = :id and u.isDeleted = false")
    Optional<User> findByIdWithRolesAndProfiles(@Param("id") UUID id);

    /* ---------- OIDC / Keycloak identity link ---------- */
    Optional<User> findByKeycloakSubject(String keycloakSubject);

    /* Keep this for places you already use it */
    @EntityGraph(attributePaths = { "userRoles", "userRoles.role" })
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
    String DIRECTORY_CONTACT_VISIBLE = """
        ( :contactSearch = true
          OR ( EXISTS (SELECT 1 FROM Staff sv WHERE sv.user = u)
               AND NOT EXISTS (SELECT 1 FROM Patient pv WHERE pv.user = u) ) )
        """;

    /** A row the directory search matches through its index (V532): see {@link UserDirectoryTerms}. */
    String DIRECTORY_ROW_INDEXED = "(:#{#terms.indexed} = true AND u.searchIndexKeyId IS NOT NULL)";

    /** A row the directory search matches on its columns: every row while no index key is configured. */
    String DIRECTORY_ROW_PLAIN = "(:#{#terms.indexed} = false OR u.searchIndexKeyId IS NULL)";

    /*
     * QA D198 (above) decides WHOSE contacts are matched; this decides HOW a row is matched.
     *
     * A row that is not indexed (every row while no index key is configured) is matched as it always
     * was: the typed text anywhere in the first or last name, the username, the e-mail address, and its
     * digits anywhere in the phone number.
     *
     * An indexed row is matched through its index, because its columns may be encrypted: every word of
     * the typed name must be a word of the account's name or the start of one (name search tokens, at
     * most three words, any order), the username as before, and the e-mail address or the phone number
     * only when it is typed whole (its blind-index entry). A fragment of an address or of a number no
     * longer finds an indexed account.
     */
    /**
     * QA R101-01: the staff name as a plain row's search compares it, folded as {@code PatientMatchKeys} folds a
     * name (lower case, accents removed), so "kabore" finds "Kaboré" and "EMILIE" finds "Émilie". The typed
     * side is {@code :namePattern} ({@link com.example.hms.utility.PatientMatchKeys#textContainsPattern}), its
     * LIKE wildcards escaped. An indexed row's name tokens are folded already ({@code UserSearchIndex}).
     */
    String FOLDED_FIRST_NAME = PatientRepository.NFC_FOLD_OPEN + "COALESCE(u.firstName, '')" + PatientRepository.NFC_FOLD_CLOSE;
    /** The last name, folded as {@link #FOLDED_FIRST_NAME}. */
    String FOLDED_LAST_NAME = PatientRepository.NFC_FOLD_OPEN + "COALESCE(u.lastName, '')" + PatientRepository.NFC_FOLD_CLOSE;
    /**
     * QA (2026-12-16 Lows): the full name, first then last, folded as {@link #FOLDED_FIRST_NAME}. "Awa Traoré"
     * found nobody: it is in neither name alone. The patient search compares both orders too
     * ({@code PatientRepository.NAME_MATCH_ESCAPED}).
     */
    String FOLDED_FIRST_LAST_NAME = PatientRepository.NFC_FOLD_OPEN
        + "CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))" + PatientRepository.NFC_FOLD_CLOSE;
    /** The full name, last then first, folded as {@link #FOLDED_FIRST_NAME}. */
    String FOLDED_LAST_FIRST_NAME = PatientRepository.NFC_FOLD_OPEN
        + "CONCAT(COALESCE(u.lastName, ''), ' ', COALESCE(u.firstName, ''))" + PatientRepository.NFC_FOLD_CLOSE;

    String DIRECTORY_SEARCH_FILTERS = """
          AND ( :name IS NULL
                OR ( """ + DIRECTORY_ROW_PLAIN + """
                     AND (""" + " " + FOLDED_FIRST_NAME + " LIKE :namePattern ESCAPE '\\'"
        + " OR " + FOLDED_LAST_NAME + " LIKE :namePattern ESCAPE '\\'"
        + " OR " + FOLDED_FIRST_LAST_NAME + " LIKE :namePattern ESCAPE '\\'"
        + " OR " + FOLDED_LAST_FIRST_NAME + " LIKE :namePattern ESCAPE '\\' ) )" + """
                OR ( """ + DIRECTORY_ROW_INDEXED + """
                     AND :#{#terms.words} > 0
                     AND EXISTS (SELECT 1 FROM UserSearchToken t1
                                 WHERE t1.userId = u.id AND t1.token IN :#{#terms.word1})
                     AND ( :#{#terms.words} < 2
                           OR EXISTS (SELECT 1 FROM UserSearchToken t2
                                      WHERE t2.userId = u.id AND t2.token IN :#{#terms.word2}) )
                     AND ( :#{#terms.words} < 3
                           OR EXISTS (SELECT 1 FROM UserSearchToken t3
                                      WHERE t3.userId = u.id AND t3.token IN :#{#terms.word3}) ) )
                OR ( """ + DIRECTORY_CONTACT_VISIBLE + """
                     AND ( LOWER(u.username) LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                           OR u.emailBidx IN :#{#terms.nameAsEmail}
                           OR u.phoneE164Bidx IN :#{#terms.nameAsPhone}
                           OR ( """ + DIRECTORY_ROW_PLAIN + """
                                AND ( LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', cast(:name AS string), '%'))
                                      OR ( :phoneDigits IS NOT NULL
                                           AND u.phoneNumber LIKE CONCAT('%', cast(:phoneDigits AS string), '%') ) ) ) ) )
              )
          AND ( :email IS NULL
                OR ( """ + DIRECTORY_CONTACT_VISIBLE + """
                     AND ( u.emailBidx IN :#{#terms.emailFilter}
                           OR ( """ + DIRECTORY_ROW_PLAIN + """
                                AND LOWER(u.email) LIKE LOWER(CONCAT('%', cast(:email AS string), '%')) ) ) )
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

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS)
    Page<User> searchUsersIndexed(@Param("terms") UserDirectoryTerms terms,
                                  @Param("name") String name,
                                  @Param("namePattern") String namePattern,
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
     * The typed name, or {@code null} when nothing but spaces was typed: a blank name is no filter on any row
     * (review of #1675; the plain rows compared it with a {@code null} pattern and were all left out).
     */
    static String directoryName(String name) {
        return name == null || name.isBlank() ? null : name;
    }

    /** {@link #searchUsersIndexed} with what the typed name and e-mail filter are looked up by. */
    @SuppressWarnings("java:S107")
    default Page<User> searchUsers(String name, String phoneDigits, String role, String email, boolean contactSearch,
            boolean includeDeleted, boolean onlyDeleted, boolean scoped, Collection<UUID> hospitalIds,
            Pageable pageable) {
        String typedName = directoryName(name);
        return searchUsersIndexed(UserDirectoryTerms.of(typedName, email), typedName,
            com.example.hms.utility.PatientMatchKeys.textContainsPattern(typedName), phoneDigits, role, email,
            contactSearch, includeDeleted, onlyDeleted, scoped, hospitalIds, pageable);
    }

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
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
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
     *
     * <p>QA r112 R112-05: when scoped, the staff row or the role must be at one of
     * the caller's hospitals. A patient of hospital A who works at hospital B used
     * to be listed in A's directory as a colleague, telling A's administrator who
     * is a patient there; at A they are a patient account like any other.
     */
    String DIRECTORY_STAFF_ONLY = """
          AND ( EXISTS (SELECT 1 FROM Staff sd WHERE sd.user = u
                        AND (:scoped = false OR sd.hospital.id IN :hospitalIds))
                OR EXISTS (SELECT 1 FROM UserRoleHospitalAssignment sa JOIN sa.role sr
                           WHERE sa.user = u AND UPPER(sr.code) NOT IN ('ROLE_PATIENT', 'PATIENT')
                             AND (:scoped = false OR sa.hospital.id IN :hospitalIds)) )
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

    /**
     * Of {@code ids}, the accounts holding at least one active role assignment: the ones a
     * support session can be opened for (it acts through one active role of the account).
     */
    @Query("SELECT DISTINCT a.user.id FROM UserRoleHospitalAssignment a WHERE a.user.id IN :ids "
        + "AND a.active = true AND a.role.code IS NOT NULL AND TRIM(a.role.code) <> ''")
    java.util.Set<UUID> findDirectoryIdsWithActiveRole(@Param("ids") Collection<UUID> ids);

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY
        + " AND u.isActive = true AND EXISTS (SELECT 1 FROM UserRoleHospitalAssignment live "
        + "WHERE live.user = u AND live.active = true AND UPPER(live.role.code) NOT IN ('PATIENT','ROLE_PATIENT') AND (:scoped = false OR live.hospital.id IN :hospitalIds))")
    Page<User> findLiveChatRecipients(@Param("scoped") boolean scoped,
        @Param("hospitalIds") Collection<UUID> hospitalIds, @Param("includeDeleted") boolean includeDeleted,
        @Param("onlyDeleted") boolean onlyDeleted, Pageable pageable);

    /** {@link #findAllPaged} for a non-administrator: staff accounts only (QA D430). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY)
    Page<User> findStaffDirectoryPaged(@Param("scoped") boolean scoped,
                                       @Param("hospitalIds") Collection<UUID> hospitalIds,
                                       @Param("includeDeleted") boolean includeDeleted,
                                       @Param("onlyDeleted") boolean onlyDeleted,
                                       Pageable pageable);

    /** {@link #searchUsers} for a non-administrator: staff accounts only (QA D430). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchStaffDirectoryIndexed(@Param("terms") UserDirectoryTerms terms,
                                           @Param("name") String name,
                                           @Param("namePattern") String namePattern,
                                    @Param("phoneDigits") String phoneDigits,
                                    @Param("role") String role,
                                    @Param("email") String email,
                                    @Param("contactSearch") boolean contactSearch,
                                    @Param("includeDeleted") boolean includeDeleted,
                                    @Param("onlyDeleted") boolean onlyDeleted,
                                    @Param("scoped") boolean scoped,
                                    @Param("hospitalIds") Collection<UUID> hospitalIds,
                                    Pageable pageable);

    /** {@link #searchStaffDirectoryIndexed} with what the typed name and e-mail filter are looked up by. */
    @SuppressWarnings("java:S107")
    default Page<User> searchStaffDirectory(String name, String phoneDigits, String role, String email, boolean contactSearch,
            boolean includeDeleted, boolean onlyDeleted, boolean scoped, Collection<UUID> hospitalIds,
            Pageable pageable) {
        String typedName = directoryName(name);
        return searchStaffDirectoryIndexed(UserDirectoryTerms.of(typedName, email), typedName,
            com.example.hms.utility.PatientMatchKeys.textContainsPattern(typedName), phoneDigits, role, email, contactSearch,
            includeDeleted, onlyDeleted, scoped, hospitalIds, pageable);
    }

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
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STATUS)
    Page<User> findAllPagedByStatus(@Param("includeDeleted") boolean includeDeleted,
                                    @Param("onlyDeleted") boolean onlyDeleted,
                                    @Param("scoped") boolean scoped,
                                    @Param("hospitalIds") Collection<UUID> hospitalIds,
                                    @Param("directoryStatus") String directoryStatus,
                                    Pageable pageable);

    /** {@link #findStaffDirectoryPaged} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_STAFF_ONLY + DIRECTORY_STATUS)
    Page<User> findStaffDirectoryPagedByStatus(@Param("scoped") boolean scoped,
                                               @Param("hospitalIds") Collection<UUID> hospitalIds,
                                               @Param("includeDeleted") boolean includeDeleted,
                                               @Param("onlyDeleted") boolean onlyDeleted,
                                               @Param("directoryStatus") String directoryStatus,
                                               Pageable pageable);

    /** {@link #searchUsers} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STATUS)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchUsersByStatusIndexed(@Param("terms") UserDirectoryTerms terms,
                                          @Param("name") String name,
                                          @Param("namePattern") String namePattern,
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

    /** {@link #searchUsersByStatusIndexed} with what the typed name and e-mail filter are looked up by. */
    @SuppressWarnings("java:S107")
    default Page<User> searchUsersByStatus(String name, String phoneDigits, String role, String email, boolean contactSearch,
            boolean includeDeleted, boolean onlyDeleted, boolean scoped, Collection<UUID> hospitalIds,
            String directoryStatus, Pageable pageable) {
        String typedName = directoryName(name);
        return searchUsersByStatusIndexed(UserDirectoryTerms.of(typedName, email), typedName,
            com.example.hms.utility.PatientMatchKeys.textContainsPattern(typedName), phoneDigits, role, email, contactSearch,
            includeDeleted, onlyDeleted, scoped, hospitalIds, directoryStatus, pageable);
    }

    /** {@link #searchStaffDirectory} narrowed to one directory status (QA D6302). */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patientProfile"})
    @Query(value = "SELECT u FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY
        + DIRECTORY_STATUS,
        countQuery = "SELECT COUNT(u) FROM User u " + DIRECTORY_VISIBLE + DIRECTORY_SEARCH_FILTERS + DIRECTORY_STAFF_ONLY
        + DIRECTORY_STATUS)
    @SuppressWarnings("java:S107") // JPQL search: one bind parameter per filter, mirrors searchUsers
    Page<User> searchStaffDirectoryByStatusIndexed(@Param("terms") UserDirectoryTerms terms,
                                                   @Param("name") String name,
                                                   @Param("namePattern") String namePattern,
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

    /** {@link #searchStaffDirectoryByStatusIndexed} with what the typed name and e-mail filter are looked up by. */
    @SuppressWarnings("java:S107")
    default Page<User> searchStaffDirectoryByStatus(String name, String phoneDigits, String role, String email, boolean contactSearch,
            boolean includeDeleted, boolean onlyDeleted, boolean scoped, Collection<UUID> hospitalIds,
            String directoryStatus, Pageable pageable) {
        String typedName = directoryName(name);
        return searchStaffDirectoryByStatusIndexed(UserDirectoryTerms.of(typedName, email), typedName,
            com.example.hms.utility.PatientMatchKeys.textContainsPattern(typedName), phoneDigits, role, email, contactSearch,
            includeDeleted, onlyDeleted, scoped, hospitalIds, directoryStatus, pageable);
    }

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

    /** The accounts a text names as a username, an e-mail address or a phone number; the username's first. */
    @Query("select u from User u where lower(u.username) = lower(CAST(:username AS string)) or " + EMAIL_IS
        + " or " + PHONE_IS
        + " order by case when lower(u.username) = lower(CAST(:username AS string)) then 0 else 1 end, u.id")
    @SuppressWarnings("java:S107") // one bind parameter per identifier and its index entries
    List<User> findByUsernameOrEmailOrPhoneEntry(@Param("username") String username, @Param("email") String email,
                                                 @Param("emailEntries") Collection<String> emailEntries,
                                                 @Param("phone") String phone,
                                                 @Param("phoneEntries") Collection<String> phoneEntries,
                                                 @Param("indexed") boolean indexed, Limit limit);

    /**
     * The first account one of these names: its username (case aside), its e-mail address or its phone
     * number. An account whose username it is comes before one it names otherwise. A {@code null} names
     * nothing.
     */
    default Optional<User> findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(
        String username, String email, String phoneNumber
    ) {
        return findByUsernameOrEmailOrPhoneEntry(username, email, UserSearchIndex.emailEntries(email), phoneNumber,
            UserSearchIndex.phoneEntries(phoneNumber), UserSearchIndex.indexed(), Limit.of(1)).stream().findFirst();
    }

    /**
     * Null-safe identity lookup for phone-first (email-less) registrations.
     * NEVER pass a null email to the 3-way variant above — Spring Data rewrites
     * a null argument into an {@code email IS NULL} predicate, which matches
     * EVERY email-less user in the system.
     */
    default Optional<User> findFirstByUsernameIgnoreCaseOrPhoneNumber(String username, String phoneNumber) {
        return findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(username, null, phoneNumber);
    }

    @Query("select (count(u) > 0) from User u where " + PHONE_IS)
    boolean existsByPhoneEntry(@Param("phone") String phone, @Param("phoneEntries") Collection<String> phoneEntries,
                               @Param("indexed") boolean indexed);

    default Boolean existsByPhoneNumber(String phone) {
        return existsByPhoneEntry(phone, UserSearchIndex.phoneEntries(phone), UserSearchIndex.indexed());
    }


    /** The account behind an activation link's token (the stored form: see {@code ActivationTokens}). */
    Optional<User> findByActivationToken(String activationToken);

    /**
     * The analytics' account total. With a hospital: the undeleted accounts holding an active assignment
     * there, whatever the role. With a null hospital: every account, the figure the page always showed.
     */
    @Query("""
        SELECT COUNT(u) FROM User u
        WHERE :hospitalId IS NULL OR (u.isDeleted = false AND EXISTS (
            SELECT 1 FROM UserRoleHospitalAssignment a
            WHERE a.user = u AND a.active = true AND a.hospital.id = :hospitalId))
        """)
    long countForAnalytics(@Param("hospitalId") UUID hospitalId);
}
