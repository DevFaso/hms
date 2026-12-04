package com.example.hms.payload.dto.recordaccess;

import com.example.hms.enums.ProxyRelationship;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA D4803 (r82): a family access to a minor's record that staff withdrew, as the desk reads it back: who held it (a
 * masked phone, never a name), when it was withdrawn, and the reason staff gave.
 */
@Getter
@AllArgsConstructor
public class GuardianAccessWithdrawalDTO {
    private final UUID grantId;
    private final String holderMaskedPhone;
    private final ProxyRelationship relationship;
    private final LocalDateTime revokedAt;
    private final String revocationReason;
}
