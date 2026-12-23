package com.example.hms.service;

import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.model.Admission;
import com.example.hms.model.Appointment;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.utility.TransactionCallbacks;
import lombok.extern.slf4j.Slf4j;

/** Capture the actor now. Only committed activity belongs in the cost estimate. */
@Slf4j
public final class CommittedActivityAudit {
    private CommittedActivityAudit() {}

    public static void booked(AuditEventLogService audit, Appointment saved) {
        if (audit != null && saved != null) {
            auditBooking(audit, saved, saved.getCreatedBy(), AuditEventType.APPOINTMENT_CREATED);
        }
    }

    /**
     * A stay was closed by a discharge made in the application: the one
     * {@code ADMISSION_DISCHARGED} row of that discharge, written once it is
     * committed. Called where {@link Admission#discharge} is, and nowhere else:
     * an HL7 ADT discharge writes its own row on the first transition only,
     * and neither path discharges a stay the other already closed, so a
     * discharge is never counted twice. Ids only, no free text.
     */
    public static void discharged(AuditEventLogService audit, Admission stay) {
        discharged(audit, stay, 0);
    }

    /**
     * As above; {@code openAlerts}: how many urgent alerts nobody had acknowledged when the clinician confirmed the
     * discharge (QA R117). The same one row says so.
     */
    public static void discharged(AuditEventLogService audit, Admission stay, int openAlerts) {
        if (audit == null || stay == null) {
            return;
        }
        var hospital = stay.getHospital();
        record(audit, AuditEventRequestDTO.builder()
            .eventType(AuditEventType.ADMISSION_DISCHARGED)
            .entityType("ADMISSION")
            .resourceId(stay.getId() != null ? stay.getId().toString() : null)
            .userId(com.example.hms.security.CallerIdentity.currentUserId())
            .patientId(stay.getPatient() == null ? null : stay.getPatient().getId())
            .hospitalId(hospital == null ? null : hospital.getId())
            .hospitalName(hospital == null ? null : hospital.getName())
            .eventDescription(openAlerts > 0
                ? "Stay discharged with urgent alerts not acknowledged (" + openAlerts + "), confirmed by the discharging physician"
                : "Stay discharged")
            .build());
    }

    static void edited(AuditEventLogService audit, Appointment saved, User actor) {
        auditBooking(audit, saved, actor, AuditEventType.APPOINTMENT_UPDATED);
    }

    /**
     * QA D1429: an overbooking is on the audit trail, with no free text (the reason stays
     * on the appointment). A failed audit never breaks the booking.
     */
    private static void auditBooking(AuditEventLogService audit, Appointment saved, User actor, AuditEventType eventType) {
        var hospital = saved.getHospital();
        boolean overbooked = saved.getOverbookReason() != null;
        if (!overbooked && eventType != AuditEventType.APPOINTMENT_CREATED) {
            return;
        }
        record(audit, AuditEventRequestDTO.builder()
            .eventType(eventType)
            .entityType("APPOINTMENT")
            .resourceId(saved.getId() != null ? saved.getId().toString() : null)
            .userId(actor == null ? null : actor.getId())
            .patientId(saved.getPatient().getId())
            .hospitalId(hospital.getId())
            .hospitalName(hospital.getName())
            .eventDescription(overbooked ? "Appointment overbooked outside the published slots" : "Appointment booked")
            .build());
    }

    public static void record(AuditEventLogService audit, AuditEventRequestDTO event) {
        event.setStatus(AuditStatus.SUCCESS);
        event.setUserName(HospitalContextHolder.getContextOrEmpty().getPrincipalUsername());
        TransactionCallbacks.afterCommit(() -> {
            try {
                audit.logEvent(event);
            } catch (RuntimeException failure) {
                log.warn("Could not record committed activity {}", event.getEventType(), failure);
            }
        });
    }
}
