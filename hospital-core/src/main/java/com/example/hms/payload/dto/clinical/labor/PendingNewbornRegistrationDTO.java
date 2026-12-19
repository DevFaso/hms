package com.example.hms.payload.dto.clinical.labor;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/** A birth of the desk's hospital whose babies are not registered as patients yet: who, when and how many. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingNewbornRegistrationDTO {

    private UUID deliveryRecordId;
    private UUID motherPatientId;
    private String motherName;
    private LocalDateTime birthDateTime;
    /** The live-born babies of the delivery that have no patient record yet. */
    private int babiesToRegister;
}
