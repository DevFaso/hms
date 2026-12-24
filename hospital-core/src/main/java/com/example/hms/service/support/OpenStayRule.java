package com.example.hms.service.support;

import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.PatientRepository;

import com.example.hms.payload.dto.LabourEpisodeLink;
import com.example.hms.service.maternity.LabourWhereabouts;
import com.example.hms.payload.dto.OpenStayRow;
import com.example.hms.payload.dto.StayLeftInLabourDTO;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D304 / R117-I-01: the one-open-stay rule, the same for every path that opens a stay.
 *
 * <p>The database states only what it can state exactly: never two open stays of one patient at one hospital
 * (V771). Whether another hospital's open stay refuses the admission is decided here: it does, unless it is a stay
 * she left in labour and the admitting hospital is the one that holds that labour now, the end of the transfer
 * chain ({@link LabourWhereabouts}). A hospital she only passed through, or one she never reached, is refused.
 * That check reads other rows, so it is only true for as long as nobody else writes one: the patient row lock is
 * taken first and held to the end of the caller's transaction, which makes two admissions of one patient, at one
 * hospital or at two, run one after the other. The second one then reads the first one's stay and gets the plain
 * refusal, never the database's duplicate error.
 */
public final class OpenStayRule {

    /** Whose open stay refuses the admission. */
    public enum Refusal {
        /** The admitting hospital has an open stay of its own for the patient: it can close it itself. */
        OPEN_HERE,
        /** Another hospital's open stay refuses the admission: this hospital has nothing to close. */
        OPEN_ELSEWHERE
    }

    private OpenStayRule() {
    }

    /**
     * Locks the patient row, then answers the refusal, or nothing when a stay may be opened at
     * {@code hospitalId}. Call inside the transaction that inserts the stay.
     */
    public static Optional<Refusal> refusalUnderPatientLock(PatientRepository patients, AdmissionRepository admissions,
                                                            UUID patientId, UUID hospitalId) {
        patients.lockByIdUnscoped(patientId);
        return refusal(admissions, patientId, hospitalId);
    }

    /**
     * The other side of the same answer: the open stays of {@code hospitalId} whose patient left in labour and
     * has not come back, the latest departure first; of one patient only when {@code patientId} is given. These
     * are the stays that hospital still has to close.
     */
    public static List<StayLeftInLabourDTO> leftInLabourAt(AdmissionRepository admissions, UUID hospitalId,
                                                           UUID patientId) {
        List<OpenStayRow> candidates = admissions.findOpenStayRowsWithALabourDeparture(hospitalId).stream()
            .filter(stay -> patientId == null || patientId.equals(stay.patientId()))
            .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<LabourEpisodeLink> episodes = admissions.findLabourEpisodeLinks(
            candidates.stream().map(OpenStayRow::patientId).distinct().toList());
        return candidates.stream()
            .flatMap(stay -> LabourWhereabouts.departureOf(stay, episodes)
                .map(left -> new StayLeftInLabourDTO(stay.admissionId(), stay.patientId(),
                    left.destinationHospitalName(), left.leftAt(), left.handedOver(), stay.bedHeld()))
                .stream())
            .sorted(Comparator.comparing(StayLeftInLabourDTO::leftAt).reversed())
            .toList();
    }

    /** The rule itself, as the rows read now. Only {@link #refusalUnderPatientLock} decides an admission. */
    public static Optional<Refusal> refusal(AdmissionRepository admissions, UUID patientId, UUID hospitalId) {
        List<OpenStayRow> open = admissions.findOpenStayRowsOfPatient(patientId);
        if (open.isEmpty()) {
            return Optional.empty();
        }
        if (open.stream().anyMatch(stay -> hospitalId.equals(stay.hospitalId()))) {
            return Optional.of(Refusal.OPEN_HERE);
        }
        List<LabourEpisodeLink> episodes = admissions.findLabourEpisodeLinks(List.of(patientId));
        boolean heldElsewhere = open.stream().anyMatch(stay -> LabourWhereabouts.departureOf(stay, episodes)
            .filter(departure -> hospitalId.equals(departure.holderHospitalId())).isEmpty());
        return heldElsewhere ? Optional.of(Refusal.OPEN_ELSEWHERE) : Optional.empty();
    }
}
