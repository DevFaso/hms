package com.example.hms.repository;

import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.security.tenant.TenantContextAccessor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@link PatientIndexCandidates}: the statement is put together from the criteria that were asked,
 * always from fixed text and named parameters. Nothing typed is ever part of the text, and nothing
 * here logs.
 */
public class PatientIndexCandidatesImpl implements PatientIndexCandidates {

    /**
     * The caller's read scope, by the same rule as the {@code @tenantContext} of the repository
     * queries. It holds no state (it reads the request's hospital context), so it is not injected: a
     * repository test slice that does not declare the bean still starts.
     */
    private static final TenantContextAccessor SCOPE = new TenantContextAccessor();

    private static final String ONE_OF_ITS_TOKENS =
        "p.id IN (SELECT t.patientId FROM PatientSearchToken t WHERE t.token IN :word";

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    // S2077 is safe here: the text is put together from the constants of this class, and every
    // value is bound as a named parameter.
    @SuppressWarnings("java:S2077")
    public List<UUID> indexedCandidateIds(Lookup lookup, int limit) {
        Map<String, Object> arguments = new LinkedHashMap<>();
        List<String> conditions = new ArrayList<>();
        List<String> registration = registrationConditions(lookup, arguments);
        String from;
        String ending = "";
        if (!lookup.words().isEmpty()) {
            // From the tokens of the first word: the patients that hold it, and nobody else, are read.
            from = "PatientSearchToken t0 JOIN Patient p ON p.id = t0.patientId";
            conditions.add("t0.token IN :word0");
            for (int i = 0; i < lookup.words().size(); i++) {
                arguments.put("word" + i, lookup.words().get(i));
                if (i > 0) {
                    conditions.add(ONE_OF_ITS_TOKENS + i + ")");
                }
            }
            conditions.add(inScope(registration));
            // A patient holds a token once per kind and per key: grouped, each comes once. In id order,
            // which is the order the token index gives them in, so the database stops at the limit
            // instead of reading every holder of a common name first.
            ending = " GROUP BY p.id ORDER BY p.id";
        } else if (lookup.mrn() != null || lookup.mrnPattern() != null) {
            // From the registration: the record number is its column.
            from = "PatientHospitalRegistration r JOIN r.patient p";
            conditions.addAll(registration);
        } else {
            from = "Patient p";
            conditions.add(inScope(registration));
        }
        if (lookup.phones() != null) {
            conditions.add("(p.phonePrimarySub8Bidx IN :phones OR p.phoneSecondarySub8Bidx IN :phones)");
            arguments.put("phones", lookup.phones());
        }
        if (lookup.emails() != null) {
            conditions.add("p.emailBidx IN :emails");
            arguments.put("emails", lookup.emails());
        }
        if (lookup.phones() != null || lookup.emails() != null) {
            // A record of another organisation is never found by its numbers or its address.
            conditions.add(PatientContactMatch.OF_OWN_ORGANISATION_NAMED);
            arguments.put(PatientContactMatch.EVERY_ORGANISATION_PARAMETER, PatientContactMatch.everyOrganisation());
            arguments.put(PatientContactMatch.ACTING_HOSPITAL_PARAMETER, PatientContactMatch.actingHospital());
        }
        if (lookup.dob() != null) {
            conditions.add("CAST(p.dateOfBirth AS string) = :dob");
            arguments.put("dob", lookup.dob());
        }
        if (lookup.active() != null) {
            conditions.add("p.active = :active");
            arguments.put("active", lookup.active());
        }
        // The other two forms are not ordered: asked for an order, the database walked every registration
        // in that order rather than read the few that match. A patient two of whose registrations match
        // comes twice; the caller keeps each id once.
        String jpql = "SELECT p.id FROM " + from + " WHERE " + String.join(" AND ", conditions) + ending;
        TypedQuery<UUID> query = entityManager.createQuery(jpql, UUID.class);
        arguments.forEach(query::setParameter);
        return query.setMaxResults(limit).getResultList();
    }

    /**
     * What makes a registration {@code r} of patient {@code p} one the patient is read by: active, at
     * the hospital asked for, inside the caller's scope, and with the record number asked for. The
     * same rule as {@link PatientRepository#REGISTRATION_IN_SCOPE_OPEN}.
     */
    private static List<String> registrationConditions(Lookup lookup, Map<String, Object> arguments) {
        List<String> conditions = new ArrayList<>();
        conditions.add("r.active = true");
        if (lookup.hospitalId() != null) {
            conditions.add("r.hospital.id = :hospitalId");
            arguments.put("hospitalId", lookup.hospitalId());
        }
        if (!SCOPE.isGlobalView()) {
            conditions.add("((p.hospitalId IS NOT NULL AND p.hospitalId IN :scope)"
                + " OR (r.hospital.id IS NOT NULL AND r.hospital.id IN :scope))");
            Collection<UUID> scope = SCOPE.effectiveHospitalIdsOrNone();
            arguments.put("scope", scope);
        }
        // The record number: through its entries, and through the column too while the column can still
        // be compared (a row written before the index key was set has no entry yet).
        boolean columnReadable = RegistrationMrnIndex.columnReadable();
        if (lookup.mrn() != null) {
            arguments.put("mrnEntries", lookup.mrnEntries());
            if (columnReadable) {
                conditions.add("(r.mrnBidx IN :mrnEntries OR r.mrn = :mrn)");
                arguments.put("mrn", lookup.mrn());
            } else {
                conditions.add("r.mrnBidx IN :mrnEntries");
            }
        }
        if (lookup.mrnPattern() != null) {
            arguments.put("mrnTypedEntries", lookup.mrnTypedEntries());
            if (columnReadable) {
                conditions.add("(r.mrnBidx IN :mrnTypedEntries OR LOWER(r.mrn) LIKE :mrnPattern)");
                arguments.put("mrnPattern", lookup.mrnPattern());
            } else {
                conditions.add("r.mrnBidx IN :mrnTypedEntries");
            }
        }
        return conditions;
    }

    private static String inScope(List<String> registration) {
        return "EXISTS (SELECT 1 FROM PatientHospitalRegistration r WHERE r.patient = p AND "
            + String.join(" AND ", registration) + ")";
    }
}
