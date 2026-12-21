package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;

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

    /** A status write, named for the step it took. */
    public static void wroteStatus(ImagingOrderResponseDTO order, ImagingOrderStatus written) {
        if (order != null) {
            WriteAuditDetail.describe(eventOf(written), order.getId(), order.getPatientId());
        }
    }

    /** The event of a status write: the step that has a name, else the plain status update. */
    static AuditEventType eventOf(ImagingOrderStatus written) {
        if (written == null) {
            return AuditEventType.IMAGING_ORDER_STATUS_UPDATED;
        }
        return switch (written) {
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
