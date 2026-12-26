package com.example.hms.payload.dto;

import com.example.hms.enums.LaborStatus;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One labour episode of a patient, as a link of her transfer chain: where it is, how it stands, where it was
 * handed to and which episode it continues ({@code LabourWhereabouts}).
 */
public record LabourEpisodeLink(UUID id, UUID patientId, UUID hospitalId, LaborStatus status, LocalDateTime admittedAt,
                                LocalDateTime transferredAt, UUID transferHospitalId, String transferHospitalName,
                                UUID transferredFromId) {

    /** Closed because she went on to another hospital, with a handover or without one. */
    public boolean left() {
        return status == LaborStatus.TRANSFERRED_OUT || status == LaborStatus.LEFT_WITHOUT_HANDOVER;
    }
}
