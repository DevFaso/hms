package com.example.hms.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * Owner decision 2026-12-05 (V514): the last credit-note number handed out for one hospital in one calendar year.
 * Read under a row lock by {@code CreditNoteNumberAllocator}, so two credit notes at one hospital never receive the
 * same number.
 */
@Entity
@Table(name = "credit_note_number_sequences", schema = "billing",
    uniqueConstraints = @UniqueConstraint(name = "uk_cns_hospital_year",
        columnNames = {"hospital_id", "sequence_year"}))
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class CreditNoteNumberSequence extends HospitalYearSequence {
}
