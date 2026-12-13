package com.example.hms.service.maternity;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterType;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.EncounterRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * QA R97-38: the hospital stay a labour episode belongs to. The birth charge was raised with no visit,
 * because nothing tied the labour and delivery records to the labour admission: the charge stayed outside
 * the stay's billing.
 *
 * <p>The link ({@code labor_episodes.admission_id}, V653) is written by {@code LaborServiceImpl}, under
 * the patient lock like every write of an episode, at the two moments the stay is known
 * for certain, and never afterwards:
 * <ul>
 *   <li><b>the episode is opened</b> while the woman has exactly one open labour admission at that
 *       hospital: that stay;</li>
 *   <li><b>she is admitted in labour</b> while her active episode at that hospital names no stay yet:
 *       that admission (one woman has one active labour).</li>
 * </ul>
 * Nothing is matched later by patient and date. An episode with no link (every older one, a labour with no
 * admission) keeps none, and its birth charge is raised without a visit, as before.
 */
@Component
@RequiredArgsConstructor
public class LabourStayLink {

    private final AdmissionRepository admissionRepository;
    private final EncounterRepository encounterRepository;

    /**
     * Her one open labour admission at the hospital, now: what an episode being opened names. Empty when
     * she has none, or several (which one is not known, so none is named).
     */
    public Optional<UUID> openLabourStayOf(UUID patientId, UUID hospitalId) {
        if (patientId == null || hospitalId == null) {
            return Optional.empty();
        }
        List<Admission> open = admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(
            patientId, hospitalId, AdmissionStatus.OPEN);
        if (open == null) {
            return Optional.empty();
        }
        List<Admission> labour = open.stream()
            .filter(a -> a.getAdmissionType() == AdmissionType.LABOR_DELIVERY && a.getId() != null)
            .toList();
        return labour.size() == 1 ? Optional.of(labour.get(0).getId()) : Optional.empty();
    }

    /** Whether an admission is one a labour episode may name: a saved labour admission. */
    public static boolean isLabourStay(Admission admission) {
        return admission != null && admission.getId() != null
            && admission.getAdmissionType() == AdmissionType.LABOR_DELIVERY
            && admission.getPatient() != null && admission.getHospital() != null;
    }

    /**
     * The visit of the stay a delivery's episode was linked to: the stay's own inpatient encounter, of the
     * same patient at the same hospital. Empty when the episode names no stay, or the stay has no such
     * visit: the caller then raises its charge without one.
     *
     * @param stayAdmissionId the episode's {@code admissionId}, read by the caller inside its transaction
     */
    public Optional<Encounter> stayEncounterOf(DeliveryRecord delivery, UUID stayAdmissionId) {
        if (stayAdmissionId == null || delivery == null || delivery.getPatient() == null
                || delivery.getHospital() == null) {
            return Optional.empty();
        }
        UUID patientId = delivery.getPatient().getId();
        UUID hospitalId = delivery.getHospital().getId();
        if (patientId == null || hospitalId == null) {
            return Optional.empty();
        }
        // The hospital, the patient and the type are in the query, before the first row is taken.
        return encounterRepository
            .findFirstByAdmissionIdAndHospital_IdAndPatient_IdAndEncounterTypeOrderByEncounterDateDesc(
                stayAdmissionId, hospitalId, patientId, EncounterType.INPATIENT);
    }
}
