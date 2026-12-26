package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.IdentityDocumentType;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * QA D4803 (r82): what the desk and a hospital admin see of a minor's family access and sharing. Access
 * management only: no clinical content, a document reference only by its last characters, and the holder of an access
 * only by a masked phone (never a name or a username: the desk cannot use this to identify people).
 *
 * @param patientId     the patient
 * @param minor         under 18 (only a minor's access is managed here)
 * @param ageBand       the band of the minors' rights rule (UNDER_13, AGE_13_14, AGE_15_17, ADULT)
 * @param sharingClosed the patient's cross-hospital sharing is closed (an opt-out is in force)
 * @param grants        the family-access grants that are active (expired ones are marked)
 * @param withdrawals   the family accesses staff withdrew, the most recent first
 * @param homeOrganisation the acting hospital is of the patient's home organisation: it may give an access and
 *                      re-open sharing; another organisation's hospital reads this and may withdraw an access
 */
public record GuardianAccessOverviewDTO(
    UUID patientId,
    boolean minor,
    String ageBand,
    boolean sharingClosed,
    List<GrantResponse> grants,
    List<GuardianAccessWithdrawalDTO> withdrawals,
    boolean homeOrganisation
) {
    /**
     * One family-access grant.
     *
     * @param holderMaskedPhone        the phone of the account holding the access, masked
     * @param verifiedParentOrGuardian a parent or legal guardian whose relationship staff verified
     * @param grantedAtDesk            given by staff at the desk (otherwise by the patient, or at a birth)
     * @param documentReferenceEnding  the last characters of the reference checked, or null
     */
    public record GrantResponse(
        UUID grantId,
        String holderMaskedPhone,
        ProxyRelationship relationship,
        GuardianRelationship guardianRelationship,
        ProxyStatus status,
        boolean verifiedParentOrGuardian,
        LocalDateTime verifiedAt,
        boolean grantedAtDesk,
        IdentityDocumentType documentType,
        String documentReferenceEnding,
        LocalDateTime grantedAt
    ) {
    }
}
