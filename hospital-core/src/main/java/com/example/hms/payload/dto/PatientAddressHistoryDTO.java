package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/** One superseded address: valid until {@code replacedAt} (Tier 2 item 38). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientAddressHistoryDTO {

    private UUID id;
    /** Whose address it was: the answer shaping reads it. */
    private UUID patientId;
    private String address;
    private String city;
    private String country;
    /** When the address stopped being current — the moment it was replaced. */
    private LocalDateTime replacedAt;
}
