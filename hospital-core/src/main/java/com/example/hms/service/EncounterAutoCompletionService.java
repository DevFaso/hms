package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.model.Encounter;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.EncounterRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Completes an admission's own open encounters when the admission is
 * discharged. Shared by both discharge paths — the direct admission discharge
 * ({@code POST /admissions/{id}/discharge}) and the nurse-request /
 * doctor-approve flow ({@code POST /discharge-approvals/{id}/approve}).
 *
 * <p>QA D134: this used to complete EVERY open encounter the patient had at
 * the hospital, so discharging a stay also closed an unrelated outpatient
 * consultation in progress, silently, and generated an after-visit summary
 * for it. Only the encounters that carry the admission's id
 * ({@code clinical.encounters.admission_id}, V193) are closed now, and each
 * closure is audited.
 *
 * <p>Publishes a tracker status-transition event per encounter so
 * WebSocket-connected tracker boards update immediately.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EncounterAutoCompletionService {

    private static final Set<EncounterStatus> TERMINAL_STATUSES = EncounterStatus.CLOSED;
    private static final String AUDIT_ENTITY_TYPE = "ENCOUNTER";

    private final EncounterRepository encounterRepository;
    private final PatientTrackerEventPublisher trackerEventPublisher;
    private final AuditEventLogService auditEventLogService;
    /** QA D972: a closed stay and the visit that led to it are handed to billing like a checkout. */
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    /**
     * Provisional platform rule (unsigned-note workflow): a closed visit's unsigned notes go to their authors'
     * in-basket (UnsignedNoteHookGuardTest). Setter-injected; null in hand-built unit tests.
     */
    private com.example.hms.service.UnsignedNoteFollowUp unsignedNotes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUnsignedNotes(com.example.hms.service.UnsignedNoteFollowUp unsignedNotes) {
        this.unsignedNotes = unsignedNotes;
    }

    /**
     * QA R97-31 (V675): the admission records the visit it ended, so the two read as one episode. Setter-injected;
     * null in hand-built unit tests, where the link is still set on the admission passed in.
     */
    private com.example.hms.repository.AdmissionRepository admissionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdmissionRepository(com.example.hms.repository.AdmissionRepository admissionRepository) {
        this.admissionRepository = admissionRepository;
    }

    /**
     * QA r127 A-18: a visit closed here (with its stay, or when the stay began) left its appointment
     * « Arrivé(e) » for ever on the patient's portal: only the desk's checkout completed it. Setter-injected;
     * null in hand-built unit tests.
     */
    private com.example.hms.repository.AppointmentRepository appointmentRepository;
    private com.example.hms.service.scheduling.PatientRecallService recallService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAppointmentRepository(com.example.hms.repository.AppointmentRepository appointmentRepository) {
        this.appointmentRepository = appointmentRepository;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    void setRecallService(com.example.hms.service.scheduling.PatientRecallService recallService) {
        this.recallService = recallService;
    }

    /**
     * The appointment of a visit that just closed as COMPLETED: completed with it when the patient had arrived
     * (CHECKED_IN, IN_PROGRESS), as the checkout does, and the recall it answered with it. An appointment in any
     * other status is left as it is, and so is one that has another visit still open (review of #1948, the
     * same rule as V829): the patient is still being seen for it, and its recall is not answered yet.
     */
    void completeAppointmentOf(Encounter visit) {
        com.example.hms.model.Appointment appointment = visit == null ? null : visit.getAppointment();
        if (appointment == null || appointmentRepository == null
                || (appointment.getStatus() != com.example.hms.enums.AppointmentStatus.CHECKED_IN
                    && appointment.getStatus() != com.example.hms.enums.AppointmentStatus.IN_PROGRESS)) {
            return;
        }
        boolean anotherVisitOpen = encounterRepository.findByAppointmentIdIn(List.of(appointment.getId())).stream()
            .anyMatch(other -> !java.util.Objects.equals(other.getId(), visit.getId())
                && other.getStatus() != null && !other.getStatus().isClosed());
        if (anotherVisitOpen) {
            return;
        }
        appointment.setStatus(com.example.hms.enums.AppointmentStatus.COMPLETED);
        appointmentRepository.save(appointment);
        if (recallService != null) {
            recallService.completeRecallsOf(appointment.getId());
        }
    }

    @Transactional
    public void completeAdmissionEncounters(UUID admissionId) {
        if (admissionId == null) {
            return;
        }
        List<Encounter> active = encounterRepository.findByAdmissionIdAndStatusNotIn(
                admissionId, TERMINAL_STATUSES);
        if (active.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        List<String> previousStatuses = active.stream()
                .map(e -> e.getStatus() != null ? e.getStatus().name() : null)
                .toList();
        for (Encounter enc : active) {
            enc.setStatus(EncounterStatus.COMPLETED);
            enc.setCheckoutTimestamp(now);
        }
        encounterRepository.saveAll(active);
        for (int i = 0; i < active.size(); i++) {
            trackerEventPublisher.publishStatusTransition(active.get(i),
                    previousStatuses.get(i), EncounterStatus.COMPLETED.name());
            emitAudit(active.get(i), previousStatuses.get(i), admissionId);
            publishCompleted(active.get(i), now);
            completeAppointmentOf(active.get(i));
            if (unsignedNotes != null) {
                unsignedNotes.visitClosed(active.get(i));
            }
        }
        log.info("Completed {} encounter(s) of admission {} on discharge", active.size(), admissionId);
    }

    /**
     * QA D1393: a cancelled admission's own open encounters end with it, as
     * CANCELLED: the stay never happened, so unlike a discharge this hands
     * nothing to billing and writes no summary. The cancel closed nothing, so
     * the encounter stayed IN_PROGRESS for ever and took every later order of
     * the patient (the D414 lookup), each then refused at the pharmacy.
     */
    @Transactional
    public void cancelAdmissionEncounters(UUID admissionId) {
        if (admissionId == null) {
            return;
        }
        List<Encounter> active = encounterRepository.findByAdmissionIdAndStatusNotIn(admissionId, TERMINAL_STATUSES);
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.systemDefault());
        for (Encounter enc : active) {
            String previous = enc.getStatus() != null ? enc.getStatus().name() : null;
            enc.setStatus(EncounterStatus.CANCELLED);
            enc.setCheckoutTimestamp(now);
            encounterRepository.save(enc);
            trackerEventPublisher.publishStatusTransition(enc, previous, EncounterStatus.CANCELLED.name());
            emitAudit(enc, previous, "Encounter cancelled with admission " + admissionId);
            if (unsignedNotes != null) {
                unsignedNotes.visitClosed(enc);
            }
        }
    }

    /**
     * QA D712: the visit that led to an admission (the emergency visit, or the
     * same-day consultation that decided it) stayed IN_PROGRESS for ever: it
     * carries no admission id, so the discharge (D134) rightly never touched
     * it, and nothing closed it when the patient went to the ward. It ends
     * when the stay begins. Only visits at the stay's hospital, begun on the
     * admission day (any open emergency visit, whatever its start), and never
     * a stay encounter, are closed; each closure is audited.
     */
    @Transactional
    public void completeVisitsThatLedToAdmission(com.example.hms.model.Admission admission) {
        if (admission == null || admission.getId() == null || admission.getPatient() == null
            || admission.getHospital() == null) {
            return;
        }
        LocalDateTime admittedAt = admission.getAdmissionDateTime() != null
            ? admission.getAdmissionDateTime() : LocalDateTime.now();
        // QA D760 (D712 not fixed): the admission time is the one the
        // physician enters, and it is often a little earlier than the moment
        // the admission is recorded (QA backdated it by a minute). The walk-in
        // the reception had opened seconds before then "began after the
        // admission" and was left IN_PROGRESS. A visit is excluded only when
        // it began after the admission was both dated AND recorded.
        LocalDateTime recordedAt = admission.getCreatedAt() != null ? admission.getCreatedAt() : LocalDateTime.now(java.time.ZoneId.systemDefault());
        LocalDateTime cutoff = admittedAt.isAfter(recordedAt) ? admittedAt : recordedAt;
        List<Encounter> open = encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(
                admission.getPatient().getId(), admission.getHospital().getId(), TERMINAL_STATUSES).stream()
            .filter(e -> ledToAdmission(e, admittedAt, cutoff))
            .toList();
        if (open.isEmpty()) {
            return;
        }
        List<String> previousStatuses = open.stream()
                .map(e -> e.getStatus() != null ? e.getStatus().name() : null)
                .toList();
        for (Encounter enc : open) {
            enc.setStatus(EncounterStatus.COMPLETED);
            // Never a checkout before the visit began.
            LocalDateTime began = enc.getEncounterDate();
            enc.setCheckoutTimestamp(began != null && began.isAfter(admittedAt) ? cutoff : admittedAt);
        }
        linkOriginatingVisits(admission, open, recordedAt);
        encounterRepository.saveAll(open);
        for (int i = 0; i < open.size(); i++) {
            trackerEventPublisher.publishStatusTransition(open.get(i),
                    previousStatuses.get(i), EncounterStatus.COMPLETED.name());
            emitAudit(open.get(i), previousStatuses.get(i),
                "Encounter completed on admission " + admission.getId());
            publishCompleted(open.get(i), open.get(i).getCheckoutTimestamp());
            completeAppointmentOf(open.get(i));
            if (unsignedNotes != null) {
                unsignedNotes.visitClosed(open.get(i));
            }
        }
    }

    /**
     * QA R97-31 (V675, owner decision 2026-12-12): one episode. The visits that were still open when the admission
     * ended them are the visits the admission came from. Each of them records the admission (V690), so the one
     * consultation fee of the episode is found whichever visit carries it; the admission keeps the latest begun
     * (V675, the chart's link) and never replaces a link it already has. The visits are those of the admission's own
     * patient and hospital (the query above), so a link never crosses a hospital. A visit already checked out
     * before the admission is not linked; when it is of the admission's day, the fee decision finds it by itself
     * (R116-P1-01, {@code ConsultationFeeDecision#episodeMembers}).
     *
     * <p>A visit entered after the admission was recorded never led to it, whatever date it carries: the discharge
     * pass (QA D760) runs this again, and a back-dated visit typed in during the stay is closed there but never
     * linked. A visit already linked to an admission is never re-linked.
     */
    private void linkOriginatingVisits(com.example.hms.model.Admission admission, List<Encounter> endedByAdmission,
                                       LocalDateTime recordedAt) {
        List<Encounter> origins = endedByAdmission.stream()
            .filter(visit -> visit.getId() != null)
            .filter(visit -> visit.getCreatedAt() == null || !visit.getCreatedAt().isAfter(recordedAt))
            // The same rule the fee reads (EpisodeOrigin); recordedAt also covers an admission not yet stamped.
            .filter(visit -> com.example.hms.service.billing.EpisodeOrigin.enteredByTheAdmission(visit, admission))
            .toList();
        if (origins.isEmpty()) {
            return;
        }
        // Saved with the closure by the caller.
        for (Encounter visit : origins) {
            if (visit.getLedToAdmissionId() == null) {
                visit.setLedToAdmissionId(admission.getId());
            }
        }
        if (admission.getOriginatingEncounterId() != null) {
            return;
        }
        Encounter origin = latestOrigin(origins, admission);
        if (origin == null) {
            return;
        }
        admission.setOriginatingEncounterId(origin.getId());
        if (admissionRepository != null) {
            admissionRepository.save(admission);
        }
    }

    private static Encounter latestOrigin(List<Encounter> origins, com.example.hms.model.Admission admission) {
        Encounter origin = null;
        for (Encounter visit : origins) {
            if (!admission.getId().equals(visit.getLedToAdmissionId())) {
                continue;
            }
            if (origin == null || (visit.getEncounterDate() != null && (origin.getEncounterDate() == null
                    || visit.getEncounterDate().isAfter(origin.getEncounterDate())))) {
                origin = visit;
            }
        }
        return origin;
    }

    /**
     * QA D972 (round 18): a visit closed here was never billed: only the
     * clinic checkout published the hand-off. The stay's encounter (bed days,
     * the orders of the stay) and the visit that led to the admission are
     * billed like any checked-out visit.
     */
    private void publishCompleted(Encounter encounter, LocalDateTime at) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(com.example.hms.event.EncounterCheckedOutEvent.of(encounter, at));
        }
    }

    static boolean ledToAdmission(Encounter encounter, LocalDateTime admittedAt) {
        return ledToAdmission(encounter, admittedAt, admittedAt);
    }

    /**
     * Whether the visit led to the admission dated {@code admittedAt} and
     * recorded by {@code cutoff} (the later of the two): it began no later
     * than the cutoff, and is an emergency visit, or a same-day outpatient
     * visit (the admission's day, or the day it was recorded).
     */
    static boolean ledToAdmission(Encounter encounter, LocalDateTime admittedAt, LocalDateTime cutoff) {
        if (encounter.getAdmissionId() != null || encounter.getEncounterType() == null) {
            return false;
        }
        LocalDateTime began = encounter.getEncounterDate();
        if (began != null && began.isAfter(cutoff)) {
            return false;
        }
        return switch (encounter.getEncounterType()) {
            case EMERGENCY -> true;
            case CONSULTATION, OUTPATIENT, FOLLOW_UP ->
                began != null && (began.toLocalDate().equals(admittedAt.toLocalDate())
                    || began.toLocalDate().equals(cutoff.toLocalDate()));
            default -> false;
        };
    }

    private void emitAudit(Encounter encounter, String previousStatus, UUID admissionId) {
        emitAudit(encounter, previousStatus, "Encounter completed on discharge of admission " + admissionId);
    }

    /** Ids only: no PHI in the description. Audit never rolls back the admission or discharge. */
    private void emitAudit(Encounter encounter, String previousStatus, String what) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.ENCOUNTER_UPDATE)
                    .status(AuditStatus.SUCCESS)
                    .entityType(AUDIT_ENTITY_TYPE)
                    .resourceId(encounter.getId() == null ? null : encounter.getId().toString())
                    .eventDescription(what + " (was " + previousStatus + ")")
                    .build());
        } catch (RuntimeException ex) {
            log.warn("audit emission failed for discharge completion of encounter {}: {}",
                    encounter.getId(), ex.toString());
        }
    }
}
