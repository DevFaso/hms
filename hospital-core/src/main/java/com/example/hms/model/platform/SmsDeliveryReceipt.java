package com.example.hms.model.platform;

import com.example.hms.enums.platform.SmsDeliveryState;
import com.example.hms.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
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
 * One tracked SMS and what its provider last said about it (V474, QA D4712).
 *
 * <p>Holds no phone number in full and no message text: only the masked
 * number the desk may see. The scope columns are plain ids, so the row is
 * written from an after-commit callback without touching a lazy association.
 */
@Entity
@Table(
    name = "sms_delivery_receipts",
    schema = "platform",
    indexes = {
        @Index(name = "idx_sms_delivery_receipts_assignment", columnList = "assignment_id, accepted_at"),
        @Index(name = "idx_sms_delivery_receipts_state", columnList = "state, accepted_at")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(onlyExplicitlyIncluded = true)
public class SmsDeliveryReceipt extends BaseEntity {

    public static final String PURPOSE_ACTIVATION = "ACTIVATION";

    @ToString.Include
    @Column(name = "provider", nullable = false, length = 20)
    private String provider;

    /** The provider's id for the message (Orange: the resource id); null when it gave none. */
    @ToString.Include
    @Column(name = "provider_message_id", length = 64)
    private String providerMessageId;

    @Column(name = "purpose", nullable = false, length = 40)
    private String purpose;

    @Column(name = "hospital_id")
    private UUID hospitalId;

    @Column(name = "assignment_id")
    private UUID assignmentId;

    /** {@code +226*****56}: never the full number. */
    @Column(name = "recipient_masked", length = 32)
    private String recipientMasked;

    @ToString.Include
    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private SmsDeliveryState state = SmsDeliveryState.ACCEPTED;

    @Column(name = "accepted_at", nullable = false)
    private LocalDateTime acceptedAt;

    @Column(name = "state_changed_at", nullable = false)
    private LocalDateTime stateChangedAt;

    @Column(name = "last_receipt_at")
    private LocalDateTime lastReceiptAt;

    @Builder.Default
    @Column(name = "receipt_count", nullable = false)
    private int receiptCount = 0;
}
