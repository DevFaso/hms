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
 * Describes community and emotional support offerings surfaced to patients.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Embeddable
public class HighRiskSupportResource {

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Builder.Default
    @Column(name = "encryption_row_id", nullable = false, unique = true)
    private java.util.UUID encryptionRowId = java.util.UUID.randomUUID();


    @Size(max = 150)
    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "resource_name", columnDefinition = "TEXT")
    private String name;

    @Size(max = 120)
    @Column(name = "resource_type", length = 120)
    private String type;

    @Size(max = 240)
    @jakarta.persistence.Convert(converter = com.example.hms.security.EncryptedIdentifierConverter.class)
    @Column(name = "contact_details", columnDefinition = "TEXT")
    private String contact;

    @Size(max = 240)
    @Column(name = "resource_url", length = 240)
    private String url;

    @Size(max = 300)
    @Column(name = "resource_notes", length = 300)
    private String notes;
}
