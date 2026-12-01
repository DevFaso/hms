package com.example.hms.model.platform;

import com.example.hms.model.BaseEntity;
import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.util.UUID;

/**
 * QA D4704 (r82, V470): a request a hospital administrator sent to the platform, kept so the
 * hospital's administrators can see what was sent and whether the platform read or handled it.
 *
 * <p>The subject and the message are free text: they may name a patient or a member of staff, so
 * both are encrypted at rest. The status is not stored here: it is read from the platform
 * administrators' in-basket items for this request ({@code PLATFORM_REQUEST}, reference id = id).
 */
@Entity
@Table(name = "platform_requests", schema = "platform",
    indexes = @Index(name = "idx_platform_request_hospital_created", columnList = "hospital_id, created_at"))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"subject", "message"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class PlatformRequest extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    @Column(name = "requester_user_id", nullable = false)
    private UUID requesterUserId;

    /** The sender's name when it was sent, as the platform administrators saw it. */
    @Column(name = "requester_name", length = 255)
    private String requesterName;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "subject", nullable = false, columnDefinition = "TEXT")
    private String subject;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "message", nullable = false, columnDefinition = "TEXT")
    private String message;
}
