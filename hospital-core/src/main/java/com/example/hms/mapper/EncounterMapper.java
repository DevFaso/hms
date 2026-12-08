package com.example.hms.mapper;

import com.example.hms.enums.EncounterType;
import com.example.hms.model.Appointment;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.encounter.EncounterNote;
import com.example.hms.model.encounter.EncounterNoteAddendum;
import com.example.hms.model.encounter.EncounterNoteHistory;
import com.example.hms.model.encounter.EncounterNoteLink;
import com.example.hms.payload.dto.EncounterLinkedArtifactDTO;
import com.example.hms.payload.dto.EncounterNoteAddendumResponseDTO;
import com.example.hms.payload.dto.EncounterNoteHistoryResponseDTO;
import com.example.hms.payload.dto.EncounterNoteResponseDTO;
import com.example.hms.payload.dto.EncounterRequestDTO;
import com.example.hms.payload.dto.EncounterResponseDTO;
import com.example.hms.persistence.JpaProxyUtils;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Objects;
import java.util.UUID;

@Component
public class EncounterMapper {

    /** Owning-entity label used in {@link JpaProxyUtils#safeInit} log lines. */
    private static final String OWNER = "Encounter";

    public EncounterResponseDTO toEncounterResponseDTO(Encounter e) {
        if (e == null) return null;

        EncounterResponseDTO dto = new EncounterResponseDTO();
        UUID encounterId = e.getId();
        dto.setId(encounterId);
        dto.setCode(e.getCode());
        dto.setAdmissionId(e.getAdmissionId());
        dto.setEncounterType(e.getEncounterType());
        dto.setEncounterDate(e.getEncounterDate());
    dto.setStatus(e.getStatus());
        // QA D759: the anchor's bookkeeping note is shown in the reader's language.
        dto.setNotes(e.isPrescriptionAnchor()
            ? com.example.hms.utility.MessageUtil.resolveOrRaw("encounter.prescriptionAnchor.note")
            : nullSafe(e.getNotes()));
        dto.setArrivalTimestamp(e.getArrivalTimestamp());
        dto.setChiefComplaint(nullSafe(e.getChiefComplaint()));
        dto.setDeskChiefComplaint(nullSafe(e.getDeskChiefComplaint()));
        dto.setEsiScore(e.getEsiScore());
        dto.setRoomAssignment(nullSafe(e.getRoomAssignment()));
        dto.setTriageTimestamp(e.getTriageTimestamp());
        dto.setRoomedTimestamp(e.getRoomedTimestamp());
        dto.setUrgency(e.getUrgency() != null ? e.getUrgency().name() : null);
        dto.setNursingIntakeTimestamp(e.getNursingIntakeTimestamp());
        dto.setCheckoutTimestamp(e.getCheckoutTimestamp());
        dto.setFollowUpInstructions(nullSafe(e.getFollowUpInstructions()));
        dto.setDischargeDiagnoses(nullSafe(e.getDischargeDiagnoses()));
        dto.setCreatedAt(e.getCreatedAt());
        dto.setUpdatedAt(e.getUpdatedAt());

        // Force-initialise each lazy association up front and substitute null
        // when the referenced row was hard-deleted (dangling FK). Without this
        // defence a bare `e.getPatient().getFirstName()` blows up the whole
        // list response with a 500 the moment a single referenced row is
        // missing — visible on dev's /super-admin/recent-activity endpoint.
        populatePatient(dto, JpaProxyUtils.safeInit(e.getPatient(), OWNER, encounterId, "patient"));
        populateStaff(dto, JpaProxyUtils.safeInit(e.getStaff(), OWNER, encounterId, "staff"));

        // Department
        Department d = JpaProxyUtils.safeInit(e.getDepartment(), OWNER, encounterId, "department");
        if (d != null) {
            dto.setDepartmentId(d.getId());
            dto.setDepartmentName(nullSafe(d.getName()));
        }

        // Hospital
        Hospital h = JpaProxyUtils.safeInit(e.getHospital(), OWNER, encounterId, "hospital");
        if (h != null) {
            dto.setHospitalId(h.getId());
            dto.setHospitalName(nullSafe(h.getName()));
            dto.setHospitalAddress(nullSafe(h.getAddress()));
            dto.setHospitalEmail(nullSafe(h.getEmail()));
            dto.setHospitalPhoneNumber(nullSafe(h.getPhoneNumber()));
        }

        populateAppointment(dto,
            JpaProxyUtils.safeInit(e.getAppointment(), OWNER, encounterId, "appointment"));

        dto.setNote(toEncounterNoteResponseDTO(e.getEncounterNote()));
        // QA D831: the earlier entries of a stay stay readable (and signable).
        java.util.List<EncounterNote> entries = e.getEncounterNotes();
        if (entries != null && entries.size() > 1) {
            dto.setNoteEntries(entries.stream()
                .sorted(java.util.Comparator.comparing(EncounterNote::getCreatedAt,
                    java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .map(this::toEncounterNoteResponseDTO)
                .toList());
        }

        return dto;
    }

    /**
     * The encounter as the patient reads it (GET /me/patient/encounters, the
     * patient apps). #965 review: the staff list of a stay's earlier entries
     * carries other clinicians' unsigned drafts and their user ids; none of it
     * reaches the patient. The entries are withheld and the note carries no
     * user id.
     *
     * <p>QA D1910 (round 53): the note itself was the LATEST entry, signed or
     * not, so a doctor's unsigned draft (assessment, plan) reached the patient
     * during the visit and after checkout. The patient now reads the latest
     * SIGNED entry only, the rule the after-visit summary already follows
     * (#1138), and {@code notePendingSignature} says a draft is waiting.
     */
    public EncounterResponseDTO toPatientPortalEncounterResponseDTO(Encounter e) {
        EncounterResponseDTO dto = toEncounterResponseDTO(e);
        if (dto == null) {
            return null;
        }
        dto.setNoteEntries(null);
        // QA D2550 (r65): the patient's copy of the signed note: attested addenda only, no ceremony.
        dto.setNote(com.example.hms.service.support.PatientSafeView.encounterNote(
            toEncounterNoteResponseDTO(e.getLatestSignedEncounterNote())));
        dto.setNotePendingSignature(e.hasNoteAwaitingSignature());
        // Data minimisation: the staff-only fields of the visit stay on the staff read.
        return com.example.hms.service.support.PatientSafeView.encounter(dto);
    }

    private void populatePatient(EncounterResponseDTO dto, Patient p) {
        if (p == null) return;
        dto.setPatientId(p.getId());
        dto.setPatientName(nullSafe(p.getFullName()));
        dto.setPatientEmail(nullSafe(p.getEmail()));
        dto.setPatientPhoneNumber(nullSafe(p.getPhoneNumberPrimary()));
    }

    private void populateStaff(EncounterResponseDTO dto, Staff s) {
        if (s == null) return;
        dto.setStaffId(s.getId());
        dto.setStaffUserId(s.getUser() != null ? s.getUser().getId() : null);
        String staffDisplay = (s.getUser() != null)
            ? joinName(s.getUser().getFirstName(), s.getUser().getLastName())
            : nullSafe(s.getName());
        dto.setStaffName(staffDisplay);
        dto.setStaffEmail(s.getUser() != null ? nullSafe(s.getUser().getEmail()) : null);
        dto.setStaffPhoneNumber(s.getUser() != null ? nullSafe(s.getUser().getPhoneNumber()) : null);
    }

    private void populateAppointment(EncounterResponseDTO dto, Appointment a) {
        if (a == null) return;
        dto.setAppointmentId(a.getId());
        dto.setAppointmentReason(nullSafe(a.getReason()));
        dto.setAppointmentNotes(nullSafe(a.getNotes()));
        dto.setAppointmentStatus(a.getStatus() != null ? a.getStatus().name() : null);
        dto.setAppointmentType(null);

        LocalDate date = a.getAppointmentDate();
        LocalTime start = a.getStartTime();
        dto.setAppointmentDate((date != null && start != null)
            ? LocalDateTime.of(date, start)
            : null);
    }

    public EncounterNoteResponseDTO toEncounterNoteResponseDTO(EncounterNote note) {
        if (note == null) {
            return null;
        }
        return EncounterNoteResponseDTO.builder()
            .id(note.getId())
            .patientId(note.getPatient() != null ? note.getPatient().getId() : null)
            .authorUserId(note.getAuthor() != null ? note.getAuthor().getId() : null)
            .authorName(nullSafe(note.getAuthorName()))
            .authorCredentials(nullSafe(note.getAuthorCredentials()))
            .template(note.getTemplate())
            .chiefComplaint(nullSafe(note.getChiefComplaint()))
            .historyOfPresentIllness(nullSafe(note.getHistoryOfPresentIllness()))
            .reviewOfSystems(nullSafe(note.getReviewOfSystems()))
            .physicalExam(nullSafe(note.getPhysicalExam()))
            .diagnosticResults(nullSafe(note.getDiagnosticResults()))
            .subjective(nullSafe(note.getSubjective()))
            .objective(nullSafe(note.getObjective()))
            .assessment(nullSafe(note.getAssessment()))
            .plan(nullSafe(note.getPlan()))
            .implementation(nullSafe(note.getImplementation()))
            .evaluation(nullSafe(note.getEvaluation()))
            .patientInstructions(nullSafe(note.getPatientInstructions()))
            .summary(nullSafe(note.getSummary()))
            .lateEntry(note.isLateEntry())
            .eventOccurredAt(note.getEventOccurredAt())
            .documentedAt(note.getDocumentedAt())
            .updatedAt(note.getUpdatedAt())
            .attestAccuracy(note.isAttestAccuracy())
            .attestNoAbbreviations(note.isAttestNoAbbreviations())
            .attestSpellCheck(note.isAttestSpellCheck())
            .signedAt(note.getSignedAt())
            .signedByName(nullSafe(note.getSignedByName()))
            .signedByCredentials(nullSafe(note.getSignedByCredentials()))
            .signedByUserId(note.getSignedByUserId())
            .signatureAlgorithm(nullSafe(note.getSignatureAlgorithm()))
            .signatureValue(nullSafe(note.getSignatureValue()))
            .requiresCosign(note.isRequiresCosign())
            .cosignedAt(note.getCosignedAt())
            .cosignedByName(note.getCosignedBy() != null
                ? (note.getCosignedBy().getUser() != null
                    ? joinName(note.getCosignedBy().getUser().getFirstName(),
                        note.getCosignedBy().getUser().getLastName())
                    : nullSafe(note.getCosignedBy().getName()))
                : null)
            .addenda(note.getAddenda() != null
                ? note.getAddenda().stream()
                    .map(this::toEncounterNoteAddendumResponseDTO)
                    .toList()
                : null)
            .linkedArtifacts(note.getLinks() != null
                ? note.getLinks().stream().map(this::toEncounterLinkedArtifactDTO).toList()
                : null)
            .build();
    }

    private EncounterNoteAddendumResponseDTO toEncounterNoteAddendumResponseDTO(EncounterNoteAddendum addendum) {
        if (addendum == null) {
            return null;
        }
        boolean lateEntry = addendum.getEventOccurredAt() != null
            && addendum.getDocumentedAt() != null
            && addendum.getDocumentedAt().isAfter(addendum.getEventOccurredAt());
        return EncounterNoteAddendumResponseDTO.builder()
            .id(addendum.getId())
            .content(addendum.getContent())
            .eventOccurredAt(addendum.getEventOccurredAt())
            .documentedAt(addendum.getDocumentedAt())
            .signedAt(addendum.getSignedAt())
            .createdAt(addendum.getCreatedAt())
            .authorName(nullSafe(addendum.getAuthorName()))
            .authorCredentials(nullSafe(addendum.getAuthorCredentials()))
            .attestAccuracy(addendum.isAttestAccuracy())
            .attestNoAbbreviations(addendum.isAttestNoAbbreviations())
            .lateEntry(lateEntry)
            .build();
    }

    private EncounterLinkedArtifactDTO toEncounterLinkedArtifactDTO(EncounterNoteLink link) {
        if (link == null) {
            return null;
        }
        return EncounterLinkedArtifactDTO.builder()
            .artifactId(link.getArtifactId())
            .artifactType(link.getArtifactType())
            .artifactCode(nullSafe(link.getArtifactCode()))
            .artifactDisplay(nullSafe(link.getArtifactDisplay()))
            .artifactStatus(nullSafe(link.getArtifactStatus()))
            .linkedAt(link.getLinkedAt())
            .build();
    }

    public EncounterNoteHistoryResponseDTO toEncounterNoteHistoryResponseDTO(EncounterNoteHistory history) {
        if (history == null) {
            return null;
        }
        return EncounterNoteHistoryResponseDTO.builder()
            .id(history.getId())
            .noteId(history.getNoteId())
            .template(history.getTemplate())
            .changedAt(history.getChangedAt())
            .changedBy(nullSafe(history.getChangedBy()))
            .changeType(nullSafe(history.getChangeType()))
            .contentSnapshot(history.getContentSnapshot())
            .metadataSnapshot(history.getMetadataSnapshot())
            .build();
    }

    public Encounter mergeEncounter(
        EncounterRequestDTO dto,
        Encounter target,
        Patient patient,
        Staff staff,
        Hospital hospital,
        Appointment appointment,
        UserRoleHospitalAssignment assignment
    ) {
        Encounter e = (target != null) ? target : new Encounter();

        e.setPatient(patient);
        e.setStaff(staff);
        e.setHospital(hospital);
        e.setAppointment(appointment);
        e.setAssignment(assignment);

        // Use resolved departmentId if present
        Department resolved = null;
        if (hospital != null && hospital.getDepartments() != null) {
            UUID deptId = dto.getDepartmentId();
            if (deptId != null) {
                resolved = hospital.getDepartments().stream()
                    .filter(Objects::nonNull)
                    .filter(dep -> deptId.equals(dep.getId()))
                    .findFirst()
                    .orElse(null);
            } else if (dto.getDepartmentIdentifier() != null) {
                resolved = hospital.getDepartments().stream()
                    .filter(dep -> dep.getName().equalsIgnoreCase(dto.getDepartmentIdentifier()) ||
                                   (dep.getCode() != null && dep.getCode().equalsIgnoreCase(dto.getDepartmentIdentifier())))
                    .findFirst()
                    .orElse(null);
            }
        }
        e.setDepartment(resolved);

        if (dto.getEncounterType() != null) e.setEncounterType(EncounterType.valueOf(dto.getEncounterType().name()));
        if (dto.getEncounterDate() != null) e.setEncounterDate(dto.getEncounterDate());
        if (dto.getNotes() != null) e.setNotes(dto.getNotes());
        // QA D944: the walk-in's "Motif principal" is the visit's chief complaint.
        if (dto.getChiefComplaint() != null && !dto.getChiefComplaint().isBlank()) {
            e.setChiefComplaint(dto.getChiefComplaint().trim());
            // RCPT-CLIN: what a receptionist typed stays hers to read, whatever triage writes after it.
            if (com.example.hms.controller.support.ReceptionistResponseShaping.isReceptionistOnly()) {
                e.setDeskChiefComplaint(dto.getChiefComplaint().trim());
            }
        }

        return e;
    }

    /* ---------------- helpers ---------------- */

    private String nullSafe(String v) { return (v == null || v.isBlank()) ? null : v; }

    public String joinName(String first, String last) {
        String f = first == null ? "" : first.trim();
        String l = last  == null ? "" : last.trim();
        String full = (f + " " + l).trim();
        return full.isEmpty() ? null : full;
    }
}
