package com.example.hms.repository;

import com.example.hms.security.BlindIndex;
import com.example.hms.security.index.RegistrationMrnIndex;
import com.example.hms.security.index.UserSearchIndex;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * {@link RegistrationMrnEntries}: reads the hospital ids (a short, constant statement) and makes the
 * entries. Nothing typed is part of the statement, and nothing here logs.
 */
public class RegistrationMrnEntriesImpl implements RegistrationMrnEntries {

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public List<String> mrnEntriesAtEveryHospital(String mrn) {
        if (!BlindIndex.isConfigured() || mrn == null || mrn.isBlank()) {
            return UserSearchIndex.NO_ENTRY;
        }
        List<UUID> hospitalIds = entityManager.createQuery("SELECT h.id FROM Hospital h", UUID.class)
            .getResultList();
        return RegistrationMrnIndex.candidates(hospitalIds, mrn);
    }

    @Override
    public Set<UUID> patientIdsHoldingRecordNumber(String mrn) {
        return patientIdsHoldingRecordNumber(mrn, null, false);
    }

    @Override
    public Set<UUID> patientIdsHoldingRecordNumber(String mrn, UUID hospitalId, boolean activeOnly) {
        Set<UUID> holders = new LinkedHashSet<>();
        if (!BlindIndex.isConfigured() || mrn == null || mrn.isBlank()) {
            return holders;
        }
        // Only the optional conditions change the statement; the typed number is always a parameter.
        String jpql = """
                SELECT r.patient.id, r.mrn FROM PatientHospitalRegistration r
                WHERE (r.mrnBidx IN :entries OR (:columnReadable = true AND r.mrn = :mrn))
                """ + (activeOnly ? " AND r.active = true" : "")
            + (hospitalId != null ? " AND r.hospital.id = :hospitalId" : "");
        var query = entityManager.createQuery(jpql, Object[].class)
            .setParameter("entries", hospitalId != null
                ? RegistrationMrnIndex.candidates(hospitalId, mrn) : mrnEntriesAtEveryHospital(mrn))
            .setParameter("columnReadable", RegistrationMrnIndex.columnReadable())
            .setParameter("mrn", mrn);
        if (hospitalId != null) {
            query.setParameter("hospitalId", hospitalId);
        }
        List<Object[]> rows = query.getResultList();
        for (Object[] row : rows) {
            if (RegistrationMrnIndex.exactly((String) row[1], mrn)) {
                holders.add((UUID) row[0]);
            }
        }
        return holders;
    }
}
