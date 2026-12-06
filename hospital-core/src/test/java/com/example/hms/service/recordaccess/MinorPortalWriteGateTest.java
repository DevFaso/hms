package com.example.hms.service.recordaccess;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("QA D6502: the write gate reads the caller's own rows, cheaply, and the youngest decides")
class MinorPortalWriteGateTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 6);
    private static final UUID USER = UUID.randomUUID();

    private final PatientRepository patients = mock(PatientRepository.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final Clock clock = Clock.fixed(TODAY.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    private final MinorPortalWriteGate gate =
        new MinorPortalWriteGate(patients, new MinorPortalRightsGuard(audit, clock), clock);

    private Patient row(LocalDate dateOfBirth) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(dateOfBirth);
        when(patients.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        return patient;
    }

    @Test
    void noSignedInAccountAsksNothing() {
        assertThatCode(() -> gate.requireOwnRecordWrite(null)).doesNotThrowAnyException();
        verifyNoInteractions(patients, audit);
    }

    @Test
    void anAccountWithNoRowUnder15ReadsNoRecord() {
        when(patients.existsByUserIdBornAfter(eq(USER), eq(TODAY.minusYears(15)))).thenReturn(false);
        assertThatCode(() -> gate.requireOwnRecordWrite(USER)).doesNotThrowAnyException();
        verify(patients, never()).findIdsByUserId(any());
        verify(patients, never()).findByIdUnscoped(any());
    }

    @Test
    void withDuplicateRowsTheYoungestDecidesAndARowWithoutADateOrGoneIsSkipped() {
        Patient adultRow = row(TODAY.minusYears(30));
        Patient undated = row(null);
        Patient teenRow = row(TODAY.minusYears(13));
        UUID gone = UUID.randomUUID();
        when(patients.findByIdUnscoped(gone)).thenReturn(Optional.empty());
        when(patients.existsByUserIdBornAfter(eq(USER), any())).thenReturn(true);
        when(patients.findIdsByUserId(USER))
            .thenReturn(List.of(adultRow.getId(), undated.getId(), gone, teenRow.getId()));

        assertThatThrownBy(() -> gate.requireOwnRecordWrite(USER)).isInstanceOf(ClientSafeAccessDeniedException.class);
        ArgumentCaptor<AuditEventRequestDTO> refusal = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(refusal.capture());
        assertThat(refusal.getValue().getPatientId()).isEqualTo(teenRow.getId());
    }

    @Test
    void aFifteenYearOldRowPasses() {
        Patient fifteen = row(TODAY.minusYears(15));
        Patient older = row(TODAY.minusYears(16));
        when(patients.existsByUserIdBornAfter(eq(USER), any())).thenReturn(true);
        when(patients.findIdsByUserId(USER)).thenReturn(List.of(older.getId(), fifteen.getId()));
        assertThatCode(() -> gate.requireOwnRecordWrite(USER)).doesNotThrowAnyException();
        verifyNoInteractions(audit);
    }
}
