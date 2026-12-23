package com.example.hms.service;

import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;

import java.util.UUID;

/**
 * Aggregates the data shown in the persistent Storyboard patient banner
 * (allergies / problems / active encounter / code status). The service is
 * read-only; all source data lives in the existing clinical tables.
 */
public interface PatientStoryboardService {

    /**
     * Build the storyboard summary for a patient, optionally scoped to a hospital.
     *
     * @param patientId  patient whose chart is being viewed
     * @param hospitalId hospital scope (may be {@code null} to read across the patient's
     *                   registered hospitals — mirrors the existing patient APIs)
     * @return populated DTO; never {@code null}
     */
    PatientStoryboardDTO getStoryboard(UUID patientId, UUID hospitalId);

    /**
     * R116-RT1-M1: the part of the summary the dispense form needs (age, sex, latest weight, current allergies),
     * under the same access, sharing and cross-hospital rules as {@link #getStoryboard}.
     *
     * @param hospitalId the hospital filling the prescription; never {@code null}
     */
    com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO getDispenseStrip(UUID patientId, UUID hospitalId);

    /** Hospital-owned summary for disclosure, independent of the clicking user's treatment access. */
    PatientStoryboardDTO getHospitalReleaseStoryboard(UUID patientId, UUID hospitalId);
}
