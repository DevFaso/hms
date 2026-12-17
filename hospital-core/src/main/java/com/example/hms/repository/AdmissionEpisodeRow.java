package com.example.hms.repository;

import com.example.hms.enums.AdmissionType;
import com.example.hms.model.Admission;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Owner decision 2026-12-12 (one consultation fee per admission episode, #1683): what the episode's member set
 * reads of an admission, as a lean row read without the admission's entity graph (a visit's checkout never loads
 * the admission itself). {@code recordedAt} is when the admission was recorded; {@code originatingEncounterId} its
 * V675 link.
 */
public record AdmissionEpisodeRow(UUID id, UUID hospitalId, UUID patientId, AdmissionType admissionType,
                                  LocalDateTime admittedAt, LocalDateTime recordedAt, UUID originatingEncounterId) {

    /** The same values from a loaded admission. */
    public static AdmissionEpisodeRow of(Admission stay) {
        return new AdmissionEpisodeRow(stay.getId(),
            stay.getHospital() != null ? stay.getHospital().getId() : null,
            stay.getPatient() != null ? stay.getPatient().getId() : null,
            stay.getAdmissionType(), stay.getAdmissionDateTime(), stay.getCreatedAt(),
            stay.getOriginatingEncounterId());
    }
}
