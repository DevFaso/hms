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
 * <p>The very first credit note of a year inserts the counter row. When two requests race on that insert the
 * loser's transaction fails on the unique key and nothing is written; the retry finds the winner's row.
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
        // The first credit note of the year has no row yet: a new one is filled in by the series itself.
        CreditNoteNumberSequence sequence = sequenceRepository.findForUpdate(hospital.getId(), year)
            .orElseGet(CreditNoteNumberSequence::new);
        long value = sequence.advance(hospital.getId(), year);
        sequenceRepository.saveAndFlush(sequence);
        return format(InvoiceNumberAllocator.prefixOf(hospital), year, value);
    }

    static String format(String prefix, int year, long value) {
        return String.format(Locale.ROOT, "%s-%s-%d-%06d", prefix, SERIES, year, value);
    }
}
