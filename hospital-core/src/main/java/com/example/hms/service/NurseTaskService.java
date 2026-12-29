package com.example.hms.service;

import com.example.hms.payload.dto.nurse.MarVerificationRequestDTO;
import com.example.hms.payload.dto.nurse.MarVerificationResponseDTO;
import com.example.hms.payload.dto.nurse.NurseAdmissionSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseAnnouncementDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteResponseDTO;
import com.example.hms.payload.dto.nurse.NurseDashboardSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseFlowBoardDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseInboxItemDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationAdministrationRequestDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseOrderTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCompleteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskItemDTO;
import com.example.hms.payload.dto.nurse.NurseVitalCaptureRequestDTO;
import com.example.hms.payload.dto.nurse.NurseVitalTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseWorkboardPatientDTO;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

public interface NurseTaskService {

    /**
     * QA D1255: the limit that means "every item" for the worklists (the order
     * queue, the pending handoffs); a worklist is never cut silently.
     */
    int NO_LIMIT = Integer.MAX_VALUE;

    /**
     * How far ahead a vitals round counts as due: the one default the vitals list
     * and its dashboard tile share (QA D1402). {@code window} on {@link #getDueVitals}
     * widens the look-ahead only; it never changes how often a round falls due.
     */
    Duration VITALS_LOOK_AHEAD = Duration.ofMinutes(30);

    List<NurseVitalTaskResponseDTO> getDueVitals(UUID nurseUserId, UUID hospitalId, Duration window);

    List<NurseMedicationTaskResponseDTO> getMedicationTasks(UUID nurseUserId, UUID hospitalId, String statusFilter);

    List<NurseOrderTaskResponseDTO> getOrderTasks(UUID nurseUserId, UUID hospitalId, String statusFilter, int limit);

    /**
     * @param status PENDING (default when null) or COMPLETED. Completed
     *        handoffs were unreadable through any API until 2026-08-21 —
     *        completeHandoff stamped completedAt/completedByName and the only
     *        list query filtered them out.
     * @param nurseUserId the list filter (assignee=me); null lists the whole hospital
     * @param viewerUserId the authenticated caller, whatever the filter: who
     *        {@code completableByMe} is computed for (QA D785)
     */
    List<NurseHandoffSummaryDTO> getHandoffSummaries(UUID nurseUserId, UUID viewerUserId, UUID hospitalId,
                                                     int limit, String status);

    NurseHandoffSummaryDTO createHandoff(UUID nurseUserId, UUID hospitalId, NurseHandoffCreateRequestDTO request);

    void completeHandoff(UUID handoffId, UUID nurseUserId, UUID hospitalId);

    /** QA D776: the colleagues at {@code hospitalId} a handoff can be addressed to (never the caller). */
    List<com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO> getHandoffRecipients(UUID nurseUserId, UUID hospitalId);

    List<NurseAnnouncementDTO> getAnnouncements(UUID hospitalId, int limit);

    /**
     * QA D922: the clinicians of {@code hospitalId}, other than {@code selfUserId},
     * who may witness a controlled dose (active nurse, midwife or doctor).
     */
    java.util.List<com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO> listAdministrationWitnessCandidates(
        UUID selfUserId, UUID hospitalId);

    /**
     * QA R97-28: the witness of a controlled dose confirms, with their own password or authenticator code,
     * that they are present for the doses {@code performerUserId} records at {@code hospitalId} in the next
     * few minutes. A controlled dose naming a witness who has not confirmed is refused.
     */
    com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmAdministrationWitness(
        UUID performerUserId, UUID hospitalId, UUID witnessUserId, String secret);

    NurseMedicationTaskResponseDTO recordMedicationAdministration(
        UUID medicationTaskId,
        UUID nurseUserId,
        UUID hospitalId,
        NurseMedicationAdministrationRequestDTO request
    );

    /**
     * Run the bedside five-rights verification on a MAR record (P1 #8).
     * Persists the scanned values and the resulting status onto the MAR row
     * before returning the per-right outcomes to the eMAR UI.
     */
    MarVerificationResponseDTO verifyMedicationAdministration(
        UUID marId,
        UUID nurseUserId,
        UUID hospitalId,
        MarVerificationRequestDTO request
    );

    NurseDashboardSummaryDTO getDashboardSummary(UUID nurseUserId, UUID hospitalId);

    // ── MVP 12: Nurse Station Phase 2 ──────────────────────────────────

    List<NurseWorkboardPatientDTO> getWorkboard(UUID nurseUserId, UUID hospitalId);

    NurseFlowBoardDTO getPatientFlow(UUID hospitalId, UUID departmentId);

    com.example.hms.payload.dto.NurseVitalCaptureResponseDTO captureVitals(UUID patientId, UUID nurseUserId,
                                                                          UUID hospitalId, NurseVitalCaptureRequestDTO request);

    /**
     * Offline capture: the set already stored under a device's identifier, for the same patient at
     * the same hospital; empty when there is none. A set stored for another patient or hospital under
     * that identifier is refused (409), never returned.
     */
    java.util.Optional<com.example.hms.payload.dto.NurseVitalCaptureResponseDTO> findCapturedVitals(
        UUID clientRequestId, UUID patientId, UUID hospitalId);

    List<NurseAdmissionSummaryDTO> getPendingAdmissions(UUID hospitalId, UUID departmentId);

    // ── MVP 13: Nurse Station Phase 3 ──────────────────────────────────

    List<NurseTaskItemDTO> getNursingTaskBoard(UUID hospitalId, String statusFilter);

    NurseTaskItemDTO createNursingTask(UUID nurseUserId, UUID hospitalId, NurseTaskCreateRequestDTO request);

    NurseTaskItemDTO completeNursingTask(UUID taskId, UUID nurseUserId, UUID hospitalId, NurseTaskCompleteRequestDTO request);

    List<NurseInboxItemDTO> getNurseInboxItems(String nurseUsername, int limit);

    void markNurseInboxRead(UUID itemId, String nurseUsername);

    NurseCareNoteResponseDTO createCareNote(UUID patientId, UUID nurseUserId, UUID hospitalId, NurseCareNoteRequestDTO request);
}
