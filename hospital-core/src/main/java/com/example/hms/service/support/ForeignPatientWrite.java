package com.example.hms.service.support;

import com.example.hms.enums.PatientGender;
import com.example.hms.exception.RequiredFields;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.service.PatientServiceImpl;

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
 * every such field, never a change dropped while the answer says saved. A field left out, or sent back as this writer
 * reads it, passes; a field is compared only with what this writer reads (ForeignOrganisationDemographics):
 * <ul>
 *   <li>read in clear (the names, the date of birth, the city): compared with the stored value;</li>
 *   <li>read masked ({@link #READ_MASKED}): compared with the mask;</li>
 *   <li>read as nothing, or not part of the answer ({@link #NOT_READ}): compared with nothing, any value is
 *       refused.</li>
 * </ul>
 * So a refusal says only that the field belongs to the home organisation, never anything of the stored value.
 *
 * <p>One allow-list, {@link #MAY_CHANGE}, applied to the request before anything is mapped onto the record: a full
 * replace ({@link #keepAllBut(PatientRequestDTO, Patient)}) takes every other field from the stored record, a partial
 * update ({@link #keepAllBut(PatientProfileUpdateRequestDTO)}) leaves every other field out. The shared clinical
 * fields stay subject to their own rule (a clinician of the acting hospital writes them). {@link #SCOPE} names the
 * request's where-not-what: the hospital the write is made at, never written to the record.
 *
 * <p>{@code ForeignPatientWriteGuardTest} fails when either request gains a field this class does not classify,
 * checks that no other field reaches the record from the request, and reads the shaped answer itself to hold
 * {@link #READ_MASKED} and {@link #NOT_READ} to it.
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
        "nationalHealthCode", "allowNationalHealthCodeDuplicate", "nationalHealthCodeDuplicateReason",
        "organizationId", "departmentId", "isActive", "preferredPharmacy",
        // creation only: a duplicate decision, a verified phone, a first insurance
        "duplicateReviewReason", "phoneVerificationId", "insurance");

    /** The refusal of a protected field, in every bundle. */
    public static final String HOME_ONLY = "patient.foreignWrite.homeOnly";

    /** The fields another organisation reads masked: sent back, only the mask is the value it read. */
    public static final Set<String> READ_MASKED = Set.of("phoneNumberPrimary", "phoneNumberSecondary", "email");

    /**
     * The fields another organisation reads as nothing, or that no answer carries to it: the street, the postal
     * code, the emergency contact, the account, the national identifier and the home organisation. Left out or
     * blank, they are unchanged; any value is refused, without reading the stored one. The organisation the answer
     * does carry is the reader's own hospital's, and sent back unchanged it passes (QA R109-04).
     */
    public static final Set<String> NOT_READ = Set.of("address", "addressLine1", "addressLine2", "zipCode",
        "postalCode", "emergencyContactName", "emergencyContactPhone", "emergencyContactRelationship", "userId",
        "nationalUniqueId", "allowNationalUniqueIdDuplicate", "nationalUniqueIdDuplicateReason",
        "nationalHealthCode", "allowNationalHealthCodeDuplicate", "nationalHealthCodeDuplicateReason", "organizationId");

    private static final UUID NIL = new UUID(0L, 0L);

    private ForeignPatientWrite() {
    }

    /**
     * Refuses, with every field named, a full replace that changes any field but {@link #MAY_CHANGE} and
     * {@link #SCOPE}. A full replace sends every field this writer reads in clear: one left out is a change to
     * nothing. A field it reads masked or not at all may be left out.
     *
     * <p>QA R109-04: the answer this writer reads names an organisation, its own hospital's
     * ({@code PatientMapper.organizationIdShownAt}), never the record's home. A record sent back exactly as read
     * carries that value, which passes, as leaving it out does; any other value is refused, the home organisation's
     * too, with the same answer.
     *
     * @param organizationIdShown the organisation the answer at the acting hospital names; {@code null} when no answer
     *                            there names one (then only leaving it out passes)
     */
    public static void refuseProtectedChanges(PatientRequestDTO sent, Patient stored, UUID organizationIdShown) {
        RequiredFields refused = RequiredFields.check();
        refused.require(sent.getId() == null || sent.getId().equals(stored.getId()), "id", HOME_ONLY);
        clear(refused, "firstName", sent.getFirstName(), stored.getFirstName());
        clear(refused, "lastName", sent.getLastName(), stored.getLastName());
        clear(refused, "middleName", sent.getMiddleName(), stored.getMiddleName());
        refused.require(Objects.equals(sent.getDateOfBirth(), stored.getDateOfBirth()), "dateOfBirth", HOME_ONLY);
        refused.require(sameGender(sent.getGender(), stored.getGender()), "gender", HOME_ONLY);
        clear(refused, "ethnicity", sent.getEthnicity(), stored.getEthnicity());
        clear(refused, "city", sent.getCity(), stored.getCity());
        clear(refused, "state", sent.getState(), stored.getState());
        clear(refused, "country", sent.getCountry(), stored.getCountry());
        refused.require(unset(sent.getDepartmentId()) || sent.getDepartmentId().equals(stored.getDepartmentId()),
            "departmentId", HOME_ONLY);
        refused.require(sent.isActive() == stored.isActive(), "active", HOME_ONLY);
        clear(refused, "preferredPharmacy", sent.getPreferredPharmacy(), stored.getPreferredPharmacy());

        contacts(refused, sent.getPhoneNumberPrimary(), sent.getPhoneNumberSecondary(), sent.getEmail(), stored);

        notRead(refused, "address", sent.getAddress());
        notRead(refused, "addressLine1", sent.getAddressLine1());
        notRead(refused, "addressLine2", sent.getAddressLine2());
        notRead(refused, "zipCode", sent.getZipCode());
        notRead(refused, "emergencyContactName", sent.getEmergencyContactName());
        notRead(refused, "emergencyContactPhone", sent.getEmergencyContactPhone());
        notRead(refused, "emergencyContactRelationship", sent.getEmergencyContactRelationship());
        refused.require(unset(sent.getUserId()), "userId", HOME_ONLY);
        refused.require(unset(sent.getOrganizationId())
            || (organizationIdShown != null && sent.getOrganizationId().equals(organizationIdShown)),
            "organizationId", HOME_ONLY);
        nationalId(refused, sent.getNationalUniqueId(), sent.isAllowNationalUniqueIdDuplicate(),
            sent.getNationalUniqueIdDuplicateReason());
        healthCode(refused, sent.getNationalHealthCode(), sent.isAllowNationalHealthCodeDuplicate(),
            sent.getNationalHealthCodeDuplicateReason());
        // duplicateReviewReason, phoneVerificationId and insurance: read at creation only, by no update.
        refused.orThrow();
    }

    /**
     * Refuses, with every field named, a partial update that changes any field but {@link #MAY_CHANGE}. A field left
     * out is unchanged.
     */
    public static void refuseProtectedChanges(PatientProfileUpdateRequestDTO sent, Patient stored) {
        RequiredFields refused = RequiredFields.check();
        sentClear(refused, "firstName", sent.getFirstName(), stored.getFirstName());
        sentClear(refused, "middleName", sent.getMiddleName(), stored.getMiddleName());
        sentClear(refused, "lastName", sent.getLastName(), stored.getLastName());
        refused.require(sent.getDateOfBirth() == null || sent.getDateOfBirth().equals(stored.getDateOfBirth()),
            "dateOfBirth", HOME_ONLY);
        refused.require(sent.getGender() == null || sameGender(sent.getGender(), stored.getGender()), "gender",
            HOME_ONLY);
        sentClear(refused, "ethnicity", sent.getEthnicity(), stored.getEthnicity());
        sentClear(refused, "city", sent.getCity(), stored.getCity());
        sentClear(refused, "state", sent.getState(), stored.getState());
        sentClear(refused, "country", sent.getCountry(), stored.getCountry());
        sentClear(refused, "preferredPharmacy", sent.getPreferredPharmacy(), stored.getPreferredPharmacy());

        contacts(refused, sent.getPhoneNumberPrimary(), sent.getPhoneNumberSecondary(), sent.getEmail(), stored);

        notRead(refused, "addressLine1", sent.getAddressLine1());
        notRead(refused, "addressLine2", sent.getAddressLine2());
        notRead(refused, "postalCode", sent.getPostalCode());
        notRead(refused, "emergencyContactName", sent.getEmergencyContactName());
        notRead(refused, "emergencyContactPhone", sent.getEmergencyContactPhone());
        notRead(refused, "emergencyContactRelationship", sent.getEmergencyContactRelationship());
        nationalId(refused, sent.getNationalUniqueId(), sent.isAllowNationalUniqueIdDuplicate(),
            sent.getNationalUniqueIdDuplicateReason());
        healthCode(refused, sent.getNationalHealthCode(), sent.isAllowNationalHealthCodeDuplicate(),
            sent.getNationalHealthCodeDuplicateReason());
        refused.orThrow();
    }

    /** The contacts read masked: left out, or the mask this writer reads. */
    private static void contacts(RequiredFields refused, String primary, String secondary, String email,
                                 Patient stored) {
        masked(refused, "phoneNumberPrimary", primary, PatientServiceImpl.maskPhone(stored.getPhoneNumberPrimary()));
        masked(refused, "phoneNumberSecondary", secondary,
            PatientServiceImpl.maskPhone(stored.getPhoneNumberSecondary()));
        masked(refused, "email", email, PatientServiceImpl.maskEmail(stored.getEmail()));
    }

    /** A field read in clear: the stored value. */
    private static void clear(RequiredFields refused, String field, String sent, String stored) {
        refused.require(norm(sent).equals(norm(stored)), field, HOME_ONLY);
    }

    private static void sentClear(RequiredFields refused, String field, String sent, String stored) {
        if (sent != null) {
            clear(refused, field, sent, stored);
        }
    }

    /** A field read masked: left out, or the mask itself. The stored value is refused as any other would be. */
    private static void masked(RequiredFields refused, String field, String sent, String mask) {
        refused.require(sent == null || norm(sent).equals(norm(mask)), field, HOME_ONLY);
    }

    /** A field this writer does not read: left out or blank. Takes no stored value, so it can tell nothing of it. */
    private static void notRead(RequiredFields refused, String field, String sent) {
        refused.require(norm(sent).isEmpty(), field, HOME_ONLY);
    }

    /** The identifier and its duplicate decision: written, never read back. */
    private static void nationalId(RequiredFields refused, String sent, boolean allowDuplicate, String reason) {
        notRead(refused, "nationalUniqueId", sent);
        refused.require(!allowDuplicate, "allowNationalUniqueIdDuplicate", HOME_ONLY);
        notRead(refused, "nationalUniqueIdDuplicateReason", reason);
    }

    /** The national health code and its duplicate decision: written by the home organisation, never read back. */
    private static void healthCode(RequiredFields refused, String sent, boolean allowDuplicate, String reason) {
        notRead(refused, "nationalHealthCode", sent);
        refused.require(!allowDuplicate, "allowNationalHealthCodeDuplicate", HOME_ONLY);
        notRead(refused, "nationalHealthCodeDuplicateReason", reason);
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
        kept.setNationalHealthCode(null);
        kept.setAllowNationalHealthCodeDuplicate(false);
        kept.setNationalHealthCodeDuplicateReason(null);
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
        sent.setNationalHealthCode(null);
        sent.setAllowNationalHealthCodeDuplicate(false);
        sent.setNationalHealthCodeDuplicateReason(null);
        sent.setPreferredPharmacy(null);
    }
}
