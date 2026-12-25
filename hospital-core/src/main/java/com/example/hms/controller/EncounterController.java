package com.example.hms.controller;

import static com.example.hms.config.SecurityConstants.ROLE_RECEPTIONIST;
import static com.example.hms.config.SecurityConstants.ROLE_SUPER_ADMIN;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.controller.support.RecordsWithheldHeaders;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.payload.dto.EncounterRequestDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.payload.dto.EncounterNoteRequestDTO;
import com.example.hms.payload.dto.EncounterNoteResponseDTO;
import com.example.hms.payload.dto.EncounterNoteAddendumRequestDTO;
import com.example.hms.payload.dto.EncounterNoteAddendumResponseDTO;
import com.example.hms.payload.dto.EncounterNoteHistoryResponseDTO;
import com.example.hms.payload.dto.NursingIntakeRequestDTO;
import com.example.hms.payload.dto.NursingIntakeResponseDTO;
import com.example.hms.payload.dto.TriageSubmissionRequestDTO;
import com.example.hms.payload.dto.TriageSubmissionResponseDTO;
import com.example.hms.payload.dto.clinical.AfterVisitSummaryDTO;
import com.example.hms.payload.dto.clinical.CheckOutRequestDTO;
import com.example.hms.service.EncounterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;

import static com.example.hms.config.SecurityConstants.CONSULTING_CLINICIANS_AUTHORITIES;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping(
    value = "/encounters",
    produces = MediaType.APPLICATION_JSON_VALUE
)
@Tag(name = "Encounter Management", description = "APIs for managing patient encounters")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class EncounterController {

    /**
     * Creating an encounter — unchanged by role audit D7 and deliberately kept
     * as its own constant. A consulting clinician reads the visit history; they
     * do not open visits.
     */
    private static final String ENCOUNTER_CREATE_ROLES =
        "T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'RECEPTIONIST','DOCTOR','NURSE','MIDWIFE')";

    /**
     * Encounter list READ — the visit history panel on the patient chart. This
     * is the clinical context a consulting clinician opens the chart for: the
     * indication behind an imaging request, the surgery an anaesthetist is
     * assessing for, the injury a physiotherapist is rehabilitating. Role
     * audit D7.
     */
    private static final String ENCOUNTER_LIST_ROLES = "hasAnyAuthority("
        + "'ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE',"
        + CONSULTING_CLINICIANS_AUTHORITIES + ","
        + "'ROLE_SUPER_ADMIN')";

    /** As above, plus ROLE_PATIENT for their own encounter. */
    private static final String ENCOUNTER_DETAIL_ROLES = "hasAnyAuthority("
        + "'ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_PATIENT',"
        + CONSULTING_CLINICIANS_AUTHORITIES + ","
        + "'ROLE_SUPER_ADMIN')";

    private final EncounterService encounterService;
    private final ControllerAuthUtils authUtils;
    private final RecordsWithheldHeaders recordsWithheld;
    private final com.example.hms.service.MedicalCertificateService medicalCertificateService;

    // ----------------------------------------------------------
    // Create (Receptionist can check-in → default ARRIVED)
    // ----------------------------------------------------------
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize(ENCOUNTER_CREATE_ROLES)
    @Operation(
        summary = "Create a new encounter",
        description = "Creates a new patient encounter. " +
            "Receptionists use this as the walk-in check-in endpoint: the hospitalId is always " +
            "the active hospital of the request context. The initial status is the one requested " +
            "(ARRIVED or IN_PROGRESS; the reception walk-in sends ARRIVED); with none, an EMERGENCY visit dated today " +
            "starts ARRIVED and any other visit IN_PROGRESS. " +
            "For receptionist walk-ins, omit appointmentId; supply patientId and chiefComplaint. " +
            "Doctors, nurses, and midwives may also create encounters, at the hospital they act at: " +
            "a hospitalId in the body is accepted only when the caller holds a role there, and the " +
            "named clinician must be assigned to that hospital."
    )
    public ResponseEntity<EncounterResponseDTO> create(
        @Valid @RequestBody EncounterRequestDTO dto,
        Locale locale,
        Authentication auth
    ) {
        // The visit is opened at the hospital the caller acts at. A hospital named
        // in the body is one the caller holds a role at (resolveHospitalScope
        // refuses any other, 403), and the request then acts, and is audited, there.
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        boolean isReceptionist = !isSuperAdmin && authUtils.hasAuthority(auth, ROLE_RECEPTIONIST);
        UUID actingHospitalId = authUtils.resolveHospitalScope(auth, dto.getHospitalId(), true);
        if (actingHospitalId == null) {
            throw new BusinessException("request.hospitalContext.required");
        }
        dto.setHospitalId(actingHospitalId);

        // Default status for front-desk check-in. QA D761: only there; a
        // clinician's encounter keeps its IN_PROGRESS default, and a status
        // the client sends is now honoured by the service (it was ignored).
        if (dto.getStatus() == null && isReceptionist) {
            dto.setStatus(EncounterStatus.ARRIVED);
        }
        // Optional: set encounter time if your DTO supports it
        if (dto.getEncounterDate() == null) {
            dto.setEncounterDate(LocalDateTime.now());
        }

        EncounterResponseDTO created = encounterService.createEncounter(dto, locale);
        if (dto.getEncounterType() == com.example.hms.enums.EncounterType.EMERGENCY) {
            com.example.hms.config.PlanModuleInterceptor.noteUse(created.getHospitalId(), "emergency");
        }
        return ResponseEntity
            .created(URI.create("/encounters/" + created.getId()))
            .body(created);
    }

    // ----------------------------------------------------------
    // Read by ID
    // ----------------------------------------------------------
    @GetMapping(value = "/{id}", consumes = MediaType.ALL_VALUE)
    @PreAuthorize(ENCOUNTER_DETAIL_ROLES)
    @Operation(summary = "Get an encounter by ID")
    public ResponseEntity<EncounterResponseDTO> getById(
        @PathVariable UUID id,
        Locale locale
    ) {
        // NOTE: If patients can call this, ensure service enforces "own encounter only".
        return ResponseEntity.ok(encounterService.getEncounterById(id, locale));
    }

    // ----------------------------------------------------------
    // Paged & filtered list
    // ----------------------------------------------------------
    @GetMapping(consumes = MediaType.ALL_VALUE)
    @PreAuthorize(ENCOUNTER_LIST_ROLES)
    @Operation(summary = "Search/List encounters")
    public ResponseEntity<Page<EncounterResponseDTO>> list(
        @RequestParam(required = false) UUID patientId,
        @RequestParam(required = false) UUID staffId,
        @RequestParam(required = false) UUID hospitalId,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
        @RequestParam(required = false)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
        @RequestParam(required = false) EncounterStatus status,
        @ParameterObject @PageableDefault(size = 20, sort = "encounterDate", direction = org.springframework.data.domain.Sort.Direction.DESC)
        Pageable pageable,
        Locale locale,
        Authentication auth
    ) {
        if (from != null && to != null && from.isAfter(to)) {
            // QA round 29 sweep: a refusal names its field (it was an empty 400).
            throw new com.example.hms.exception.FieldBusinessException("to", "query.dateRange.reversed");
        }

        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID contextHospitalId = authUtils.currentHospitalId(auth);
        UUID resolvedHospitalId = hospitalId;

        if (!isSuperAdmin) {
            // Non-superadmin MUST be scoped to a hospital — param, else the
            // request context (live permitted set + X-Hospital-Id, with the
            // assignment fallback already inside currentHospitalId).
            if (resolvedHospitalId == null) {
                resolvedHospitalId = contextHospitalId;
            }
            if (resolvedHospitalId == null) {
                throw new BusinessException("request.hospitalContext.required");
            }
        } else {
            // super-admin: allow unscoped (null = global/all)
            // resolvedHospitalId stays null intentionally
        }

        Page<EncounterResponseDTO> page =
            encounterService.list(patientId, staffId, resolvedHospitalId, from, to, status, pageable, locale);
        // QA D504: a patient's visit history narrowed by the opt-out says so.
        return ResponseEntity.ok().headers(recordsWithheld.forRead(auth, patientId, resolvedHospitalId)).body(page);
    }

    // ----------------------------------------------------------
    // Update
    // ----------------------------------------------------------
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Update an encounter (doctor, nurse, midwife)")
    public ResponseEntity<EncounterResponseDTO> update(
        @PathVariable UUID id,
        @Valid @RequestBody EncounterRequestDTO dto,
        Locale locale,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        // Default the body hospital to the request context when absent
        UUID contextHospitalId = authUtils.currentHospitalId(auth);
        if (dto.getHospitalId() == null) {
            dto.setHospitalId(contextHospitalId);
        }
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        return ResponseEntity.ok(
            encounterService.updateEncounter(id, dto, locale, isSuperAdmin, hospitalId));
    }

    // ----------------------------------------------------------
    // Delete
    // ----------------------------------------------------------
    @DeleteMapping(value = "/{id}", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("hasAuthority('ROLE_SUPER_ADMIN')")
    @Operation(summary = "Hard delete an encounter (Super Admin)")
    public ResponseEntity<Void> delete(@PathVariable UUID id, Locale locale) {
        encounterService.deleteEncounter(id, locale);
        return ResponseEntity.noContent().build();
    }

    // ----------------------------------------------------------
    // By Doctor
    // ----------------------------------------------------------
    // A username, an e-mail or a licence number travels in the body, never in the URL.
    @com.example.hms.security.ReadsOnly("encounters by doctor, under POST so the doctor's identifier stays out of the URL")
    @PostMapping(value = "/by-doctor", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Get encounters by doctor (UUID | username | email | license)")
    public ResponseEntity<List<EncounterResponseDTO>> byDoctor(
        @jakarta.validation.Valid @RequestBody com.example.hms.payload.dto.identifiersearch.IdentifierQueryDTO body,
        Locale locale
    ) {
        return ResponseEntity.ok(
            encounterService.getEncountersByDoctorIdentifier(body.identifier(), locale)
        );
    }

    // ----------------------------------------------------------
    // MVP 2 — Triage Submission
    // ----------------------------------------------------------
    // QA D933: the midwife triages her own ANC patients (BP, weight), as the
    // tracker already offers her; vitals elsewhere admit ROLE_MIDWIFE too.
    @PostMapping(value = "/{encounterId}/triage", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(
        summary = "Submit triage data for an encounter (MVP 2)",
        description = "Atomically records vitals, chief complaint, ESI acuity, room assignment, "
            + "and transitions the encounter from ARRIVED → WAITING_FOR_PHYSICIAN."
    )
    public ResponseEntity<TriageSubmissionResponseDTO> submitTriage(
        @PathVariable UUID encounterId,
        @Valid @RequestBody TriageSubmissionRequestDTO request,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        String username = auth.getName();
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        TriageSubmissionResponseDTO response =
            encounterService.submitTriage(encounterId, request, username, isSuperAdmin, hospitalId);
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED).body(response);
    }

    // ----------------------------------------------------------
    // QA D961 — Medical certificate / sick-leave note from a visit
    // ----------------------------------------------------------
    @PostMapping(value = "/{encounterId}/medical-certificate", consumes = MediaType.APPLICATION_JSON_VALUE)
    // Product decision 2026-10-28: any licensed physician (RoleValidator.
    // LICENSED_PHYSICIAN_ROLE_CODES); the service also requires the role at
    // the visit's hospital and that the caller treated the visit.
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','PHYSICIAN','SURGEON','ANESTHESIOLOGIST','RADIOLOGIST')")
    @Operation(
        summary = "Issue a medical certificate or sick-leave note for a visit",
        description = "Generates a dated, signed PDF in FR/EN/ES from the visit, files it in the "
            + "patient's documents (staff chart and patient portal) and returns the document."
    )
    public ResponseEntity<com.example.hms.payload.dto.portal.PatientDocumentResponseDTO> issueMedicalCertificate(
        @PathVariable UUID encounterId,
        @Valid @RequestBody com.example.hms.payload.dto.clinical.MedicalCertificateRequestDTO request
    ) {
        // The scope is the one resolver's (the service checks the visit's
        // hospital against the acting hospital); the signer is the caller.
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
            .body(medicalCertificateService.issue(encounterId, request));
    }

    // ----------------------------------------------------------
    // Start Encounter — Doctor picks up a WAITING_FOR_PHYSICIAN patient
    // ----------------------------------------------------------
    @PostMapping("/{encounterId}/start")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','MIDWIFE')")
    @Operation(
        summary = "Start an encounter (the assigned clinician picks up the patient)",
        description = "Transitions a WAITING_FOR_PHYSICIAN encounter to IN_PROGRESS. A doctor may "
            + "start an unassigned visit; a midwife starts only the visits booked with her (QA D1015). "
            + "A patient who was not triaged (ARRIVED, TRIAGE) is started with withoutTriage=true."
    )
    public ResponseEntity<EncounterResponseDTO> startEncounter(
        @PathVariable UUID encounterId,
        @org.springframework.web.bind.annotation.RequestParam(name = "withoutTriage", defaultValue = "false")
        boolean withoutTriage,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        // QA D1015: a midwife who is not also a doctor leads only her own visits.
        boolean midwifeOnly = !isSuperAdmin && !authUtils.hasAuthority(auth, "ROLE_DOCTOR");
        // R118 M-4: the clinician sees an untriaged patient and says so; the same caller rules apply.
        EncounterResponseDTO response = withoutTriage
            ? encounterService.startEncounterWithoutTriage(
                encounterId, auth.getName(), isSuperAdmin, hospitalId, midwifeOnly)
            : encounterService.startEncounter(
                encounterId, auth.getName(), isSuperAdmin, hospitalId, midwifeOnly);
        return ResponseEntity.ok(response);
    }

    // ----------------------------------------------------------
    // Complete Triage — Nurse advances TRIAGE → WAITING_FOR_PHYSICIAN
    // ----------------------------------------------------------
    // QA D1431 (RCPT-CLIN): ending a triage is a clinical act; the desk neither reads nor records one.
    @PostMapping("/{encounterId}/complete-triage")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(
        summary = "Complete triage (advance to waiting for physician)",
        description = "Transitions an ARRIVED or TRIAGE encounter to WAITING_FOR_PHYSICIAN."
    )
    public ResponseEntity<EncounterResponseDTO> completeTriage(
        @PathVariable UUID encounterId,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        EncounterResponseDTO response =
            encounterService.completeTriage(encounterId, isSuperAdmin, hospitalId);
        return ResponseEntity.ok(response);
    }

    // ----------------------------------------------------------
    // Complete Examination — Doctor finishes examining, advances flow
    // ----------------------------------------------------------
    @PostMapping("/{encounterId}/complete-examination")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(
        summary = "Complete examination (advance patient flow)",
        description = "Transitions IN_PROGRESS → AWAITING_RESULTS (if pending orders exist) "
            + "or READY_FOR_DISCHARGE (if no pending orders)."
    )
    public ResponseEntity<EncounterResponseDTO> completeExamination(
        @PathVariable UUID encounterId,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        EncounterResponseDTO response = encounterService.completeExamination(
                encounterId, isSuperAdmin, hospitalId);
        return ResponseEntity.ok(response);
    }

    // ----------------------------------------------------------
    // Ready for Discharge — Advance AWAITING_RESULTS → READY_FOR_DISCHARGE
    // ----------------------------------------------------------
    // QA D1431 sibling (RCPT-CLIN): so is declaring a patient ready to leave.
    @PostMapping("/{encounterId}/ready-for-discharge")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(
        summary = "Mark encounter ready for discharge",
        description = "Transitions AWAITING_RESULTS → READY_FOR_DISCHARGE; from IN_PROGRESS for a doctor, nurse or midwife only."
    )
    public ResponseEntity<EncounterResponseDTO> markReadyForDischarge(
        @PathVariable UUID encounterId,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        EncounterResponseDTO response = encounterService.markReadyForDischarge(
                encounterId, isSuperAdmin, hospitalId);
        return ResponseEntity.ok(response);
    }

    // ----------------------------------------------------------
    // MVP 3 — Nursing Intake Flowsheet
    // ----------------------------------------------------------
    @PostMapping(value = "/{encounterId}/nursing-intake", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','DOCTOR')")
    @Operation(
        summary = "Submit nursing intake data for an encounter (MVP 3)",
        description = "Atomically records allergy reconciliation, medication reconciliation, "
            + "nursing assessment notes, pain assessment, and fall risk detail."
    )
    public ResponseEntity<NursingIntakeResponseDTO> submitNursingIntake(
        @PathVariable UUID encounterId,
        @Valid @RequestBody NursingIntakeRequestDTO request,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        String username = auth.getName();
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        NursingIntakeResponseDTO response =
            encounterService.submitNursingIntake(encounterId, request, username, isSuperAdmin, hospitalId);
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED).body(response);
    }

    // ----------------------------------------------------------
    // Encounter Notes Management
    // ----------------------------------------------------------

    // ----------------------------------------------------------
    // MVP 6 — Check-Out & After-Visit Summary
    // ----------------------------------------------------------
    // RCPT-CLIN: the check-out writes the discharge diagnoses and the instructions, which the
    // desk can no longer read; a receptionist closes only a visit nobody saw (/close-unseen).
    @PostMapping(value = "/{encounterId}/checkout", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(
        summary = "Check out a patient and generate After-Visit Summary (MVP 6)",
        description = "Only once the clinician has completed the examination (AWAITING_RESULTS or "
            + "READY_FOR_DISCHARGE, QA D788); a visit nobody saw is closed with /close-unseen. "
            + "Atomically transitions encounter → COMPLETED, linked appointment → COMPLETED, "
            + "records checkout timestamp, discharge diagnoses, follow-up instructions, "
            + "and returns a comprehensive After-Visit Summary."
    )
    public ResponseEntity<AfterVisitSummaryDTO> checkOut(
        @PathVariable UUID encounterId,
        @Valid @RequestBody CheckOutRequestDTO request,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        String username = auth.getName();
        boolean isSuperAdmin = isVisitCloserSuperAdmin(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        AfterVisitSummaryDTO avs =
            encounterService.checkOut(encounterId, request, username, isSuperAdmin, hospitalId);
        return ResponseEntity.ok(avs);
    }

    // ----------------------------------------------------------
    // QA D788 — close a visit no clinician has seen (never a consultation)
    // ----------------------------------------------------------
    @PostMapping(value = "/{encounterId}/close-unseen", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE','RECEPTIONIST')")
    @Operation(
        summary = "Close a visit no clinician has seen (left without being seen, or cancelled)",
        description = "Only from SCHEDULED, ARRIVED, TRIAGE or WAITING_FOR_PHYSICIAN. The outcome sets the "
            + "encounter's status: LEFT_WITHOUT_BEING_SEEN for a patient who left before being seen, CANCELLED "
            + "for a cancelled visit; the outcome and the reason are kept on the encounter. Its appointment is "
            + "cancelled, and no After-Visit Summary is produced: it is never counted as a consultation. A seen "
            + "visit is checked out instead."
    )
    public ResponseEntity<EncounterResponseDTO> closeUnseen(
        @PathVariable UUID encounterId,
        @Valid @RequestBody com.example.hms.payload.dto.clinical.CloseUnseenVisitRequestDTO request,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        String username = auth.getName();
        boolean isSuperAdmin = isVisitCloserSuperAdmin(auth);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        return ResponseEntity.ok(
            encounterService.closeUnseen(encounterId, request, username, isSuperAdmin, hospitalId));
    }

    /** The check-out and close-unseen read the super-admin flag the same way (one read, QA D788). */
    private boolean isVisitCloserSuperAdmin(Authentication auth) {
        return authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
    }

    // ----------------------------------------------------------
    // MVP 6 — Retrieve After-Visit Summary for a completed encounter
    // ----------------------------------------------------------
    @GetMapping(value = "/{encounterId}/avs", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_RECEPTIONIST','ROLE_PATIENT')")
    @Operation(
        summary = "Get After-Visit Summary for a completed encounter (MVP 6)",
        description = "Returns the AVS for a previously checked-out encounter. "
            + "Patients may access their own encounter's AVS."
    )
    public ResponseEntity<AfterVisitSummaryDTO> getAfterVisitSummary(
        @PathVariable UUID encounterId,
        Locale locale
    ) {
        // QA D5020: the service takes the values out for an administrator (EncounterServiceImpl).
        return ResponseEntity.ok(encounterService.getAfterVisitSummary(encounterId));
    }
    @PostMapping(value = "/{encounterId}/notes", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Create or update encounter note (doctor, nurse, midwife)", 
               description = "Creates or updates the encounter note with SOAP/narrative documentation")
    public ResponseEntity<EncounterNoteResponseDTO> upsertEncounterNote(
        @PathVariable UUID encounterId,
        @Valid @RequestBody EncounterNoteRequestDTO request,
        Locale locale,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        EncounterNoteResponseDTO response =
            encounterService.upsertEncounterNote(encounterId, request, locale, isSuperAdmin, hospitalId);
        return ResponseEntity.ok(response);
    }

    @PostMapping(value = "/{encounterId}/notes/addendums", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Add addendum to encounter note",
               description = "Appends a late entry/addendum to an encounter note with timestamp and reason. " +
                           "Original note remains unchanged; addendum is clearly marked.")
    public ResponseEntity<EncounterNoteAddendumResponseDTO> addEncounterNoteAddendum(
        @PathVariable UUID encounterId,
        @RequestParam(value = "noteId", required = false) UUID noteId,
        @Valid @RequestBody EncounterNoteAddendumRequestDTO request,
        Locale locale,
        Authentication auth,
        com.example.hms.security.ActingContext ctx
    ) {
        boolean isSuperAdmin = authUtils.hasAuthority(auth, ROLE_SUPER_ADMIN);
        UUID hospitalId = authUtils.resolveHospitalScope(auth, ctx.hospitalId(), false);
        // QA D831: on a stay each progress note is its own entry; noteId names
        // the one the addendum corrects (none = the current entry).
        EncounterNoteAddendumResponseDTO response =
            encounterService.addEncounterNoteAddendum(encounterId, noteId, request, locale, isSuperAdmin, hospitalId);
        return ResponseEntity
            .created(URI.create("/encounters/" + encounterId + "/notes/addendums"))
            .body(response);
    }

    /**
     * P3 #20. NOTE: no /encounters/** SecurityConfig matcher exists — these
     * ride anyRequest().authenticated(), so the @PreAuthorize here is the
     * authoritative gate. Sign is author-only (enforced in the service; the
     * annotation can only establish the caller holds an authoring role).
     */
    @PostMapping(value = "/{encounterId}/notes/sign", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Sign the encounter note (author-only ceremony)",
               description = "Server-resolved signer + SHA-256 digest over a canonical payload. "
                   + "Signing locks the note; content changes go through addenda. "
                   + "A signature cannot be asserted in the note body.")
    public ResponseEntity<EncounterNoteResponseDTO> signEncounterNote(
        @PathVariable UUID encounterId,
        @RequestParam(value = "noteId", required = false) UUID noteId,
        Locale locale
    ) {
        // QA D831: a stay holds one entry per progress note; noteId names one.
        return ResponseEntity.ok(encounterService.signEncounterNote(encounterId, noteId, locale));
    }

    /**
     * Attending attestation: DOCTOR-only by design — the co-signature exists
     * for the student/resident workflow where an attending physician takes
     * responsibility for the documentation. Self-cosign refused in the
     * service; the co-signer's staff profile must be at the note's hospital.
     */
    @PostMapping(value = "/{encounterId}/notes/cosign", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Co-sign a signed encounter note (attending attestation)",
               description = "Requires the note to have declared requiresCosign and to be signed "
                   + "by its author. The co-signer must be a different clinician with a staff "
                   + "profile at the note's hospital.")
    public ResponseEntity<EncounterNoteResponseDTO> cosignEncounterNote(
        @PathVariable UUID encounterId,
        @RequestParam(value = "noteId", required = false) UUID noteId,
        Locale locale
    ) {
        return ResponseEntity.ok(encounterService.cosignEncounterNote(encounterId, noteId, locale));
    }

    @GetMapping(value = "/{encounterId}/notes/history", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Get encounter note history",
               description = "Returns the audit trail of all changes to the encounter note, " +
                           "including original creation, updates, and addendums.")
    public ResponseEntity<List<EncounterNoteHistoryResponseDTO>> getEncounterNoteHistory(
        @PathVariable UUID encounterId,
        Locale locale
    ) {
        List<EncounterNoteHistoryResponseDTO> history = encounterService.getEncounterNoteHistory(encounterId, locale);
        return ResponseEntity.ok(history);
    }

}

