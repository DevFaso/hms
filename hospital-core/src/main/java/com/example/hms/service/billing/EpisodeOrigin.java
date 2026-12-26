package com.example.hms.service.billing;

import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;

/**
 * Owner decision 2026-12-12: one consultation fee per care episode. The ONE rule on which visits can belong to a
 * stay's episode, whatever path reads them (the visits the admission ended, V675/V690; the emergency visit that led
 * to the stay, {@link EmergencyEpisodeConsultation}; the link made when the admission closes its visits,
 * {@code EncounterAutoCompletionService}).
 *
 * <p>A visit entered after the admission was recorded never led to it, whatever date it carries: a visit typed in
 * during the stay and back-dated before it is never the stay's origin and never takes the stay's consultation away.
 */
public final class EpisodeOrigin {

    /** An admission cancelled, or closed in error while care went on, is no earlier episode of the patient. */
    static final java.util.Set<com.example.hms.enums.AdmissionStatus> NOT_AN_EPISODE = java.util.EnumSet.of(
        com.example.hms.enums.AdmissionStatus.CANCELLED, com.example.hms.enums.AdmissionStatus.CLOSED_IN_ERROR);

    private EpisodeOrigin() {
    }

    /**
     * Whether the visit was entered no later than the admission was recorded. A time that is not known (a row built by
     * hand in a unit test; both columns are NOT NULL in the database) does not exclude the visit.
     */
    public static boolean enteredByTheAdmission(Encounter visit, Admission stay) {
        return enteredBy(visit, stay == null ? null : stay.getCreatedAt());
    }

    /**
     * Review of #1775: whether the visit belongs to another admission's episode, so its fee is not this stay's: an
     * admission ended it (V690), or it began before an earlier stay of the patient here was discharged. An admission
     * cancelled or closed in error since is not one ({@link #NOT_AN_EPISODE}). {@code admissions} is null only in a hand-built unit test.
     */
    static boolean ofAnotherAdmission(Encounter visit, com.example.hms.repository.AdmissionEpisodeRow stay,
                                      com.example.hms.repository.AdmissionRepository admissions) {
        java.util.UUID ledTo = visit.getLedToAdmissionId();
        if (ledTo != null && ledTo.equals(stay.id())) {
            return false;
        }
        if (ledTo != null && (admissions == null
            || !admissions.existsByIdAndStatusIn(ledTo, NOT_AN_EPISODE))) {
            return true;
        }
        if (admissions == null || stay.id() == null || stay.admittedAt() == null || visit.getEncounterDate() == null) {
            return false;
        }
        java.time.LocalDateTime discharged = admissions.findLastDischargeBefore(stay.patientId(), stay.hospitalId(),
            stay.id(), stay.admittedAt(), NOT_AN_EPISODE);
        return discharged != null && visit.getEncounterDate().isBefore(discharged);
    }

    /** The same rule against the admission's recording time ({@code AdmissionEpisodeRow#recordedAt}). */
    public static boolean enteredBy(Encounter visit, java.time.LocalDateTime admissionRecordedAt) {
        if (visit == null) {
            return false;
        }
        if (visit.getCreatedAt() == null || admissionRecordedAt == null) {
            return true;
        }
        return !visit.getCreatedAt().isAfter(admissionRecordedAt);
    }
}
