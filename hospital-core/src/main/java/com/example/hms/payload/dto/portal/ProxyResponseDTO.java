package com.example.hms.payload.dto.portal;

import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProxyResponseDTO {
    private UUID id;
    private UUID grantorPatientId;
    private String grantorName;
    private UUID proxyUserId;
    private String proxyUsername;
    private String proxyDisplayName;
    private ProxyRelationship relationship;
    private ProxyStatus status;
    private String permissions;
    private LocalDateTime expiresAt;
    private LocalDateTime revokedAt;
    private String notes;
    private LocalDateTime createdAt;
    /**
     * QA D4269: a verified parent's or legal guardian's access. A patient aged 15 to 17 does not withdraw it alone,
     * so the screen offers no « Retirer » on such a row.
     */
    private boolean verifiedParentOrGuardian;
    private boolean revocableByMe;
    /**
     * QA D6503 (r94): the access was given by staff at the desk, after an in-person check (otherwise by the patient
     * on the portal, or at a recorded birth). Shown wherever accesses are listed, with the verified-parent marker.
     */
    private boolean grantedAtDesk;
    /** QA D6503: when staff verified the parent's or guardian's relationship; null when not verified. */
    private LocalDateTime relationshipVerifiedAt;
    /**
     * When the access ended: withdrawn, past its end date, or (given during minority) the patient's 18th birthday.
     * Null while it is open, and for an ended access whose end was not recorded.
     */
    private LocalDateTime endedAt;
}
