package com.example.hms.service.support;

import com.example.hms.enums.PatientGender;
import com.example.hms.exception.RequiredFields;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.service.PatientServiceImpl;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What a writer at a hospital of another organisation than the patient's may change on the record: the clinical
 * data hospitals share, and nothing else. The record's identity, contact details, account, identifiers, home,
 * department, preferences and active state belong to its home organisation; another organisation reads some of them
 * masked and changes none of them.
 *
 * <p>A request that would change any other field is refused first ({@link #refuseProtectedChanges}): a 400 naming
 * every such field, never a change dropped while the answer says saved. A field sent back as it was read passes: the
 * stored value, its masked form (phones, e-mail), or nothing for what another organisation reads as nothing (the
 * street, the postal code, the emergency contact).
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

    /** The refusal of a protected field, in every bundle. */
    public static final String HOME_ONLY = "patient.foreignWrite.homeOnly";

    /**
     * The fields another organisation reads as nothing (ForeignOrganisationDemographics): sent back blank, they are
     * unchanged.
     */
    static final Set<String> READ_AS_BLANK = Set.of("address", "addressLine1", "addressLine2", "zipCode",
        "postalCode", "emergencyContactName", "emergencyContactPhone", "emergencyContactRelationship");

    private static final UUID NIL = new UUID(0L, 0L);

    private ForeignPatientWrite() {
    }

    /**
     * Refuses, with every field named, a full replace that changes any field but {@link #MAY_CHANGE} and
     * {@link #SCOPE}. A full replace sends every field: one left out is a change to nothing, except where the
     * request carries no stored value to send (the account and the national identifier, read by nobody; the creation-only
     * fields, which no update reads).
     */
    public static void refuseProtectedChanges(PatientRequestDTO sent, Patient stored) {
        RequiredFields refused = RequiredFields.check();
        refused.require(sent.getId() == null || sent.getId().equals(stored.getId()), "id", HOME_ONLY);
        text(refused, "firstName", sent.getFirstName(), stored.getFirstName());
        text(refused, "lastName", sent.getLastName(), stored.getLastName());
        text(refused, "middleName", sent.getMiddleName(), stored.getMiddleName());
        refused.require(sameDate(sent.getDateOfBirth(), stored.getDateOfBirth()), "dateOfBirth", HOME_ONLY);
        refused.require(sameGender(sent.getGender(), stored.getGender()), "gender", HOME_ONLY);
        text(refused, "ethnicity", sent.getEthnicity(), stored.getEthnicity());
        text(refused, "address", sent.getAddress(), stored.getAddress());
        text(refused, "addressLine1", sent.getAddressLine1(), stored.getAddressLine1());
        text(refused, "addressLine2", sent.getAddressLine2(), stored.getAddressLine2());
        text(refused, "city", sent.getCity(), stored.getCity());
        text(refused, "state", sent.getState(), stored.getState());
        text(refused, "zipCode", sent.getZipCode(), stored.getZipCode());
        text(refused, "country", sent.getCountry(), stored.getCountry());
        phone(refused, "phoneNumberPrimary", sent.getPhoneNumberPrimary(), stored.getPhoneNumberPrimary());
        phone(refused, "phoneNumberSecondary", sent.getPhoneNumberSecondary(), stored.getPhoneNumberSecondary());
        email(refused, sent.getEmail(), stored.getEmail());
        text(refused, "emergencyContactName", sent.getEmergencyContactName(), stored.getEmergencyContactName());
        phone(refused, "emergencyContactPhone", sent.getEmergencyContactPhone(), stored.getEmergencyContactPhone());
        text(refused, "emergencyContactRelationship", sent.getEmergencyContactRelationship(),
            stored.getEmergencyContactRelationship());
        UUID account = stored.getUser() != null ? stored.getUser().getId() : null;
        refused.require(unset(sent.getUserId()) || sent.getUserId().equals(account), "userId", HOME_ONLY);
        nationalId(refused, sent.getNationalUniqueId(), sent.isAllowNationalUniqueIdDuplicate(),
            sent.getNationalUniqueIdDuplicateReason());
        refused.require(unset(sent.getOrganizationId()) || sent.getOrganizationId().equals(stored.getOrganizationId()),
            "organizationId", HOME_ONLY);
        refused.require(unset(sent.getDepartmentId()) || sent.getDepartmentId().equals(stored.getDepartmentId()),
            "departmentId", HOME_ONLY);
        refused.require(sent.isActive() == stored.isActive(), "active", HOME_ONLY);
        text(refused, "preferredPharmacy", sent.getPreferredPharmacy(), stored.getPreferredPharmacy());
        // duplicateReviewReason, phoneVerificationId and insurance: read at creation only, by no update.
        refused.orThrow();
    }

    /**
     * Refuses, with every field named, a partial update that changes any field but {@link #MAY_CHANGE}. A field left
     * out is unchanged.
     */
    public static void refuseProtectedChanges(PatientProfileUpdateRequestDTO sent, Patient stored) {
        RequiredFields refused = RequiredFields.check();
        sentText(refused, "firstName", sent.getFirstName(), stored.getFirstName());
        sentText(refused, "middleName", sent.getMiddleName(), stored.getMiddleName());
        sentText(refused, "lastName", sent.getLastName(), stored.getLastName());
        refused.require(sent.getDateOfBirth() == null || sent.getDateOfBirth().equals(stored.getDateOfBirth()),
            "dateOfBirth", HOME_ONLY);
        refused.require(sent.getGender() == null || sameGender(sent.getGender(), stored.getGender()), "gender",
            HOME_ONLY);
        sentText(refused, "ethnicity", sent.getEthnicity(), stored.getEthnicity());
        if (sent.getPhoneNumberPrimary() != null) {
            phone(refused, "phoneNumberPrimary", sent.getPhoneNumberPrimary(), stored.getPhoneNumberPrimary());
        }
        if (sent.getPhoneNumberSecondary() != null) {
            phone(refused, "phoneNumberSecondary", sent.getPhoneNumberSecondary(), stored.getPhoneNumberSecondary());
        }
        if (sent.getEmail() != null) {
            email(refused, sent.getEmail(), stored.getEmail());
        }
        sentText(refused, "addressLine1", sent.getAddressLine1(), stored.getAddressLine1());
        sentText(refused, "addressLine2", sent.getAddressLine2(), stored.getAddressLine2());
        sentText(refused, "city", sent.getCity(), stored.getCity());
        sentText(refused, "state", sent.getState(), stored.getState());
        sentText(refused, "postalCode", sent.getPostalCode(), stored.getZipCode());
        sentText(refused, "country", sent.getCountry(), stored.getCountry());
        sentText(refused, "emergencyContactName", sent.getEmergencyContactName(), stored.getEmergencyContactName());
        if (sent.getEmergencyContactPhone() != null) {
            phone(refused, "emergencyContactPhone", sent.getEmergencyContactPhone(),
                stored.getEmergencyContactPhone());
        }
        sentText(refused, "emergencyContactRelationship", sent.getEmergencyContactRelationship(),
            stored.getEmergencyContactRelationship());
        nationalId(refused, sent.getNationalUniqueId(), sent.isAllowNationalUniqueIdDuplicate(),
            sent.getNationalUniqueIdDuplicateReason());
        sentText(refused, "preferredPharmacy", sent.getPreferredPharmacy(), stored.getPreferredPharmacy());
        refused.orThrow();
    }

    private static void sentText(RequiredFields refused, String field, String sent, String stored) {
        if (sent != null) {
            text(refused, field, sent, stored);
        }
    }

    private static void text(RequiredFields refused, String field, String sent, String stored) {
        refused.require(readAsSent(field, sent) || norm(sent).equals(norm(stored)), field, HOME_ONLY);
    }

    /** The stored number, the same digits, or the mask it is read as. */
    private static void phone(RequiredFields refused, String field, String sent, String stored) {
        boolean same = readAsSent(field, sent) || norm(sent).equals(norm(stored))
            || (stored != null && ((!digits(sent).isEmpty() && digits(sent).equals(digits(stored)))
                || norm(sent).equals(norm(PatientServiceImpl.maskPhone(stored)))));
        refused.require(same, field, HOME_ONLY);
    }

    /** The stored address, in any case, or the mask it is read as. */
    private static void email(RequiredFields refused, String sent, String stored) {
        boolean same = norm(sent).equalsIgnoreCase(norm(stored))
            || (stored != null && norm(sent).equals(norm(PatientServiceImpl.maskEmail(stored))));
        refused.require(same, "email", HOME_ONLY);
    }

    /**
     * The identifier is written, never read back (the answer carries its mask): any identifier sent is a change. The
     * stored one is not read here.
     */
    private static void nationalId(RequiredFields refused, String sent, boolean allowDuplicate, String reason) {
        refused.require(norm(sent).isEmpty(), "nationalUniqueId", HOME_ONLY);
        refused.require(!allowDuplicate, "allowNationalUniqueIdDuplicate", HOME_ONLY);
        refused.require(norm(reason).isEmpty(), "nationalUniqueIdDuplicateReason", HOME_ONLY);
    }

    /** A field read as nothing, sent back blank. */
    private static boolean readAsSent(String field, String sent) {
        return READ_AS_BLANK.contains(field) && norm(sent).isEmpty();
    }

    private static boolean sameDate(LocalDate sent, LocalDate stored) {
        return Objects.equals(sent, stored);
    }

    private static boolean sameGender(String sent, String stored) {
        return norm(PatientGender.normalize(sent)).equals(norm(PatientGender.normalize(stored)));
    }

    private static boolean unset(UUID id) {
        return id == null || NIL.equals(id);
    }

    private static String norm(String value) {
        return value == null ? "" : value.strip();
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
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
