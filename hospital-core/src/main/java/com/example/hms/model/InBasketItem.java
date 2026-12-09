package com.example.hms.model;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(
    name = "in_basket_items",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_inbasket_recipient_status", columnList = "recipient_user_id, status"),
        @Index(name = "idx_inbasket_recipient_created", columnList = "recipient_user_id, created_at"),
        @Index(name = "idx_inbasket_hospital", columnList = "hospital_id"),
        @Index(name = "idx_inbasket_reference", columnList = "reference_id, reference_type")
    }
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"recipientUser", "hospital", "encounter", "patient", "patientName", "title", "body", "titleArgs", "bodyArgs"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class InBasketItem extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "recipient_user_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_inbasket_recipient"))
    private User recipientUser;

    /**
     * The hospital the item belongs to. Null for a platform item (QA D4308,
     * V410): something addressed to the platform administrators that concerns
     * no single hospital - a provider to verify, an integration failing.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_id",
        foreignKey = @ForeignKey(name = "fk_inbasket_hospital"))
    private Hospital hospital;

    @Enumerated(EnumType.STRING)
    @Column(name = "item_type", nullable = false, length = 40)
    private InBasketItemType itemType;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 20)
    @Builder.Default
    private InBasketPriority priority = InBasketPriority.NORMAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    @Builder.Default
    private InBasketItemStatus status = InBasketItemStatus.UNREAD;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "title", columnDefinition = "TEXT", nullable = false)
    private String title;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

    /**
     * QA D1053: the message key of {@link #title}; null on rows written before
     * V246 and on free text. The title is rendered from it in the reader's
     * language; {@link #title} keeps the staff-language text as written.
     */
    @Column(name = "title_key", length = 150)
    private String titleKey;

    /** Arguments of {@link #titleKey}, stored as {@code NotificationLocalizer.storable}. */
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @jakarta.persistence.Convert(converter = com.example.hms.model.converter.SealedIdentifierJsonListConverter.class)
    @Column(name = "title_args", columnDefinition = "jsonb")
    private java.util.List<Object> titleArgs;

    /** QA D1053: the message key of {@link #body}, as {@link #titleKey}. */
    @Column(name = "body_key", length = 150)
    private String bodyKey;

    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @jakarta.persistence.Convert(converter = com.example.hms.model.converter.SealedIdentifierJsonListConverter.class)
    @Column(name = "body_args", columnDefinition = "jsonb")
    private java.util.List<Object> bodyArgs;

    @Column(name = "reference_id")
    private UUID referenceId;

    @Column(name = "reference_type", length = 60)
    private String referenceType;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "encounter_id",
        foreignKey = @ForeignKey(name = "fk_inbasket_encounter"))
    private Encounter encounter;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "patient_id",
        foreignKey = @ForeignKey(name = "fk_inbasket_patient"))
    private Patient patient;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "patient_name", columnDefinition = "TEXT")
    private String patientName;

    @Column(name = "ordering_provider_name", length = 255)
    private String orderingProviderName;

    @Column(name = "read_at")
    private LocalDateTime readAt;

    @Column(name = "acknowledged_at")
    private LocalDateTime acknowledgedAt;

    @Column(name = "acknowledged_by")
    private UUID acknowledgedBy;
}
