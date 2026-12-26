package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * The verdict on one (request, unit) pair (Tier 2 item 28).
 *
 * <p>{@link #compatible} is the lab's serologic finding, but it is not taken on
 * trust: the service re-checks ABO and Rh against
 * {@code AboGroup.isCompatible} and REFUSES to record a compatible verdict for
 * a pair those rules reject. A tick box cannot override the antigen biology,
 * and an ABO-incompatible red cell transfusion is the never-event this whole
 * module exists to prevent.
 *
 * <p>A crossmatch expires. The reservation it creates is not indefinite — a
 * unit held for a patient who never received it must return to stock rather
 * than sit committed forever.
 */
@Entity
@Table(
    name = "transfusion_crossmatches",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_crossmatch_hospital", columnList = "hospital_id")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(exclude = {"request", "bloodUnit", "hospital", "performedBy"})
public class TransfusionCrossmatch extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "request_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_crossmatch_request"))
    private TransfusionRequest request;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "blood_unit_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_crossmatch_unit"))
    private BloodUnit bloodUnit;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_crossmatch_hospital"))
    private Hospital hospital;

    @Column(name = "compatible", nullable = false)
    private Boolean compatible;

    @Size(max = 60)
    @Column(name = "method", length = 60)
    private String method;

    @Size(max = 500)
    @Column(name = "incompatibility_reason", length = 500)
    private String incompatibilityReason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "performed_by_staff_id",
        foreignKey = @ForeignKey(name = "fk_crossmatch_staff"))
    private Staff performedBy;

    @Column(name = "performed_at", nullable = false)
    private LocalDateTime performedAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    /**
     * QA CX-012: this result was written while the bag was out for this request. Kept on the row because the bag's
     * own status moves on (an issued bag found incompatible goes back to RETURNED, as a never-issued one does):
     * an incompatible result so written stands, and no later compatible result replaces it.
     */
    @Column(name = "unit_issued", nullable = false)
    @Builder.Default
    private boolean unitIssued = false;

    /**
     * QA D3351 (V362): what makes this crossmatch « compatibilisé » for an allo-immunised patient: the sample it
     * was done on, the indirect antiglobulin technique, and the laboratory's two attestations about the unit
     * (negative for the target antigen, RH-KEL1 matched). Null for a patient with no antibody.
     */
    @Column(name = "sample_collected_at")
    private LocalDateTime sampleCollectedAt;

    @Column(name = "antiglobulin_method")
    private Boolean antiglobulinMethod;

    @Column(name = "antigen_negative")
    private Boolean antigenNegative;

    @Column(name = "rh_kell_matched")
    private Boolean rhKellMatched;

    /** QA r117: the patient's ABO or Rh group was corrected after this result was read. */
    public static final String INVALIDATED_GROUP_CHANGED = "PATIENT_GROUP_CHANGED";
    /** QA r117: a later screen of the patient found antibodies this result was never read against. */
    public static final String INVALIDATED_ANTIBODY_FOUND = "ANTIBODY_FOUND";

    /**
     * QA r117 (V777): a compatible result stands on the group and screen it was read against. When that group
     * is corrected, or a later screen finds antibodies, the result is marked here and is worth nothing until
     * the crossmatch is done again: a new result on the pair clears both columns. Null while it stands.
     */
    @Column(name = "invalidated_at")
    private LocalDateTime invalidatedAt;

    @Size(max = 40)
    @Column(name = "invalidation_reason", length = 40)
    private String invalidationReason;

    public boolean isInvalidated() {
        return invalidatedAt != null;
    }

    /**
     * QA r117 (review of #1813): the bag was let out by an emergency release made once this result was already
     * marked. That release was decided knowing the crossmatch no longer stood, so the mark does not stop the bag
     * a second time at the bedside. A release made BEFORE the mark knew nothing of the correction: the mark wins.
     */
    public boolean isReleasedSinceInvalidation(EmergencyBloodRelease release) {
        return invalidatedAt != null && release != null && release.getIssuedAt() != null
            && !release.getIssuedAt().isBefore(invalidatedAt);
    }

    /** Compatible, still standing on the group it was read against, and the reservation has not lapsed. */
    public boolean isUsableAt(LocalDateTime now) {
        return Boolean.TRUE.equals(compatible)
            && invalidatedAt == null
            && (expiresAt == null || expiresAt.isAfter(now));
    }
}
