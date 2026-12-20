package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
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
 * The last activation-message outcome of one invitation on one channel (V716,
 * R112-K3-02). Each attempt overwrites the row, so the administrator sees the
 * latest state and how many attempts were made.
 *
 * <p>Holds no contact in full: only the masked target the desk may see. The
 * scope columns are plain ids, so the row is written from the after-commit
 * send in its own transaction without touching a lazy association.
 */
@Entity
@Table(
    name = "activation_delivery_state",
    schema = "\"security\"",
    uniqueConstraints = @UniqueConstraint(name = "uk_activation_delivery_state_channel",
        columnNames = {"assignment_id", "channel"}),
    indexes = @Index(name = "idx_activation_delivery_state_hospital", columnList = "hospital_id, outcome")
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(onlyExplicitlyIncluded = true)
public class ActivationDeliveryState extends BaseEntity {

    public static final String CHANNEL_SMS = "SMS";
    public static final String CHANNEL_EMAIL = "EMAIL";

    public static final String OUTCOME_SENT = "SENT";
    public static final String OUTCOME_QUEUED = "QUEUED";
    public static final String OUTCOME_FAILED = "FAILED";
    public static final String OUTCOME_SKIPPED = "SKIPPED";
    /** Handed to the provider, no usable answer: it may or may not have arrived. */
    public static final String OUTCOME_UNKNOWN = "UNKNOWN";

    public static final String RESOLUTION_CODE_SHOWN = "CODE_SHOWN";
    public static final String RESOLUTION_ACTIVATED = "ACTIVATED";

    @ToString.Include
    @Column(name = "assignment_id", nullable = false)
    private UUID assignmentId;

    @Column(name = "hospital_id")
    private UUID hospitalId;

    @Column(name = "user_id")
    private UUID userId;

    @ToString.Include
    @Column(name = "channel", nullable = false, length = 10)
    private String channel;

    @ToString.Include
    @Column(name = "outcome", nullable = false, length = 16)
    private String outcome;

    /** A fixed code ({@code ActivationDeliveryLedger}), never a transport message. */
    @ToString.Include
    @Column(name = "reason_code", length = 40)
    private String reasonCode;

    /** {@code +226*****56} or {@code j***@example.org}: never the full contact. */
    @Column(name = "target_masked", length = 320)
    private String targetMasked;

    @Column(name = "attempted_at", nullable = false)
    private LocalDateTime attemptedAt;

    @Builder.Default
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount = 1;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolution", length = 16)
    private String resolution;
}
