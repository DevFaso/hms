package com.example.hms.model;

import com.example.hms.enums.CountedCareRechargeReason;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA r128 (V830): the charge a visit is owed because a line counted for it
 * ({@code InvoiceItem.countedForEncounterId}) stopped billing its care: its invoice was cancelled, or a credit note
 * took acts off it. Written in the transaction of the cancellation or the credit note, stamped
 * ({@link #chargedAt}) in the transaction that charges the visit ({@code CountedCare}). Unstamped, it is still owed.
 */
@Entity
@Table(name = "counted_care_recharges", schema = "billing")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class CountedCareRecharge extends BaseEntity {

    @Column(name = "hospital_id", nullable = false, updatable = false)
    private UUID hospitalId;

    /** The visit the line was counted for. */
    @Column(name = "encounter_id", nullable = false, updatable = false)
    private UUID encounterId;

    /** V831: why the visit's billing is looked at again. */
    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, updatable = false, length = 30)
    @Builder.Default
    private CountedCareRechargeReason reason = CountedCareRechargeReason.STOPPED;

    /** The line that stopped counting; for {@code BILLED_ELSEWHERE}, a line of the invoice issued. */
    @Column(name = "invoice_item_id", nullable = false, updatable = false)
    private UUID invoiceItemId;

    /** The acts the line billed before it stopped counting; 0 for {@code BILLED_ELSEWHERE}. */
    @Column(name = "acts_before", nullable = false, updatable = false)
    private int actsBefore;

    /** When the visit was charged for it (or found to have nothing left to bill); null while owed. */
    @Column(name = "charged_at")
    private LocalDateTime chargedAt;

    /** The charges that failed so far. */
    @Column(name = "attempts", nullable = false)
    @Builder.Default
    private int attempts = 0;

    @Column(name = "last_attempt_at")
    private LocalDateTime lastAttemptAt;
}
