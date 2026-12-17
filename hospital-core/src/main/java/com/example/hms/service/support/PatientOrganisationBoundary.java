package com.example.hms.service.support;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Which organisation a patient belongs to, and whether a hospital is inside it.
 *
 * <p>A patient's <b>home organisation</b> is the organisation of the hospital that first registered them
 * ({@link Patient#getHospitalId()}, read with that hospital's organisation today, so a hospital that joins an
 * organisation later brings its patients with it); a patient without one falls back to the organisation stamped on
 * the record. The home is read from the record only, never from its registrations, so removing or adding a
 * registration never moves it ({@link PatientHome}; V691 stored it on the records that had none). A record whose
 * home cannot be told is another organisation's for everyone. A hospital outside any organisation is an
 * organisation of its own.
 *
 * <p>Two rules read it:
 * <ul>
 *   <li>linking an existing patient to a hospital of the same organisation is the desk's ordinary step; across
 *       organisations it needs an identity match, the patient present and sharing open
 *       ({@code PatientHospitalRegistrationServiceImpl});</li>
 *   <li>a hospital of another organisation reads the patient's contact details masked
 *       ({@code ForeignOrganisationDemographics}).</li>
 * </ul>
 * The registration table stays what authorises a hospital to see the patient at all; this only says whose patient
 * it is. Every read is unscoped on purpose: the answer only ever narrows what a caller may do or see.
 */
@Component
public class PatientOrganisationBoundary {

    private static final String CACHE_PREFIX = PatientOrganisationBoundary.class.getName() + ":";
    private static final int MAX_IN_LIST = 1000;

    @PersistenceContext
    private EntityManager entityManager;

    /** The organisation of a hospital: its organisation's id, or its own id when it belongs to none. */
    @Transactional(readOnly = true)
    public UUID organisationOf(UUID hospitalId) {
        if (hospitalId == null) {
            return null;
        }
        return hospitalKeys(Set.of(hospitalId)).get(hospitalId);
    }

    /** Whether the patient's home organisation is the organisation of {@code hospital}. */
    @Transactional(readOnly = true)
    public boolean sameOrganisation(Patient patient, Hospital hospital) {
        if (patient == null || patient.getId() == null || hospital == null || hospital.getId() == null) {
            return false;
        }
        UUID callerKey = organisationOf(hospital.getId());
        UUID home = homeOrganisations(Set.of(patient.getId())).get(patient.getId());
        return home != null && home.equals(callerKey);
    }

    /**
     * The patients among {@code candidateIds} whose home organisation is not the organisation of
     * {@code actingHospitalId}. Ids that name no patient are ignored; a patient whose home cannot be told at all
     * counts as foreign. Cached for the request.
     */
    @Transactional(readOnly = true)
    public Set<UUID> foreignAmong(Collection<UUID> candidateIds, UUID actingHospitalId) {
        Set<UUID> foreign = new HashSet<>();
        if (candidateIds == null || candidateIds.isEmpty() || actingHospitalId == null) {
            return foreign;
        }
        UUID callerKey = organisationOf(actingHospitalId);
        Map<UUID, UUID> homes = homeOrganisations(new LinkedHashSet<>(candidateIds));
        homes.forEach((patientId, home) -> {
            if (home == null || !home.equals(callerKey)) {
                foreign.add(patientId);
            }
        });
        return foreign;
    }

    /**
     * Whether any patient registered at {@code actingHospitalId} has a home outside its organisation, or a home
     * that cannot be told from the record alone. While none has, no answer of this hospital needs looking at.
     * Cached for the request.
     */
    @Transactional(readOnly = true)
    public boolean mayHoldForeignPatients(UUID actingHospitalId) {
        if (actingHospitalId == null) {
            return false;
        }
        String key = CACHE_PREFIX + "mayHoldForeign:" + actingHospitalId;
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null && attrs.getAttribute(key, RequestAttributes.SCOPE_REQUEST) instanceof Boolean cached) {
            return cached;
        }
        UUID callerKey = organisationOf(actingHospitalId);
        Long count = entityManager.createQuery(
                "SELECT COUNT(r) FROM PatientHospitalRegistration r JOIN r.patient p"
                    + " LEFT JOIN Hospital home ON home.id = p.hospitalId"
                    + " LEFT JOIN home.organization homeOrg"
                    + " WHERE r.hospital.id = :hospitalId"
                    + " AND (home.id IS NULL OR COALESCE(homeOrg.id, home.id) <> :callerKey)", Long.class)
            .setParameter("hospitalId", actingHospitalId)
            .setParameter("callerKey", callerKey)
            .getSingleResult();
        boolean any = count != null && count > 0;
        if (attrs != null) {
            attrs.setAttribute(key, any, RequestAttributes.SCOPE_REQUEST);
        }
        return any;
    }

    /** patient id → home organisation key (null when none can be told), for the ids that name a patient. */
    private Map<UUID, UUID> homeOrganisations(Set<UUID> candidateIds) {
        Map<UUID, UUID> homeHospital = new HashMap<>();
        Map<UUID, UUID> stampedOrganisation = new HashMap<>();
        List<UUID> ids = new ArrayList<>(candidateIds);
        for (int start = 0; start < ids.size(); start += MAX_IN_LIST) {
            List<UUID> chunk = ids.subList(start, Math.min(start + MAX_IN_LIST, ids.size()));
            for (Object[] row : entityManager.createQuery(
                    "SELECT p.id, p.hospitalId, p.organizationId FROM Patient p WHERE p.id IN :ids", Object[].class)
                .setParameter("ids", chunk)
                .getResultList()) {
                UUID patientId = (UUID) row[0];
                homeHospital.put(patientId, (UUID) row[1]);
                stampedOrganisation.put(patientId, (UUID) row[2]);
            }
        }
        if (homeHospital.isEmpty()) {
            return Map.of();
        }
        Set<UUID> hospitals = new HashSet<>();
        homeHospital.values().stream().filter(Objects::nonNull).forEach(hospitals::add);
        Map<UUID, UUID> keys = hospitalKeys(hospitals);

        Map<UUID, UUID> homes = new HashMap<>();
        homeHospital.forEach((patientId, hospitalId) -> {
            UUID home = hospitalId != null ? keys.get(hospitalId) : null;
            if (home == null) {
                home = stampedOrganisation.get(patientId);
            }
            homes.put(patientId, home);
        });
        return homes;
    }

    /**
     * Takes the patient's row lock ({@code SELECT ... FOR UPDATE}, the lock of
     * {@code PatientRepository#lockByIdUnscoped}) and reloads the record under it, so a home claimed by a
     * transaction that committed meanwhile is seen. Then a record that still names no home, one created before the
     * home was stored on the record, takes the hospital of its earliest registration, read now and stored, before
     * anything that might add or remove a registration. Every step that may give a record its home, or remove a
     * registration, runs this first; two of them on the same record run one after the other.
     */
    @Transactional
    public void lockHome(Patient patient) {
        if (patient == null || patient.getId() == null || !entityManager.contains(patient)) {
            return;
        }
        entityManager.flush();
        entityManager.refresh(patient, LockModeType.PESSIMISTIC_WRITE);
        if (PatientHome.resolves(patient)) {
            return;
        }
        entityManager.createQuery(
                "SELECT r.hospital FROM PatientHospitalRegistration r WHERE r.patient.id = :id"
                    + " ORDER BY r.registrationDate ASC NULLS LAST, r.createdAt ASC", Hospital.class)
            .setParameter("id", patient.getId())
            .setMaxResults(1)
            .getResultStream()
            .findFirst()
            .ifPresent(first -> PatientHome.claimIfNone(patient, first));
    }

    /** hospital id → organisation key, cached for the request. */
    private Map<UUID, UUID> hospitalKeys(Set<UUID> hospitalIds) {
        Map<UUID, UUID> out = new HashMap<>();
        if (hospitalIds.isEmpty()) {
            return out;
        }
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        List<UUID> missing = new ArrayList<>();
        for (UUID hospitalId : hospitalIds) {
            Object cached = attrs == null ? null
                : attrs.getAttribute(CACHE_PREFIX + "org:" + hospitalId, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof UUID key) {
                out.put(hospitalId, key);
            } else {
                missing.add(hospitalId);
            }
        }
        for (int start = 0; start < missing.size(); start += MAX_IN_LIST) {
            List<UUID> chunk = missing.subList(start, Math.min(start + MAX_IN_LIST, missing.size()));
            for (Object[] row : entityManager.createQuery(
                    "SELECT h.id, o.id FROM Hospital h LEFT JOIN h.organization o WHERE h.id IN :ids", Object[].class)
                .setParameter("ids", chunk)
                .getResultList()) {
                UUID hospitalId = (UUID) row[0];
                UUID key = row[1] != null ? (UUID) row[1] : hospitalId;
                out.put(hospitalId, key);
                if (attrs != null) {
                    attrs.setAttribute(CACHE_PREFIX + "org:" + hospitalId, key, RequestAttributes.SCOPE_REQUEST);
                }
            }
        }
        return out;
    }
}
