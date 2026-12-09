package com.example.hms.model;

import com.example.hms.enums.AdvanceDirectiveStatus;
import com.example.hms.enums.AdvanceDirectiveType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "advance_directives",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_directive_patient", columnList = "patient_id"),
        @Index(name = "idx_directive_hospital", columnList = "hospital_id"),
        @Index(name = "idx_directive_status", columnList = "status")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class AdvanceDirective extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_directive_patient"))
    private Patient patient;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_directive_hospital"))
    private Hospital hospital;

    @Enumerated(EnumType.STRING)
    @Column(name = "directive_type", length = 80, nullable = false)
    private AdvanceDirectiveType directiveType;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private AdvanceDirectiveStatus status = AdvanceDirectiveStatus.ACTIVE;

    @Column(name = "description", length = 1024)
    private String description;

    @Column(name = "effective_date")
    private LocalDate effectiveDate;

    @Column(name = "expiration_date")
    private LocalDate expirationDate;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "witness_name", columnDefinition = "TEXT")
    @jakarta.validation.constraints.Size(max = 255)
    private String witnessName;

    @Column(name = "physician_name", length = 255)
    private String physicianName;

    /** QA D1148 (V256): why the directive was revoked; required by the server since round 21. */
    @Column(name = "revocation_reason", length = 500)
    private String revocationReason;

    @Column(name = "document_location", length = 255)
    private String documentLocation;

    @Column(name = "source_system", length = 100)
    private String sourceSystem;

    @Column(name = "last_reviewed_at")
    private LocalDateTime lastReviewedAt;

    @PrePersist
    @PreUpdate
    void ensureDefaults() {
        if (status == null) {
            status = AdvanceDirectiveStatus.ACTIVE;
        }
    }
}
