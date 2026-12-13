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
        Set<UUID> holders = new LinkedHashSet<>();
        if (!BlindIndex.isConfigured() || mrn == null || mrn.isBlank()) {
            return holders;
        }
        List<Object[]> rows = entityManager.createQuery("""
                SELECT r.patient.id, r.mrn FROM PatientHospitalRegistration r
                WHERE r.mrnBidx IN :entries OR (:columnReadable = true AND r.mrn = :mrn)
                """, Object[].class)
            .setParameter("entries", mrnEntriesAtEveryHospital(mrn))
            .setParameter("columnReadable", RegistrationMrnIndex.columnReadable())
            .setParameter("mrn", mrn)
            .getResultList();
        for (Object[] row : rows) {
            if (RegistrationMrnIndex.exactly((String) row[1], mrn)) {
                holders.add((UUID) row[0]);
            }
        }
        return holders;
    }
}
