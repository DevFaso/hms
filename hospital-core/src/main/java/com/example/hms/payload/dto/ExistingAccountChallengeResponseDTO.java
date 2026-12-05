package com.example.hms.payload.dto;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D4806 (r82): the code sent to the existing account's phone. The desk sees the number masked, never the
 * account's name or roles.
 */
public record ExistingAccountChallengeResponseDTO(UUID challengeId, String maskedPhone, LocalDateTime expiresAt, String deliveryMessage) {
}
