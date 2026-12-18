package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.util.UUID;

/**
 * Whose phone numbers and e-mail address a search may match: those of the patients of the caller's own
 * organisation, and nobody else's.
 *
 * <p>A hospital of another organisation than the patient's reads the contact details masked
 * ({@code ForeignOrganisationDemographics}); a search that found the record by one of them would confirm a value
 * its caller is not shown. So every query that compares a patient's phone number or e-mail address with a typed
 * value carries {@link #OF_OWN_ORGANISATION} next to the comparison (its named or Criteria form where the query is
 * built by hand): the contact of a record whose home organisation is not the caller's matches nothing, whole or in
 * part, through the columns or through the blind indexes. The name, the date of birth and the record number match
 * as before. {@code PatientContactMatchGuardTest} fails when a query compares a contact without it.
 *
 * <p>The home organisation is read as {@code PatientOrganisationBoundary} reads it: the organisation of the
 * record's home hospital today (a hospital outside any organisation is one of its own), else the organisation
 * stamped on a record with no home hospital. The caller is the hospital the request acts at
 * ({@link ActingScopeResolver#pinnedHospitalIdOrNull()}), as for the masking. It fails closed: with no acting
 * hospital no contact matches, except for a super-admin in global view and a patient reading their own records,
 * whose answers are not masked either.
 */
public final class PatientContactMatch {

    private static final String THIS = "T(com.example.hms.repository.PatientContactMatch)";
    private static final UUID NIL = new UUID(0L, 0L);

    private static final String OPEN = " = true OR EXISTS (SELECT 1 FROM Hospital contactCaller WHERE contactCaller.id = ";
    private static final String CLOSE = " AND ((p.hospitalId IS NOT NULL AND (p.hospitalId = contactCaller.id"
        + " OR EXISTS (SELECT 1 FROM Hospital contactHome WHERE contactHome.id = p.hospitalId"
        + " AND contactHome.organization = contactCaller.organization)))"
        + " OR (p.hospitalId IS NULL AND p.organizationId = contactCaller.organization.id))))";

    /**
     * JPQL, for a {@code @Query}: the patient {@code p} is of the caller's own organisation. Put next to every
     * comparison of {@code p}'s phone numbers or e-mail address, joined with {@code AND}.
     */
    public static final String OF_OWN_ORGANISATION = "(:#{" + THIS + ".everyOrganisation()}" + OPEN
        + ":#{" + THIS + ".actingHospital()}" + CLOSE;

    /** The parameter of {@link #OF_OWN_ORGANISATION_NAMED} that takes {@link #everyOrganisation()}. */
    public static final String EVERY_ORGANISATION_PARAMETER = "contactEveryOrganisation";
    /** The parameter of {@link #OF_OWN_ORGANISATION_NAMED} that takes {@link #actingHospital()}. */
    public static final String ACTING_HOSPITAL_PARAMETER = "contactActingHospital";

    /** {@link #OF_OWN_ORGANISATION} for a query put together by hand, with its two values as named parameters. */
    public static final String OF_OWN_ORGANISATION_NAMED = "(:" + EVERY_ORGANISATION_PARAMETER + OPEN
        + ":" + ACTING_HOSPITAL_PARAMETER + CLOSE;

    private PatientContactMatch() {
    }

    /** A super-admin in global view, or a patient reading their own records: no contact is masked for them. */
    public static boolean everyOrganisation() {
        ActingScope scope = ActingScopeResolver.currentScope();
        return scope instanceof ActingScope.Global || scope instanceof ActingScope.PatientOwned;
    }

    /** The hospital the request acts at; an id that names no hospital when it acts at none. */
    public static UUID actingHospital() {
        UUID acting = ActingScopeResolver.pinnedHospitalIdOrNull();
        return acting == null ? NIL : acting;
    }

    /**
     * {@link #OF_OWN_ORGANISATION} for a Criteria query.
     *
     * @param query the query (or subquery) the predicate is part of
     */
    public static Predicate ofOwnOrganisation(CriteriaBuilder cb, CommonAbstractCriteria query,
                                              From<?, Patient> patient) {
        if (everyOrganisation()) {
            return cb.conjunction();
        }
        Subquery<UUID> ofCaller = query.subquery(UUID.class);
        Root<Hospital> caller = ofCaller.from(Hospital.class);
        Subquery<UUID> ofHome = ofCaller.subquery(UUID.class);
        Root<Hospital> home = ofHome.from(Hospital.class);
        ofHome.select(home.get("id")).where(
            cb.equal(home.get("id"), patient.get("hospitalId")),
            cb.equal(home.get("organization"), caller.get("organization")));
        Predicate homeHospital = cb.and(cb.isNotNull(patient.get("hospitalId")),
            cb.or(cb.equal(patient.get("hospitalId"), caller.get("id")), cb.exists(ofHome)));
        Predicate stamped = cb.and(cb.isNull(patient.get("hospitalId")),
            cb.equal(patient.get("organizationId"), caller.get("organization").get("id")));
        ofCaller.select(caller.get("id")).where(cb.equal(caller.get("id"), actingHospital()),
            cb.or(homeHospital, stamped));
        return cb.exists(ofCaller);
    }
}
