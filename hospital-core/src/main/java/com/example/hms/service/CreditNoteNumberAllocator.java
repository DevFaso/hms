package com.example.hms.service;

import com.example.hms.model.CreditNoteNumberSequence;
import com.example.hms.model.Hospital;
import com.example.hms.repository.CreditNoteNumberSequenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Locale;

/**
 * Owner decision 2026-12-05 (V514): hands out credit-note numbers per hospital and year,
 * {@code CODE-AV-YYYY-000001}. A credit note is a document of its own, numbered in its own series beside the
 * invoices ({@link InvoiceNumberAllocator}).
 *
 * <p>Unlike an invoice number, the number is taken INSIDE the transaction that writes the credit note: the counter
 * row stays locked until that transaction ends, and a credit note that is refused after the number was taken rolls
 * the counter back with it. The series has no gap, and a number is never reused: a reversed credit note keeps its
 * number. Credit notes are rare, so holding the counter for the length of one write costs nothing.
 *
 * <p>The very first credit note of a year creates the counter row with {@code INSERT … ON CONFLICT DO NOTHING}:
 * when two requests race on it the second waits for the first, inserts nothing, and takes the next number from
 * the same row. Neither fails.
 */
@Service
@RequiredArgsConstructor
public class CreditNoteNumberAllocator {

    /** « Avoir »: the series marker between the hospital's code and the year. */
    static final String SERIES = "AV";

    private final CreditNoteNumberSequenceRepository sequenceRepository;

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(Hospital hospital, LocalDate today) {
        int year = today.getYear();
        // The row is created first, in a way two first credit notes of a year cannot collide on; then it is
        // locked and advanced. All of it in the credit note's own transaction.
        sequenceRepository.ensureRow(hospital.getId(), year);
        CreditNoteNumberSequence sequence = sequenceRepository.findForUpdate(hospital.getId(), year)
            .orElseThrow(() -> new IllegalStateException("credit-note counter row missing after it was ensured"));
        long value = sequence.advance(hospital.getId(), year);
        sequenceRepository.saveAndFlush(sequence);
        return format(InvoiceNumberAllocator.prefixOf(hospital), year, value);
    }

    static String format(String prefix, int year, long value) {
        return String.format(Locale.ROOT, "%s-%s-%d-%06d", prefix, SERIES, year, value);
    }
}
