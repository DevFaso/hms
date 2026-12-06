package com.example.hms.service;

import com.example.hms.model.CreditNoteNumberSequence;
import com.example.hms.model.Hospital;
import com.example.hms.repository.CreditNoteNumberSequenceRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Owner decision 2026-12-05: credit notes are numbered in their own series, per hospital and year. */
class CreditNoteNumberAllocatorTest {

    private final CreditNoteNumberSequenceRepository repository = mock(CreditNoteNumberSequenceRepository.class);
    private final CreditNoteNumberAllocator allocator = new CreditNoteNumberAllocator(repository);

    private static Hospital hospital(String code) {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setCode(code);
        return hospital;
    }

    @Test
    void theFirstCreditNoteOfTheYearStartsTheSeries() {
        Hospital hospital = hospital("chu-ouaga");
        CreditNoteNumberSequence ensured = new CreditNoteNumberSequence();
        ensured.setHospitalId(hospital.getId());
        ensured.setSequenceYear(2026);
        ensured.setLastValue(0L);
        when(repository.findForUpdate(hospital.getId(), 2026)).thenReturn(Optional.of(ensured));
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(allocator.next(hospital, LocalDate.of(2026, 12, 5))).isEqualTo("CHUOUAGA-AV-2026-000001");

        // The row is ensured before it is locked: two first credit notes never collide on creating it.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(repository);
        order.verify(repository).ensureRow(hospital.getId(), 2026);
        order.verify(repository).findForUpdate(hospital.getId(), 2026);
    }

    @Test
    void theNextNumberFollowsTheLockedCounter() {
        Hospital hospital = hospital(null);
        CreditNoteNumberSequence row = new CreditNoteNumberSequence();
        row.setHospitalId(hospital.getId());
        row.setSequenceYear(2026);
        row.setLastValue(41L);
        when(repository.findForUpdate(hospital.getId(), 2026)).thenReturn(Optional.of(row));
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(allocator.next(hospital, LocalDate.of(2026, 3, 1))).isEqualTo("INV-AV-2026-000042");
        assertThat(row.getLastValue()).isEqualTo(42L);
    }

    @Test
    void aCreditNoteNumberIsNeverAnInvoiceNumber() {
        // The two series share the hospital's prefix and the year; the marker keeps them apart.
        assertThat(CreditNoteNumberAllocator.format("HOP", 2026, 7))
            .isNotEqualTo(InvoiceNumberAllocator.format("HOP", 2026, 7))
            .isEqualTo("HOP-AV-2026-000007");
    }
}
