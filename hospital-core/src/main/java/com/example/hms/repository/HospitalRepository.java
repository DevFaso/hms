package com.example.hms.repository;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.model.Hospital;
import com.example.hms.utility.PatientMatchKeys;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface HospitalRepository extends JpaRepository<Hospital, UUID> {

    /**
     * The clinical predicate (provider plan AC-11): a hospital, never a
     * pharmacy or laboratory. Concatenated into every clinical query, with the
     * fully-qualified enum literal JPQL needs; padded with a space on each
     * side, so it splices between two text blocks as safely as into a string.
     */
    String CLINICAL_ONLY = " h.facilityType = com.example.hms.enums.FacilityType.HOSPITAL ";

    /**
     * QA R101-01: a typed hospital search finds a name, a city or a state whatever its accents ("segou" finds
     * "Ségou", "BOBO" finds "Bobo-Dioulasso"). Each column is folded as {@code PatientMatchKeys} folds a name
     * (lower case, accents removed) and compared with a pattern bound by
     * {@link PatientMatchKeys#textContainsPattern}, its
     * LIKE wildcards escaped, so a typed {@code %} or {@code _} is matched as written.
     */
    String LIKE_ESCAPED = " ESCAPE '\\'";
    /** The name, folded: the expression the V684 index is built on. */
    String FOLDED_NAME = PatientRepository.NFC_FOLD_OPEN + "h.name" + PatientRepository.NFC_FOLD_CLOSE;
    /** The code, folded; a missing code is compared as empty. */
    String FOLDED_CODE = PatientRepository.NFC_FOLD_OPEN + "COALESCE(CAST(h.code AS string), '')"
        + PatientRepository.NFC_FOLD_CLOSE;
    /** The city, folded; a missing city is compared as empty. */
    String FOLDED_CITY = PatientRepository.NFC_FOLD_OPEN + "COALESCE(CAST(h.city AS string), '')"
        + PatientRepository.NFC_FOLD_CLOSE;
    /** The state, folded; a missing state is compared as empty. */
    String FOLDED_STATE = PatientRepository.NFC_FOLD_OPEN + "COALESCE(CAST(h.state AS string), '')"
        + PatientRepository.NFC_FOLD_CLOSE;

    @Query("SELECT h FROM Hospital h WHERE LOWER(h.name) = LOWER(CAST(:identifier AS string)) OR LOWER(h.code) = LOWER(CAST(:identifier AS string)) OR LOWER(h.email) = LOWER(CAST(:identifier AS string))")
    java.util.Optional<Hospital> findByNameOrCodeOrEmail(@Param("identifier") String identifier);

    /** All hospital IDs whose lifecycle state matches one of the given states (MVP-c batch). */
    @Query("SELECT h.id FROM Hospital h WHERE h.lifecycleState IN :states")
    List<UUID> findIdsByLifecycleStateIn(@Param("states") Collection<HospitalLifecycleState> states);

    /** What a refused member of staff is told about their hospital: its name, state and suspension reason. */
    interface LifecycleNotice {
        String getName();

        HospitalLifecycleState getLifecycleState();

        String getSuspensionReason();
    }

    @Query("SELECT h.name AS name, h.lifecycleState AS lifecycleState, h.suspensionReason AS suspensionReason"
        + " FROM Hospital h WHERE h.id = :id")
    java.util.Optional<LifecycleNotice> findLifecycleNoticeById(@Param("id") UUID id);

    /**
     * QA D285: the duplicate check ignores case, surrounding blanks and a
     * blank-versus-missing zip code, so "  clinique X " is the same hospital
     * as "Clinique X".
     */
    @Query("""
        select count(h) > 0 from Hospital h
        where lower(trim(h.name)) = lower(trim(cast(:name as string)))
          and coalesce(trim(h.zipCode), '') = coalesce(trim(cast(:zipCode as string)), '')
        """)
    boolean existsByNameIgnoreCaseAndZipCode(@Param("name") String name, @Param("zipCode") String zipCode);

    /**
     * Hospital search backing the hospital pickers (the super-admin scope chip, the bed board's ward
     * target, the nursing-note and ADT-intake pickers, all through {@code GET /super-admin/hospitals/search}).
     *
     * <p>QA R108-02: the typed text is found anywhere in the name or the code, accents and letter case
     * ignored, as the portal's {@code textMatches} finds it in a list it already holds: « yalgado » finds
     * « Centre Hospitalier Yalgado », « hrf » finds the hospital coded HRF-01. It was a prefix match on the
     * name alone ({@code folded(name) LIKE 'memo%'}), kept for the V684 folded-name index, so a picker found
     * a hospital only by the first word of its full name. A contains match cannot use that B-tree index; a
     * clinical network holds tens of hospitals, not the 10k tenants the index was sized for, and the
     * query stays capped at the picker's page.</p>
     *
     * <p>{@code city} / {@code state} are matched the same way (substring).</p>
     *
     * <p><b>Postgres NULL-bind workaround.</b> All String parameters are
     * wrapped in {@code CAST(:p AS string)} so Postgres can type-infer the
     * placeholder when the caller passes {@code null}. Without the cast,
     * {@code lower('%' || ? || '%')} with {@code ?} bound as {@code SQL NULL}
     * resolves to {@code bytea} on Postgres and fails parse-time with
     * {@code ERROR: function lower(bytea) does not exist} — the same UAT
     * 500 that hit {@code LabTestDefinitionRepository.search}. H2 is more
     * lenient. Same pattern as {@code UserRepository#searchByCriteria} and
     * {@code findAllWithDepartments} below.</p>
     *
     * <p>Clinical hospitals only (provider plan AC-11): a pharmacy or
     * laboratory is not a scope a hospital page picks.</p>
     */
    default Slice<Hospital> searchHospitals(String name, String city, String state, Boolean active,
                                            Pageable pageable) {
        return searchHospitalsByPattern(PatientMatchKeys.textContainsPattern(name),
            PatientMatchKeys.textContainsPattern(city), PatientMatchKeys.textContainsPattern(state), active,
            pageable);
    }

    /** {@link #searchHospitals}: the typed name found in the name or the code, the city and state in theirs. */
    @Query("SELECT h FROM Hospital h LEFT JOIN FETCH h.organization WHERE "
            + "(CAST(:namePattern AS string) IS NULL OR " + FOLDED_NAME + " LIKE :namePattern" + LIKE_ESCAPED
            + " OR " + FOLDED_CODE + " LIKE :namePattern" + LIKE_ESCAPED + ") AND "
            + "(CAST(:cityPattern AS string) IS NULL OR " + FOLDED_CITY
            + " LIKE :cityPattern" + LIKE_ESCAPED + ") AND "
            + "(CAST(:statePattern AS string) IS NULL OR " + FOLDED_STATE
            + " LIKE :statePattern" + LIKE_ESCAPED + ") AND "
            + "(:active IS NULL OR h.active = :active) AND"
            + CLINICAL_ONLY
            + "ORDER BY LOWER(h.name)")
    Slice<Hospital> searchHospitalsByPattern(@Param("namePattern") String namePattern,
                                             @Param("cityPattern") String cityPattern,
                                             @Param("statePattern") String statePattern,
                                             @Param("active") Boolean active,
                                             Pageable pageable);

    Optional<Hospital> findByCodeIgnoreCase(String code);

    /**
     * QA r65 D2500: whether this hospital has ever been given an invoice
     * number. Its code prefixes every number, so the code is the
     * super-admin's to change only until the first one is allocated.
     */
    @Query("SELECT COUNT(s) > 0 FROM InvoiceNumberSequence s WHERE s.hospitalId = :hospitalId")
    boolean hasAllocatedInvoiceNumber(@Param("hospitalId") UUID hospitalId);

    /**
     * Platform admin rules 2026-11-20, rule 3: whether this hospital has priced
     * anything: a price-list item, a retired one included. With
     * {@link #hasInvoice} it locks the hospital's currency
     * ({@code HospitalServiceImpl.applyLocale}), because every one of those
     * amounts is a whole number in that currency.
     */
    @Query("SELECT COUNT(pli) > 0 FROM PriceListItem pli WHERE pli.hospitalId = :hospitalId")
    boolean hasPriceListItem(@Param("hospitalId") UUID hospitalId);

    /** Rule 3, the other half: whether this hospital has any invoice, a draft included. */
    @Query("SELECT COUNT(bi) > 0 FROM BillingInvoice bi WHERE bi.hospital.id = :hospitalId")
    boolean hasInvoice(@Param("hospitalId") UUID hospitalId);

    Optional<Hospital> findByNameIgnoreCase(String hospitalName);

    Optional<Hospital> findByName(String name);

    /*
     * Lists, counts and KPIs are CLINICAL by default (provider plan AC-11): a
     * pharmacy or laboratory row is never a "hospital" there. A new list or
     * count that must also return providers says so in its name
     * (...AnyFacilityType, ...ByFacilityType). A clinical destination named
     * by id reads findClinicalById (below); the plain by-id reads see every
     * type and each caller is recorded with its reason. A clinical destination
     * named by name or code reads a findClinicalBy... finder (below); the plain
     * name and code lookups see every type. HospitalRepositoryCallerCoverageTest holds
     * every caller of an unfiltered list, count, lookup or by-id read to a
     * recorded reason.
     */

    /** Every clinical hospital: the super-admin's global scope, platform KPIs. */
    @Query("SELECT h FROM Hospital h WHERE " + CLINICAL_ONLY)
    List<Hospital> findAllHospitals();

    /** QA D4317 class: the active staff assignments of one hospital. */
    @Query("SELECT COUNT(a) FROM UserRoleHospitalAssignment a WHERE a.hospital.id = :hospitalId AND a.active = true")
    long countActiveStaffAssignments(@Param("hospitalId") UUID hospitalId);

    /** Dashboard count: clinical hospitals. */
    @Query("SELECT COUNT(h) FROM Hospital h WHERE " + CLINICAL_ONLY)
    long countHospitals();

    /** Dashboard count: active clinical hospitals. */
    @Query("SELECT COUNT(h) FROM Hospital h WHERE h.active = true AND " + CLINICAL_ONLY)
    long countActiveHospitals();

    /** B1: the laboratories a clinician may route an order to — every active hospital, by name. */
    List<Hospital> findByActiveTrueAndLifecycleStateOrderByNameAsc(com.example.hms.enums.HospitalLifecycleState lifecycleState);

    /**
     * The facility row, locked for a state change (provider onboarding and
     * the lifecycle restore). Every provider transition takes this lock
     * first, so a verify, a reject, a revoke, a resubmit and a restore of one
     * provider are serialised and each re-reads the state the last one left.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM Hospital h WHERE h.id = :id")
    Optional<Hospital> findByIdForUpdate(@Param("id") UUID id);

    /**
     * QA D1121 (round 20): the hospital's time-zone id (its organisation's),
     * read as a plain value. A card writer runs outside any persistence
     * context (open-in-view is off and the CDS hooks are not transactional),
     * so loading the {@link Hospital} and walking to its LAZY organisation
     * threw {@code LazyInitializationException} and every time-stamped BPA
     * card was dropped. This projection reads no association, so it works
     * with or without an open session. Empty when the hospital is unknown or
     * names no zone.
     */
    @Query("SELECT COALESCE(h.timeZone, o.defaultTimezone) FROM Hospital h LEFT JOIN h.organization o WHERE h.id = :id")
    Optional<String> findTimezoneIdById(@Param("id") UUID id);

    /**
     * The requireClinicalHospital rule (provider plan AC-11, item 4): a
     * hospital by id, for any request-supplied CLINICAL destination (a
     * booking, an admission, an order, a referral, a registration...). A
     * pharmacy or laboratory row is not found, so the caller gets exactly the
     * answer an unknown id gets at that site. A plain findById of a hospital
     * is a recorded exception in HospitalRepositoryCallerCoverageTest.
     */
    @Query("SELECT h FROM Hospital h WHERE h.id = :id"
        + " AND " + CLINICAL_ONLY)
    Optional<Hospital> findClinicalById(@Param("id") UUID id);

    /** A clinical destination named by its exact name, any case (requireClinicalHospital, AC-11). */
    @Query("SELECT h FROM Hospital h WHERE LOWER(h.name) = LOWER(CAST(:name AS string))"
        + " AND " + CLINICAL_ONLY)
    Optional<Hospital> findClinicalByNameIgnoreCase(@Param("name") String name);

    /** A clinical destination named by its exact name (requireClinicalHospital, AC-11). */
    @Query("SELECT h FROM Hospital h WHERE h.name = :name"
        + " AND " + CLINICAL_ONLY)
    Optional<Hospital> findClinicalByName(@Param("name") String name);

    /** A clinical destination named by its code, any case (requireClinicalHospital, AC-11). */
    @Query("SELECT h FROM Hospital h WHERE LOWER(h.code) = LOWER(CAST(:code AS string))"
        + " AND " + CLINICAL_ONLY)
    Optional<Hospital> findClinicalByCodeIgnoreCase(@Param("code") String code);

    /** A clinical destination named by its name, code or email, any case (requireClinicalHospital, AC-11). */
    @Query("SELECT h FROM Hospital h WHERE (LOWER(h.name) = LOWER(CAST(:identifier AS string)) OR LOWER(h.code) = LOWER(CAST(:identifier AS string))"
        + " OR LOWER(h.email) = LOWER(CAST(:identifier AS string))) AND " + CLINICAL_ONLY)
    Optional<Hospital> findClinicalByNameOrCodeOrEmail(@Param("identifier") String identifier);

    /* Organization-related queries */
    /**
     * Clinical hospitals with no organisation: the input of the two boot jobs
     * that attach such rows to an organisation and seed its policies. A
     * provider facility (PHARMACY, LABORATORY) is never returned, so it is
     * never attached to a hospital organisation (provider plan AC-11).
     */
    @Query("SELECT h FROM Hospital h WHERE h.organization IS NULL"
        + " AND " + CLINICAL_ONLY)
    List<Hospital> findByOrganizationIsNull();

    /** An organisation's clinical hospitals, by name. */
    @Query("SELECT h FROM Hospital h WHERE h.organization.id = :organizationId AND " + CLINICAL_ONLY + " ORDER BY h.name ASC")
    List<Hospital> findByOrganizationIdOrderByNameAsc(@Param("organizationId") UUID organizationId);

    @Query("""
      SELECT DISTINCT h FROM Hospital h
      LEFT JOIN FETCH h.departments d
      LEFT JOIN FETCH d.headOfDepartment hod
      LEFT JOIN FETCH hod.user u
      WHERE (:activeOnly IS NULL OR h.active = :activeOnly)
    AND""" + CLINICAL_ONLY + """
    AND (
      CAST(:hospitalPattern AS string) IS NULL OR
    """ + FOLDED_NAME + " LIKE :hospitalPattern" + LIKE_ESCAPED
        + " OR " + PatientRepository.NFC_FOLD_OPEN + "CAST(h.code AS string)" + PatientRepository.NFC_FOLD_CLOSE
        + " LIKE :hospitalPattern" + LIKE_ESCAPED
        + " OR " + FOLDED_CITY + " LIKE :hospitalPattern" + LIKE_ESCAPED + ")")
    List<Hospital> findAllWithDepartmentsByPattern(@Param("hospitalPattern") String hospitalPattern,
                                                   @Param("activeOnly") Boolean activeOnly);

    /** The hospitals with their departments, narrowed to a typed name, code or city (accents ignored). */
    default List<Hospital> findAllWithDepartments(String hospitalQuery, Boolean activeOnly) {
        return findAllWithDepartmentsByPattern(PatientMatchKeys.textContainsPattern(hospitalQuery), activeOnly);
    }

    /**
     * The hospital list's filters (organisation, unassigned, city, state) and
     * its order, after a facility-type condition: written once for
     * {@link #findAllForFilters} (clinical) and
     * {@link #findAllForFiltersByFacilityType} (the super-admin's filter).
     */
    String HOSPITAL_LIST_FILTERS = " " + """
        AND (:organizationId IS NULL OR h.organization.id = :organizationId)
        AND (:unassignedOnly IS NULL OR :unassignedOnly = false OR h.organization IS NULL)
        """
        // Plain strings: a text block strips the trailing space of "OR ".
        + " AND (CAST(:cityPattern AS string) IS NULL OR " + FOLDED_CITY + " LIKE :cityPattern" + LIKE_ESCAPED + ")"
        + " AND (CAST(:statePattern AS string) IS NULL OR " + FOLDED_STATE + " LIKE :statePattern" + LIKE_ESCAPED + ")"
        + " ORDER BY LOWER(CAST(h.name AS string))";

    @Query("SELECT h FROM Hospital h WHERE" + CLINICAL_ONLY + HOSPITAL_LIST_FILTERS)
    List<Hospital> findAllForFiltersByPattern(@Param("organizationId") UUID organizationId,
                                              @Param("unassignedOnly") Boolean unassignedOnly,
                                              @Param("cityPattern") String cityPattern,
                                              @Param("statePattern") String statePattern);

    /** The clinical hospital list, narrowed to a typed city and state (accents ignored). */
    default List<Hospital> findAllForFilters(UUID organizationId, Boolean unassignedOnly, String city, String state) {
        return findAllForFiltersByPattern(organizationId, unassignedOnly, PatientMatchKeys.textContainsPattern(city),
            PatientMatchKeys.textContainsPattern(state));
    }

    /**
     * {@link #findAllForFilters} for one facility type the caller names: the
     * super-admin's explicit {@code facilityType} filter on the hospital list
     * (provider plan AC-11, "super-admin views take an explicit facilityType
     * filter"). NOT clinical-only: it returns PHARMACY or LABORATORY rows when
     * asked. Its only caller refuses anyone but a verified super-admin first.
     */
    @Query("SELECT h FROM Hospital h WHERE h.facilityType = :facilityType" + HOSPITAL_LIST_FILTERS)
    List<Hospital> findAllForFiltersByFacilityTypeAndPattern(@Param("facilityType") FacilityType facilityType,
                                                             @Param("organizationId") UUID organizationId,
                                                             @Param("unassignedOnly") Boolean unassignedOnly,
                                                             @Param("cityPattern") String cityPattern,
                                                             @Param("statePattern") String statePattern);

    /** {@link #findAllForFilters} for one facility type, as the super-admin's filter asks. */
    default List<Hospital> findAllForFiltersByFacilityType(FacilityType facilityType, UUID organizationId,
                                                           Boolean unassignedOnly, String city, String state) {
        return findAllForFiltersByFacilityTypeAndPattern(facilityType, organizationId, unassignedOnly,
            PatientMatchKeys.textContainsPattern(city), PatientMatchKeys.textContainsPattern(state));
    }

    /**
     * Whether a hospital other than {@code hospitalId} holds this DHIS2 organisation unit. Platform-wide
     * on purpose: a unit shared by two hospitals makes each export replace the other's figures. Answers
     * yes or no only, never which hospital.
     */
    boolean existsByDhis2OrgUnitUidAndIdNot(String dhis2OrgUnitUid, UUID hospitalId);
}
