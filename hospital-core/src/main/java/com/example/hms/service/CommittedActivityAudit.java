package com.example.hms.service;

import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.AuditEventType;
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
            .entityType("Appointment")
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
