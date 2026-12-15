package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One period a stay held a bed (QA r101, R101-04; V680).
 *
 * <p>An admission keeps only the bed it holds now; this is the dated history billing needs to count
 * a newborn's bed days: the days in a cot of their own, and none for a newborn rooming in with the
 * mother. Every other stay is billed the nights of the stay. {@code BedAssignmentService} is the
 * only writer.
 *
 * <p>{@link #bedId} is null when the room was typed as free text on a stay with no structured bed
 * (a hospital with no bed plan). Ids, not associations: the checkout charge reads these rows after
 * the commit and needs nothing else from them.
 */
@Entity
@Table(
    name = "admission_bed_stays",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_bed_stay_by_admission", columnList = "admission_id, started_at")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class AdmissionBedStay extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    @Column(name = "admission_id", nullable = false)
    private UUID admissionId;

    /** The structured bed; null for a room typed as free text. */
    @Column(name = "bed_id")
    private UUID bedId;

    @Column(name = "bed_label", length = 100)
    private String bedLabel;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    /** Null while the stay still holds the bed. */
    @Column(name = "ended_at")
    private LocalDateTime endedAt;
}
