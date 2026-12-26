package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.model.Admission;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** R115: the discharge row is written once the discharge is committed, and only then. */
class CommittedActivityAuditTest {

    private final AuditEventLogService audit = mock(AuditEventLogService.class);

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static Admission stay() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Synthetic clinic");
        Admission stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setHospital(hospital);
        return stay;
    }

    @Test
    void theRowIsWrittenAfterTheCommitAndNotBefore() {
        TransactionSynchronizationManager.initSynchronization();
        Admission stay = stay();

        CommittedActivityAudit.discharged(audit, stay);
        verify(audit, never()).logEvent(any());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(AuditEventType.ADMISSION_DISCHARGED);
        assertThat(event.getValue().getHospitalId()).isEqualTo(stay.getHospital().getId());
        assertThat(event.getValue().getHospitalName()).isEqualTo("Synthetic clinic");
        assertThat(event.getValue().getResourceId()).isEqualTo(stay.getId().toString());
    }

    @Test
    void aRolledBackDischargeLeavesNoRow() {
        TransactionSynchronizationManager.initSynchronization();

        CommittedActivityAudit.discharged(audit, stay());
        TransactionSynchronizationManager.getSynchronizations()
            .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(audit, never()).logEvent(any());
    }

    @Test
    void aFailingAuditWriteNeverBreaksTheDischarge() {
        doThrow(new IllegalStateException("audit store down")).when(audit).logEvent(any());

        assertThatCode(() -> CommittedActivityAudit.discharged(audit, stay())).doesNotThrowAnyException();
    }

    @Test
    void nothingToRecordWithoutAStayOrAnAuditService() {
        CommittedActivityAudit.discharged(audit, null);
        assertThatCode(() -> CommittedActivityAudit.discharged(null, stay())).doesNotThrowAnyException();

        verifyNoInteractions(audit);
    }
}
