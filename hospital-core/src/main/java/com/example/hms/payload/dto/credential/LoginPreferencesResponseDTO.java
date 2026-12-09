package com.example.hms.payload.dto.credential;

/** No contact values leave this self-service endpoint. Reason codes are translated by each client. */
public record LoginPreferencesResponseDTO(boolean loginByEmail, boolean loginByPhone,
    String emailUnavailableReason, String phoneUnavailableReason) { }
