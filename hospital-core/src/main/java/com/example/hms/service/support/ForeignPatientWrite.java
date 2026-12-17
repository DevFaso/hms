package com.example.hms.service.support;

import com.example.hms.model.Patient;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;

import java.util.Set;

/**
 * What a writer at a hospital of another organisation than the patient's may change on the record: the clinical
 * data hospitals share, and nothing else. The record's identity, contact details, account, identifiers, home,
 * department, preferences and active state belong to its home organisation; another organisation reads some of them
 * masked and changes none of them.
 *
 * <p>One allow-list, {@link #MAY_CHANGE}, applied to the request before anything is mapped onto the record: a full
 * replace ({@link #keepAllBut(PatientRequestDTO, Patient)}) takes every other field from the stored record, a partial
 * update ({@link #keepAllBut(PatientProfileUpdateRequestDTO)}) leaves every other field out. The shared clinical
 * fields stay subject to their own rule (a clinician of the acting hospital writes them). {@link #SCOPE} names the
 * request's where-not-what: the hospital the write is made at, never written to the record.
 *
 * <p>{@code ForeignPatientWriteGuardTest} fails when either request gains a field this class does not classify, and
 * checks that no other field reaches the record from the request.
 */
public final class ForeignPatientWrite {

    /** The request fields another organisation's writer may change: the shared clinical data. */
    public static final Set<String> MAY_CHANGE = Set.of(
        "bloodType", "allergies", "medicalHistorySummary", "careTeamNotes", "chronicConditions");

    /** Where the write is made: read, never written to the record. */
    public static final Set<String> SCOPE = Set.of("hospitalId");

    /**
     * The request fields kept as stored, by what they are. Every field of both requests is in exactly one of
     * {@link #MAY_CHANGE}, {@link #SCOPE} or here.
     */
    public static final Set<String> KEPT = Set.of(
        // identity
        "id", "firstName", "lastName", "middleName", "dateOfBirth", "gender", "ethnicity",
        // contact details and address
        "address", "addressLine1", "addressLine2", "city", "state", "zipCode", "postalCode", "country",
        "phoneNumberPrimary", "phoneNumberSecondary", "email",
        "emergencyContactName", "emergencyContactPhone", "emergencyContactRelationship",
        // account, identifiers, home and standing
        "userId", "nationalUniqueId", "allowNationalUniqueIdDuplicate", "nationalUniqueIdDuplicateReason",
        "organizationId", "departmentId", "isActive", "preferredPharmacy",
        // creation only: a duplicate decision, a verified phone, a first insurance
        "duplicateReviewReason", "phoneVerificationId", "insurance");

    private ForeignPatientWrite() {
    }

    /**
     * The full replace another organisation's writer may make: every field from the stored record, except
     * {@link #MAY_CHANGE} and {@link #SCOPE} from {@code sent}. The national ID is left empty (unchanged) and the
     * account is the stored one; nothing a creation alone reads is carried.
     */
    public static PatientRequestDTO keepAllBut(PatientRequestDTO sent, Patient stored) {
        PatientRequestDTO kept = new PatientRequestDTO();
        kept.setId(stored.getId());
        kept.setFirstName(stored.getFirstName());
        kept.setLastName(stored.getLastName());
        kept.setMiddleName(stored.getMiddleName());
        kept.setDateOfBirth(stored.getDateOfBirth());
        kept.setGender(stored.getGender());
        kept.setEthnicity(stored.getEthnicity());
        kept.setAddress(stored.getAddress());
        kept.setAddressLine1(stored.getAddressLine1());
        kept.setAddressLine2(stored.getAddressLine2());
        kept.setCity(stored.getCity());
        kept.setState(stored.getState());
        kept.setZipCode(stored.getZipCode());
        kept.setCountry(stored.getCountry());
        kept.setPhoneNumberPrimary(stored.getPhoneNumberPrimary());
        kept.setPhoneNumberSecondary(stored.getPhoneNumberSecondary());
        kept.setEmail(stored.getEmail());
        kept.setEmergencyContactName(stored.getEmergencyContactName());
        kept.setEmergencyContactPhone(stored.getEmergencyContactPhone());
        kept.setEmergencyContactRelationship(stored.getEmergencyContactRelationship());
        kept.setUserId(stored.getUser() != null ? stored.getUser().getId() : null);
        kept.setNationalUniqueId(null);
        kept.setAllowNationalUniqueIdDuplicate(false);
        kept.setNationalUniqueIdDuplicateReason(null);
        kept.setOrganizationId(stored.getOrganizationId());
        kept.setDepartmentId(stored.getDepartmentId());
        kept.setActive(stored.isActive());
        kept.setPreferredPharmacy(stored.getPreferredPharmacy());
        kept.setDuplicateReviewReason(null);
        kept.setPhoneVerificationId(null);
        kept.setInsurance(null);

        kept.setBloodType(sent.getBloodType());
        kept.setAllergies(sent.getAllergies());
        kept.setMedicalHistorySummary(sent.getMedicalHistorySummary());
        kept.setCareTeamNotes(sent.getCareTeamNotes());
        kept.setChronicConditions(sent.getChronicConditions());
        kept.setHospitalId(sent.getHospitalId());
        return kept;
    }

    /** The partial update another organisation's writer may make: every field but {@link #MAY_CHANGE} left out. */
    public static void keepAllBut(PatientProfileUpdateRequestDTO sent) {
        sent.setFirstName(null);
        sent.setMiddleName(null);
        sent.setLastName(null);
        sent.setDateOfBirth(null);
        sent.setGender(null);
        sent.setEthnicity(null);
        sent.setPhoneNumberPrimary(null);
        sent.setPhoneNumberSecondary(null);
        sent.setEmail(null);
        sent.setAddressLine1(null);
        sent.setAddressLine2(null);
        sent.setCity(null);
        sent.setState(null);
        sent.setPostalCode(null);
        sent.setCountry(null);
        sent.setEmergencyContactName(null);
        sent.setEmergencyContactPhone(null);
        sent.setEmergencyContactRelationship(null);
        sent.setNationalUniqueId(null);
        sent.setAllowNationalUniqueIdDuplicate(false);
        sent.setNationalUniqueIdDuplicateReason(null);
        sent.setPreferredPharmacy(null);
    }
}
