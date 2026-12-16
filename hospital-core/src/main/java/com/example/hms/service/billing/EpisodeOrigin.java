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

    private EpisodeOrigin() {
    }

    /**
     * Whether the visit was entered no later than the admission was recorded. A time that is not known (a row built by
     * hand in a unit test; both columns are NOT NULL in the database) does not exclude the visit.
     */
    public static boolean enteredByTheAdmission(Encounter visit, Admission stay) {
        return enteredBy(visit, stay == null ? null : stay.getCreatedAt());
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
