package com.example.hms.service;

import com.example.hms.enums.TreatmentConsentSource;
import com.example.hms.enums.TreatmentConsentStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientInsurance;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PatientTreatmentConsentRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * The desk's day read for all its patients at once (busy screens): the coverage, the balance, the
 * registration and the pre-check-in consent each row of the queue shows used to be one to four
 * statements per row, so a day of 400 visits cost about 2 000 statements and ten seconds on every
 * read of the queue, the flow board, the summary panels and the payments and insurance worklists.
 *
 * <p>Each read here is the per-patient read it replaces, over a set of patients at one hospital: the
 * same conditions, the same joins, grouped by patient. {@link ReceptionServiceImpl} reads per row
 * only when this component is not wired (a unit test), so both paths keep one rule.
 */
@Component
public class ReceptionDeskReads {

    /** Ids per statement: well under PostgreSQL's bind-parameter limit, and a plan that stays an index read. */
    static final int CHUNK = 500;

    private final PatientInsuranceRepository insurances;
    private final BillingInvoiceRepository invoices;
    private final PatientTreatmentConsentRepository consents;

    @PersistenceContext
    private EntityManager entityManager;

    public ReceptionDeskReads(PatientInsuranceRepository insurances, BillingInvoiceRepository invoices,
                              PatientTreatmentConsentRepository consents) {
        this.insurances = insurances;
        this.invoices = invoices;
        this.consents = consents;
    }

    /**
     * {@link PatientInsuranceRepository#findByPatient_IdAndAssignment_Hospital_Id} for each patient: the
     * coverage rows this hospital holds. Every patient asked for is a key (an empty list when none).
     */
    public Map<UUID, List<PatientInsurance>> insurancesHeldAt(Collection<UUID> patientIds, UUID hospitalId) {
        Map<UUID, List<PatientInsurance>> byPatient = keyed(patientIds);
        for (List<UUID> chunk : chunks(patientIds)) {
            for (Object[] row : insurances.findHeldAtHospitalByPatient(chunk, hospitalId)) {
                byPatient.get((UUID) row[0]).add((PatientInsurance) row[1]);
            }
        }
        return byPatient;
    }

    /** {@link BillingInvoiceRepository#existsOutstandingBalance} for each patient: those for whom it is true. */
    public Set<UUID> owingAt(Collection<UUID> patientIds, UUID hospitalId) {
        Set<UUID> owing = new HashSet<>();
        for (List<UUID> chunk : chunks(patientIds)) {
            owing.addAll(invoices.findPatientsWithOutstandingBalance(chunk, hospitalId));
        }
        return owing;
    }

    /**
     * The patients' registrations at this hospital, any state: what
     * {@code PatientHospitalRegistrationRepository.findByPatientIdAndHospitalId} and
     * {@code existsByPatientIdAndHospitalIdAndActiveFalse} read, one patient at a time.
     */
    public Map<UUID, List<PatientHospitalRegistration>> registrationsAt(Collection<UUID> patientIds, UUID hospitalId) {
        Map<UUID, List<PatientHospitalRegistration>> byPatient = keyed(patientIds);
        for (List<UUID> chunk : chunks(patientIds)) {
            List<PatientHospitalRegistration> rows = entityManager.createQuery("""
                    SELECT r FROM PatientHospitalRegistration r
                     WHERE r.patient.id IN :patientIds AND r.hospital.id = :hospitalId
                    """, PatientHospitalRegistration.class)
                .setParameter("patientIds", chunk)
                .setParameter("hospitalId", hospitalId)
                .getResultList();
            for (PatientHospitalRegistration row : rows) {
                byPatient.get(row.getPatient().getId()).add(row);
            }
        }
        return byPatient;
    }

    /** {@link PatientTreatmentConsentRepository#existsByAppointment_IdAndSourceAndStatus} for each appointment. */
    public Set<UUID> appointmentsWithConsent(Collection<UUID> appointmentIds, TreatmentConsentSource source,
                                             TreatmentConsentStatus status) {
        Set<UUID> with = new HashSet<>();
        for (List<UUID> chunk : chunks(appointmentIds)) {
            with.addAll(consents.findAppointmentIdsWithConsent(chunk, source, status));
        }
        return with;
    }

    /**
     * {@link BillingInvoiceRepository#findByPatient_IdAndHospital_Id} with {@code order} for each patient:
     * every invoice of the patient here, in that order (the order is applied to the whole read, so each
     * patient's invoices keep it).
     */
    public Map<UUID, List<BillingInvoice>> invoicesAt(Collection<UUID> patientIds, UUID hospitalId, Sort order) {
        Map<UUID, List<BillingInvoice>> byPatient = keyed(patientIds);
        for (List<UUID> chunk : chunks(patientIds)) {
            for (BillingInvoice invoice : invoices.findByPatient_IdInAndHospital_Id(chunk, hospitalId, order)) {
                byPatient.get(invoice.getPatient().getId()).add(invoice);
            }
        }
        return byPatient;
    }

    private static <T> Map<UUID, List<T>> keyed(Collection<UUID> ids) {
        Map<UUID, List<T>> byId = new LinkedHashMap<>();
        for (UUID id : ids) {
            if (id != null) {
                byId.computeIfAbsent(id, (Function<UUID, List<T>>) k -> new ArrayList<>());
            }
        }
        return byId;
    }

    static List<List<UUID>> chunks(Collection<UUID> ids) {
        List<UUID> distinct = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        List<List<UUID>> chunks = new ArrayList<>();
        for (int from = 0; from < distinct.size(); from += CHUNK) {
            chunks.add(distinct.subList(from, Math.min(from + CHUNK, distinct.size())));
        }
        return chunks;
    }
}
