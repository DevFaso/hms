package com.example.hms.model;

import com.example.hms.enums.RecoveryContactType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@Entity
@Table(name = "user_recovery_contacts", schema = "\"security\"")
@jakarta.persistence.EntityListeners(com.example.hms.security.index.ContactIdentifierIndexListener.class)
public class UserRecoveryContact extends BaseEntity {

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "contact_value_bidx", length = 76)
    private String contactValueBidx;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "contact_type", nullable = false, length = 50)
    private RecoveryContactType contactType;

    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "contact_value", columnDefinition = "TEXT", nullable = false)
    @jakarta.validation.constraints.Size(max = 255)
    private String contactValue;

    @Builder.Default
    @Column(name = "verified", nullable = false)
    private boolean verified = false;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @Builder.Default
    @Column(name = "primary_contact", nullable = false)
    private boolean primaryContact = false;

    @Column(name = "notes", length = 255)
    private String notes;

    @Column(name = "verification_code_hash", length = 255)
    private String verificationCodeHash;

    @Column(name = "verification_code_expires_at")
    private LocalDateTime verificationCodeExpiresAt;

    @Builder.Default
    @Column(name = "verification_attempts", nullable = false)
    private int verificationAttempts = 0;
}
