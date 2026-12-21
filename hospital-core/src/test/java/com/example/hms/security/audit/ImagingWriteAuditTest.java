package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** QA R115: what an imaging write handler tells its audit row. */
class ImagingWriteAuditTest {

    private MockHttpServletRequest request;

    @BeforeEach
    void inARequest() {
        request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void leaveTheRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void aStatusWriteIsNamedForTheStepItTook() {
        assertThat(ImagingWriteAudit.eventOf(ImagingOrderStatus.SCHEDULED)).isEqualTo(AuditEventType.IMAGING_ORDER_SCHEDULED);
        assertThat(ImagingWriteAudit.eventOf(ImagingOrderStatus.IN_PROGRESS)).isEqualTo(AuditEventType.IMAGING_EXAM_STARTED);
        assertThat(ImagingWriteAudit.eventOf(ImagingOrderStatus.COMPLETED)).isEqualTo(AuditEventType.IMAGING_EXAM_COMPLETED);
        assertThat(ImagingWriteAudit.eventOf(ImagingOrderStatus.CANCELLED)).isEqualTo(AuditEventType.IMAGING_ORDER_CANCELLED);
        assertThat(ImagingWriteAudit.eventOf(null)).isEqualTo(AuditEventType.IMAGING_ORDER_STATUS_UPDATED);
    }

    @ParameterizedTest
    @EnumSource(ImagingOrderStatus.class)
    void everyStatusWriteIsAnImagingEvent_neverTheGenericOne(ImagingOrderStatus status) {
        assertThat(ImagingWriteAudit.eventOf(status).name()).startsWith("IMAGING_");
    }

    @Test
    void aStatusWriteStatesItsEventItsOrderAndItsPatient_andNothingElse() {
        UUID orderId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        ImagingOrderResponseDTO order = new ImagingOrderResponseDTO();
        order.setId(orderId);
        order.setPatientId(patientId);
        order.setPatientDisplayName("never on the row");

        ImagingWriteAudit.wroteStatus(order, ImagingOrderStatus.IN_PROGRESS);

        WriteAuditDetail.Detail detail = WriteAuditDetail.of(request);
        assertThat(detail.eventType()).isEqualTo(AuditEventType.IMAGING_EXAM_STARTED);
        assertThat(detail.resourceId()).isEqualTo(orderId);
        assertThat(detail.patientId()).isEqualTo(patientId);
        assertThat(detail.details()).isNull();
    }

    @Test
    void anOrderOrAReportWriteStatesTheRecordAndItsPatientByIdOnly() {
        UUID orderId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        ImagingOrderResponseDTO order = new ImagingOrderResponseDTO();
        order.setId(orderId);
        order.setPatientId(patientId);

        ImagingWriteAudit.wrote(order);

        assertThat(request.getAttribute(WriteAuditInterceptor.RESOURCE_ID_ATTRIBUTE)).isEqualTo(orderId.toString());
        assertThat(request.getAttribute(WriteAuditInterceptor.PATIENT_ID_ATTRIBUTE)).isEqualTo(patientId.toString());

        UUID reportId = UUID.randomUUID();
        ImagingReportResponseDTO report = ImagingReportResponseDTO.builder().id(reportId).patientId(patientId)
            .impression("never on the row").build();

        ImagingWriteAudit.wrote(report);

        assertThat(request.getAttribute(WriteAuditInterceptor.RESOURCE_ID_ATTRIBUTE)).isEqualTo(reportId.toString());
        assertThat(java.util.Collections.list(request.getAttributeNames()))
            .allSatisfy(name -> assertThat(String.valueOf(request.getAttribute(name))).doesNotContain("never on the row"));
    }

    @Test
    void nothingToStateIsNotAnError() {
        assertThatCode(() -> {
            ImagingWriteAudit.wrote((ImagingOrderResponseDTO) null);
            ImagingWriteAudit.wrote((ImagingReportResponseDTO) null);
            ImagingWriteAudit.wroteStatus(null, ImagingOrderStatus.COMPLETED);
        }).doesNotThrowAnyException();
        assertThat(WriteAuditDetail.of(request)).isNull();
    }
}
