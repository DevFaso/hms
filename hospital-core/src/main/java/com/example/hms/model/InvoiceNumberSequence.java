package com.example.hms.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/**
 * The last invoice number handed out for one hospital in one calendar year
 * (QA D94). Read under a row lock by {@code InvoiceNumberAllocator}, so two
 * concurrent creates at one hospital never receive the same number.
 */
@Entity
@Table(name = "invoice_number_sequences", schema = "billing",
    uniqueConstraints = @UniqueConstraint(name = "uk_ins_hospital_year",
        columnNames = {"hospital_id", "sequence_year"}))
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class InvoiceNumberSequence extends HospitalYearSequence {
}
