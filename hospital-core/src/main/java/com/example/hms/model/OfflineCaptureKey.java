package com.example.hms.model;

import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.util.UUID;

/**
 * Offline capture (V820): the key one account's devices use for what they keep while they wait for
 * the connection. One row per account. The key is kept here and handed to the account's own signed-in
 * session only; a device never stores it.
 */
@Entity
@Table(
    name = "offline_capture_keys",
    schema = "\"security\"",
    uniqueConstraints = @UniqueConstraint(name = "uq_offline_capture_key_user", columnNames = "user_id")
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(onlyExplicitlyIncluded = true)
public class OfflineCaptureKey extends BaseEntity {

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** Base64 of the 256-bit key, encrypted at rest like every protected column. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "key_material", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String keyMaterial;
}
