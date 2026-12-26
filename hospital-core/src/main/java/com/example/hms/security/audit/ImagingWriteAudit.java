package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;

import java.util.UUID;

/**
 * QA R115: what an imaging write handler tells its audit row.
 *
 * <p>The journal read every imaging write (the patient's arrival, a report written, a report
 * signed) as « created: imaging order »: the route's first segment and its HTTP method. Each
 * handler now names its event ({@link WriteAudited#eventType}) and its entity, and states here the
 * record written and its patient. Ids only: never a study's name, a finding or a patient's name.
 * {@code ImagingWriteAuditGuardTest} holds every imaging write handler to it.
 */
public final class ImagingWriteAudit {

    /** The entity of a write on an imaging order. */
    public static final String ORDER = "IMAGING_ORDER";

    /** The entity of a write on an imaging report. */
    public static final String REPORT = "IMAGING_REPORT";

    private ImagingWriteAudit() {
    }

    /** The order written and its patient. */
    public static void wrote(ImagingOrderResponseDTO order) {
        if (order != null) {
            WriteAuditInterceptor.describeWrite(text(order.getId()), text(order.getPatientId()));
        }
    }

    /** The report written and its patient. */
    public static void wrote(ImagingReportResponseDTO report) {
        if (report != null) {
            WriteAuditInterceptor.describeWrite(text(report.getId()), text(report.getPatientId()));
        }
    }

    /**
     * A status write, named for the step it took: the status the order had before and the one it
     * has now. {@code rescheduled}: the write changed the exam's date or time.
     */
    public static void wroteStatus(UUID orderId, UUID patientId, ImagingOrderStatus before, ImagingOrderStatus now,
                                   boolean rescheduled) {
        WriteAuditDetail.describe(eventOf(before, now, rescheduled), orderId, patientId);
    }

    /** A repeat that changed nothing (a check-in or a signature already recorded): no row for it. */
    public static void unchanged() {
        WriteAuditInterceptor.nothingWritten();
    }

    /**
     * The event of a status write. A step is named when the order takes it: scheduled, started,
     * completed, cancelled. A write that keeps the status (a location, a note or a number recorded
     * on a running exam) is the plain status update, not a second start; one that keeps SCHEDULED
     * and moves the date or the time gives the exam its date again, so it reads scheduled.
     */
    static AuditEventType eventOf(ImagingOrderStatus before, ImagingOrderStatus now, boolean rescheduled) {
        if (now == null) {
            return AuditEventType.IMAGING_ORDER_STATUS_UPDATED;
        }
        if (now == before && !(now == ImagingOrderStatus.SCHEDULED && rescheduled)) {
            return AuditEventType.IMAGING_ORDER_STATUS_UPDATED;
        }
        return switch (now) {
            case SCHEDULED -> AuditEventType.IMAGING_ORDER_SCHEDULED;
            case IN_PROGRESS -> AuditEventType.IMAGING_EXAM_STARTED;
            case COMPLETED -> AuditEventType.IMAGING_EXAM_COMPLETED;
            case CANCELLED -> AuditEventType.IMAGING_ORDER_CANCELLED;
            case DRAFT, ORDERED, PENDING_AUTHORIZATION, RESULTS_AVAILABLE -> AuditEventType.IMAGING_ORDER_STATUS_UPDATED;
        };
    }

    private static String text(Object id) {
        return id == null ? null : id.toString();
    }
}
