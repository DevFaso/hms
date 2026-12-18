package com.example.hms.service;

import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.DoctorPatientRecordDTO;
import com.example.hms.payload.dto.DoctorPatientRecordRequestDTO;
import com.example.hms.payload.dto.PatientAllergyRequestDTO;
import com.example.hms.payload.dto.PatientAllergyResponseDTO;
import com.example.hms.payload.dto.PatientDiagnosisRequestDTO;
import com.example.hms.payload.dto.PatientDiagnosisUpdateRequestDTO;
import com.example.hms.payload.dto.PatientProblemResponseDTO;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.ChartRestrictionRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.PatientSearchCriteria;
import com.example.hms.payload.dto.PatientTimelineAccessRequestDTO;
import com.example.hms.payload.dto.PatientTimelineResponseDTO;
import com.example.hms.payload.dto.RegistrationMatchDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

public interface PatientService {

    List<PatientResponseDTO> getAllPatients(UUID hospitalId, Locale locale);

    PatientResponseDTO getPatientById(UUID id, UUID hospitalId, Locale locale);

    /**
     * Retrieve a patient by ID without enforcing hospital scope.
     * Used by cross-hospital workflows such as patient consent management.
     */
    PatientResponseDTO getPatientByIdUnscoped(UUID id, Locale locale);

    PatientResponseDTO createPatient(PatientRequestDTO patientRequestDTO, Locale locale);

    /**
     * QA D1592: the record of a baby a recorded delivery registers, judged by
     * the identity rules like a desk registration. Called by
     * PatientAccountRegistrationService.registerNewborn only.
     */
    PatientResponseDTO createNewbornPatient(PatientRequestDTO patientRequestDTO, Locale locale);

    PatientResponseDTO updatePatient(UUID id, PatientRequestDTO patientRequestDTO, Locale locale);

    /** E8 #54 — restrict or lift the restriction on a chart; the administrator's act, audited by convention. */
    PatientResponseDTO setChartRestriction(UUID id, ChartRestrictionRequestDTO request, UUID actorUserId, UUID hospitalId);

    PatientResponseDTO patchPatient(UUID id, PatientProfileUpdateRequestDTO request, UUID hospitalId, Locale locale);

    /** Superseded addresses, newest move first (Tier 2 item 38). */
    java.util.List<com.example.hms.payload.dto.PatientAddressHistoryDTO> getAddressHistory(
            UUID patientId, UUID hospitalId);

    void deletePatient(UUID id, Locale locale);

    @Transactional(readOnly = true)
    List<PatientResponseDTO> searchPatients(PatientSearchCriteria criteria, int page, int size, Locale locale);

    // ✅ New Methods for Hospital Context
    boolean isRegisteredInHospital(UUID patientId, UUID hospitalId);

    Optional<String> getMrnForHospital(UUID patientId, UUID hospitalId);

    List<PatientResponseDTO> getPatientsByHospital(UUID hospitalId, Locale locale);

    Page<PatientResponseDTO> getPatientPageByHospital(UUID hospitalId, Boolean activeOnly, Pageable pageable);

    void backfillMissingPatients();

    PatientResponseDTO createPatientByStaff(PatientRequestDTO dto, Locale locale);

    /**
     * QA D4806 (r82): {@link #createPatientByStaff} for a person whose existing account holds staff roles at another
     * hospital, identified at the desk. Only {@code ExistingAccountPatientRegistrationService} calls it.
     */
    PatientResponseDTO createPatientOnConfirmedStaffAccount(PatientRequestDTO dto, java.util.Locale locale);

    List<PatientResponseDTO> lookupPatients(
        String identifier,
        String email,
        String phone,
        String username,
        String mrn,
        UUID hospitalId,
        Locale locale
    );

    /**
     * Exact-match search across ALL hospitals used by the registration form to
     * offer "link existing patient" instead of creating a duplicate. Returns a
     * privacy-minimal, masked projection — never the full patient record.
     *
     * @param hospitalId the registering hospital, used only to flag
     *     {@code alreadyRegisteredHere}; may be null (super-admin, no pin).
     */
    List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, UUID hospitalId);

    /**
     * QA D1061 / D1064: the match with the form's name and date of birth: each
     * phone or e-mail match says whether it is the same person, and the same
     * name and date of birth at another hospital of the organisation is
     * proposed even when the phone differs.
     */
    List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, String firstName,
                                                       String lastName, java.time.LocalDate dateOfBirth,
                                                       UUID hospitalId);

    /**
     * The match with the national ID the form has typed too. A record whose home is another organisation is
     * proposed only when the names, the date of birth and a phone or national ID all match it (every one typed
     * matching); otherwise the answer is as if it did not exist.
     */
    List<RegistrationMatchDTO> findRegistrationMatches(String email, String phone, String firstName,
                                                       String lastName, java.time.LocalDate dateOfBirth,
                                                       String nationalUniqueId, UUID hospitalId);

    PatientTimelineResponseDTO getDoctorTimeline(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        PatientTimelineAccessRequestDTO request
    );

    DoctorPatientRecordDTO getDoctorRecord(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        UserRoleHospitalAssignment assignment,
        DoctorPatientRecordRequestDTO request
    );

    List<PatientAllergyResponseDTO> getPatientAllergies(UUID patientId, UUID hospitalId, UUID requesterUserId);

    /**
     * QA D504 — true when the patient's sharing opt-out holds other hospitals'
     * allergy rows back from this reader (no break-the-glass override), so the
     * response can say the list is not the whole record.
     */
    boolean foreignAllergiesWithheld(UUID patientId, UUID hospitalId, UUID requesterUserId);

    /**
     * QA D504: true when the patient's sharing opt-out narrows every clinical
     * list read at this hospital to its own rows (nothing overrides it).
     */
    boolean foreignRecordsWithheld(UUID patientId, UUID hospitalId, UUID requesterUserId);

    PatientAllergyResponseDTO createPatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        PatientAllergyRequestDTO request
    );

    PatientAllergyResponseDTO updatePatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID allergyId,
        UUID requesterUserId,
        PatientAllergyRequestDTO request
    );

    void deactivatePatientAllergy(
        UUID patientId,
        UUID hospitalId,
        UUID allergyId,
        UUID requesterUserId,
        String reason
    );

    List<PatientProblemResponseDTO> listPatientDiagnoses(UUID patientId, UUID hospitalId, boolean includeHistorical);

    PatientProblemResponseDTO createPatientDiagnosis(
        UUID patientId,
        UUID hospitalId,
        UUID requesterUserId,
        PatientDiagnosisRequestDTO request
    );

    PatientProblemResponseDTO updatePatientDiagnosis(
        UUID patientId,
        UUID hospitalId,
        UUID diagnosisId,
        UUID requesterUserId,
        PatientDiagnosisUpdateRequestDTO request
    );

    void deletePatientDiagnosis(UUID patientId, UUID hospitalId, UUID diagnosisId, UUID requesterUserId, String reason);
}
