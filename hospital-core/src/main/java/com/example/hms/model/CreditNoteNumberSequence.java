package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * Owner decision 2026-12-05 (V514): the last credit-note number handed out for one hospital in one calendar year.
 * Read under a row lock by {@code CreditNoteNumberAllocator}, so two credit notes at one hospital never receive the
 * same number.
 */
@Entity
@Table(name = "credit_note_number_sequences", schema = "billing",
    uniqueConstraints = @UniqueConstraint(name = "uk_cns_hospital_year",
        columnNames = {"hospital_id", "sequence_year"}))
@Getter
@Setter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class CreditNoteNumberSequence extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    @Column(name = "sequence_year", nullable = false)
    private Integer sequenceYear;

    @Column(name = "last_value", nullable = false)
    private Long lastValue;
}
