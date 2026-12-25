package com.example.hms.service;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.payload.dto.EncounterNoteAddendumRequestDTO;
import com.example.hms.payload.dto.EncounterNoteAddendumResponseDTO;
import com.example.hms.payload.dto.EncounterNoteHistoryResponseDTO;
import com.example.hms.payload.dto.EncounterNoteRequestDTO;
import com.example.hms.payload.dto.EncounterNoteResponseDTO;
import com.example.hms.payload.dto.EncounterRequestDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.NursingIntakeRequestDTO;
import com.example.hms.payload.dto.NursingIntakeResponseDTO;
import com.example.hms.payload.dto.TriageSubmissionRequestDTO;
import com.example.hms.payload.dto.TriageSubmissionResponseDTO;
import com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO;
import com.example.hms.payload.dto.clinical.CheckOutRequestDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@SuppressWarnings("java:S107") // list() method uses individual filter parameters for controller binding
public interface EncounterService {

    EncounterResponseDTO createEncounter(EncounterRequestDTO request, Locale locale);

    EncounterResponseDTO getEncounterById(UUID id, Locale locale);
    List<EncounterResponseDTO> getEncountersByDoctorIdentifier(String identifier, Locale locale);

    Page<EncounterResponseDTO> list(UUID patientId,
                                    UUID staffId,
                                    UUID hospitalId,
                                    LocalDateTime from,
                                    LocalDateTime to,
                                    EncounterStatus status,
                                    Pageable pageable,
                                    Locale locale);

    EncounterResponseDTO updateEncounter(UUID id, EncounterRequestDTO request, Locale locale,
                                         boolean isSuperAdmin, UUID callerHospitalId);

    void deleteEncounter(UUID id, Locale locale);

    // Legacy list endpoints (kept for compatibility)
    List<EncounterResponseDTO> getEncountersByPatientId(UUID patientId, Locale locale);

    /**
     * The portal patient's own visits, at every hospital that holds any
     * (design Q1: a patient is bounded by ownership, not by a hospital). No
     * hospital scope is read. Callers MUST have bound {{@code patientId}} to the
     * principal first: PatientPortalServiceImpl resolves it from the caller
     * (or verifies a proxy grant); nothing else calls this.
     */
    List<EncounterResponseDTO> getEncountersForPortalPatient(UUID patientId);
    List<EncounterResponseDTO> getEncountersByPatientIdentifier(String identifier, Locale locale);
    List<EncounterResponseDTO> getEncountersByDoctorId(UUID staffId, Locale locale);

    EncounterNoteResponseDTO upsertEncounterNote(UUID encounterId, EncounterNoteRequestDTO request, Locale locale,
                                                 boolean isSuperAdmin, UUID callerHospitalId);

    EncounterNoteAddendumResponseDTO addEncounterNoteAddendum(UUID encounterId,
                                                              EncounterNoteAddendumRequestDTO request,
                                                              Locale locale,
                                                              boolean isSuperAdmin,
                                                              UUID callerHospitalId);

    /** QA D831: files the addendum under the named note entry; a null id means the current (latest) entry. */
    EncounterNoteAddendumResponseDTO addEncounterNoteAddendum(UUID encounterId,
                                                              UUID noteId,
                                                              EncounterNoteAddendumRequestDTO request,
                                                              Locale locale,
                                                              boolean isSuperAdmin,
                                                              UUID callerHospitalId);

    java.util.List<EncounterNoteHistoryResponseDTO> getEncounterNoteHistory(UUID encounterId, Locale locale);

    /** Server-side note signing ceremony (P3 #20): author-only, digest-backed, locks the note. */
    EncounterNoteResponseDTO signEncounterNote(UUID encounterId, Locale locale);

    /** QA D831: signs the named note entry; a null id means the current (latest) entry only. */
    EncounterNoteResponseDTO signEncounterNote(UUID encounterId, UUID noteId, Locale locale);

    /** Attending co-signature (P3 #20): requires a signed note that declared requiresCosign. */
    EncounterNoteResponseDTO cosignEncounterNote(UUID encounterId, Locale locale);

    /** QA D831: co-signs the named note entry; a null id means the current (latest) entry only. */
    EncounterNoteResponseDTO cosignEncounterNote(UUID encounterId, UUID noteId, Locale locale);

    /**
     * MVP 2 — Atomic triage submission: records vitals, chief complaint, acuity,
     * room assignment, and transitions encounter ARRIVED → WAITING_FOR_PHYSICIAN.
     */
    TriageSubmissionResponseDTO submitTriage(UUID encounterId,
                                             TriageSubmissionRequestDTO request,
                                             String actorUsername,
                                             boolean isSuperAdmin,
                                             UUID callerHospitalId);

    /**
     * MVP 3 — Nursing intake flowsheet: bulk-updates allergies, records medication
     * reconciliation, stores nursing assessment note, and timestamps intake completion.
     */
    NursingIntakeResponseDTO submitNursingIntake(UUID encounterId,
                                                  NursingIntakeRequestDTO request,
                                                  String actorUsername,
                                                  boolean isSuperAdmin,
                                                  UUID callerHospitalId);

    /**
     * MVP 6 — Check-Out & After-Visit Summary: atomically transitions encounter →
     * COMPLETED, appointment → COMPLETED, records checkout timestamp, stores discharge
     * diagnoses and follow-up instructions, and returns a comprehensive AVS.
     */
    AfterVisitSummaryDTO checkOut(UUID encounterId,
                                  CheckOutRequestDTO request,
                                  String actorUsername,
                                  boolean isSuperAdmin,
                                  UUID callerHospitalId);

    /**
     * QA D788: closes a visit no clinician has seen as "left without being
     * seen" or cancelled, with a reason. The encounter becomes CANCELLED (never
     * a consultation, no After-Visit Summary) and its appointment is cancelled.
     */
    EncounterResponseDTO closeUnseen(UUID encounterId,
                                     com.example.hms.payload.dto.clinical.CloseUnseenVisitRequestDTO request,
                                     String actorUsername,
                                     boolean isSuperAdmin,
                                     UUID callerHospitalId);

    /**
     * MVP 6 — Retrieve the After-Visit Summary for a completed (checked-out) encounter.
     * Loads the encounter entity and delegates to CheckOutMapper for full AVS construction.
     */
    AfterVisitSummaryDTO getAfterVisitSummary(UUID encounterId);

    /**
     * Doctor picks up a WAITING_FOR_PHYSICIAN encounter and transitions it to IN_PROGRESS.
     */
    default EncounterResponseDTO startEncounter(UUID encounterId, String actorUsername,
                                                 boolean isSuperAdmin, UUID callerHospitalId) {
        return startEncounter(encounterId, actorUsername, isSuperAdmin, callerHospitalId, false);
    }

    /**
     * QA D1015: the clinician who owns the visit starts it. A doctor may pick
     * up an unassigned visit; a midwife (who is not also a doctor) leads only
     * the visits booked with her, so {@code mustBeAssignedClinician} refuses
     * an unassigned visit or one assigned to someone else.
     */
    EncounterResponseDTO startEncounter(UUID encounterId, String actorUsername,
                                         boolean isSuperAdmin, UUID callerHospitalId,
                                         boolean mustBeAssignedClinician);

    /**
     * R118 M-4: the clinician sees a patient who was never triaged (ARRIVED or TRIAGE) and says so. Same caller
     * rules as {@link #startEncounter(UUID, String, boolean, UUID, boolean)}; the visit becomes IN_PROGRESS, so it
     * can be ended and billed like any other. Without this the visit could be written on (note, prescription) and
     * never started or closed.
     */
    EncounterResponseDTO startEncounterWithoutTriage(UUID encounterId, String actorUsername,
                                                      boolean isSuperAdmin, UUID callerHospitalId,
                                                      boolean mustBeAssignedClinician);

    /**
     * Advance a TRIAGE encounter to WAITING_FOR_PHYSICIAN (nurse completes triage from tracker).
     */
    EncounterResponseDTO completeTriage(UUID encounterId, boolean isSuperAdmin, UUID callerHospitalId);

    /**
     * Doctor finishes examining a patient. Transitions IN_PROGRESS →
     * AWAITING_RESULTS (if pending lab/procedure orders exist) or
     * READY_FOR_DISCHARGE (if no pending orders).
     */
    EncounterResponseDTO completeExamination(UUID encounterId,
                                              boolean isSuperAdmin, UUID callerHospitalId);

    /**
     * Advance AWAITING_RESULTS → READY_FOR_DISCHARGE when all results have been reviewed.
     */
    EncounterResponseDTO markReadyForDischarge(UUID encounterId,
                                                boolean isSuperAdmin, UUID callerHospitalId);
}
