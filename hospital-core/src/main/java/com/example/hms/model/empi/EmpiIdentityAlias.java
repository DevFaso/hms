package com.example.hms.model.empi;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.BaseEntity;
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
import lombok.ToString;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "identity_aliases", schema = "empi",
    indexes = {
        @Index(name = "idx_empi_alias_master", columnList = "master_identity_id"),
        @Index(name = "idx_empi_alias_type", columnList = "alias_type"),
        @Index(name = "uq_empi_public_alias_value_bidx", columnList = "alias_type,alias_value_bidx", unique = true),
        @Index(name = "uq_empi_iu_alias_patient", columnList = "national_unique_id_patient_id", unique = true)
    }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"masterIdentity", "aliasValue", "aliasValueBidx", "nationalUniqueIdPatientId"})
@EqualsAndHashCode(callSuper = true, exclude = "masterIdentity")
public class EmpiIdentityAlias extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "master_identity_id",
        foreignKey = @ForeignKey(name = "fk_empi_alias_master"),
        nullable = false)
    private EmpiMasterIdentity masterIdentity;

    @Enumerated(EnumType.STRING)
    @Column(name = "alias_type", length = 50, nullable = false)
    private EmpiAliasType aliasType;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "alias_value", columnDefinition = "TEXT", nullable = false)
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String aliasValue;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "alias_value_bidx", length = 76)
    private String aliasValueBidx;

    /** Internal IU namespace and immutable owner; never supplied by a public alias request. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "national_unique_id_patient_id")
    private java.util.UUID nationalUniqueIdPatientId;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @jakarta.persistence.Transient
    public boolean isNationalUniqueIdAlias() {
        return nationalUniqueIdPatientId != null;
    }

    @Column(name = "source_system", length = 100)
    private String sourceSystem;

    @Builder.Default
    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by")
    private java.util.UUID createdBy;

    @Column(name = "updated_by")
    private java.util.UUID updatedBy;

    @PrePersist
    @PreUpdate
    private void normalize() {
        if (aliasValue != null) {
            aliasValue = aliasValue.trim();
        }
        com.example.hms.security.index.EmpiAliasIndex.stamp(this);
        if (sourceSystem != null) {
            sourceSystem = sourceSystem.trim();
        }
    }
}
