package com.example.hms.model.highrisk;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Captures the multidisciplinary care team engaged for a high-risk pregnancy.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Embeddable
public class HighRiskCareTeamMember {

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Builder.Default
    @Column(name = "encryption_row_id", nullable = false, unique = true)
    private java.util.UUID encryptionRowId = java.util.UUID.randomUUID();


    @Size(max = 150)
    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "member_name", columnDefinition = "TEXT")
    private String name;

    @Size(max = 120)
    @Column(name = "member_role", length = 120)
    private String role;

    @Size(max = 120)
    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "contact", columnDefinition = "TEXT")
    private String contact;

    @Size(max = 300)
    @Column(name = "coverage_notes", length = 300)
    private String notes;
}
