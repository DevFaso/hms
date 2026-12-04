package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.GuardianRelationship;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D4803 (r82): what the desk sees before it gives access: the code was sent to the account's own phone, shown
 * masked, and the relationship it recorded. Never the account holder's name or username.
 *
 * @param challengeId  the code to confirm ({@code POST /patients/phone-verification/confirm}), then to give access
 * @param maskedPhone  the account's phone, masked
 * @param relationship the relationship the desk recorded
 * @param expiresAt    when the code stops being accepted
 */
public record GuardianHolderCodeResponseDTO(
    UUID challengeId,
    String maskedPhone,
    GuardianRelationship relationship,
    LocalDateTime expiresAt
) {
}
