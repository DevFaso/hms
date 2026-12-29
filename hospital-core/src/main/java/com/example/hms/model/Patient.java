package com.example.hms.model;

import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.index.PatientIdentifierIndexListener;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.tenant.TenantEntityListener;
import com.example.hms.security.tenant.TenantScoped;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.BatchSize;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(
    name = "patients",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_patient_email", columnList = "email"),
        @Index(name = "idx_patient_phone_primary", columnList = "phone_number_primary"),
        @Index(name = "idx_patient_user", columnList = "user_id"),
        @Index(name = "idx_patient_national_unique_id_hash", columnList = "national_unique_id_hash"),
        @Index(name = "idx_patient_email_bidx", columnList = "email_bidx"),
        @Index(name = "idx_patient_phone_primary_e164_bidx", columnList = "phone_primary_e164_bidx"),
        @Index(name = "idx_patient_phone_primary_sub8_bidx", columnList = "phone_primary_sub8_bidx"),
        @Index(name = "idx_patient_phone_secondary_e164_bidx", columnList = "phone_secondary_e164_bidx"),
        @Index(name = "idx_patient_phone_secondary_sub8_bidx", columnList = "phone_secondary_sub8_bidx"),
        @Index(name = "idx_patient_family_key_bidx", columnList = "family_key_bidx"),
        @Index(name = "idx_patient_national_health_code_bidx", columnList = "national_health_code_bidx")
    }
)
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@EntityListeners({TenantEntityListener.class, PatientIdentifierIndexListener.class})
@ToString(exclude = {
    "user", "hospitalRegistrations", "appointments", "encounters",
    "billingInvoices", "patientInsurances", "labOrders", "allergyEntries",
    "nationalUniqueId", "nationalUniqueIdHash", "nationalHealthCode", "nationalHealthCodeBidx", "verifiedSmsRecipient", "verifiedEmailRecipient",
    "emailBidx", "phonePrimaryE164Bidx", "phonePrimarySub8Bidx", "phoneSecondaryE164Bidx",
    "phoneSecondarySub8Bidx", "familyKeyBidx", "nameBidx", "searchIndexKeyId"
})
public class Patient extends BaseEntity implements TenantScoped {

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "national_unique_id", columnDefinition = "TEXT")
    private String nationalUniqueId;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "national_unique_id_hash", length = 76)
    private String nationalUniqueIdHash;

    /**
     * V810: the code a national health system knows the patient by (the one a referring health post
     * wrote on the referral), as {@code NationalHealthCode} normalises it. Optional, free text, not
     * unique: two records holding the same code are shown to the desk, never merged or linked.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "national_health_code", columnDefinition = "TEXT")
    private String nationalHealthCode;

    /** Entry of {@link #nationalHealthCode} ({@code BlindIndex.Label.PATIENT_HEALTH_CODE}); see the blind indexes below. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "national_health_code_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String nationalHealthCodeBidx;

    @NotBlank @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "first_name", nullable = false, columnDefinition = "TEXT")
    private String firstName;

    @NotBlank @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "last_name", nullable = false, columnDefinition = "TEXT")
    private String lastName;

    @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "middle_name", columnDefinition = "TEXT")
    private String middleName;

    /** QA D1592: today is a possible birth date - a baby a delivery registers is born today. */
    @NotNull @jakarta.validation.constraints.PastOrPresent
    @Column(name = "date_of_birth", nullable = false)
    private LocalDate dateOfBirth;

    @Size(max = 10)
    @Column(name = "gender", length = 10)
    private String gender;

    @Column(name = "address", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String address;

    @Size(max = 255)
    @Column(name = "address_line1", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String addressLine1;

    @Size(max = 255)
    @Column(name = "address_line2", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String addressLine2;

    @Size(max = 100) @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "city", columnDefinition = "TEXT")
    private String city;

    @Size(max = 100) @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "state", columnDefinition = "TEXT")
    private String state;

    @Size(max = 100) @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "zip_code", columnDefinition = "TEXT")
    private String zipCode;

    @Size(max = 100) @Column(name = "country", length = 100)
    private String country;

    /**
     * Self-reported, free text, optional (Tier 2 item 38). Deliberately not
     * an enum — the patient's own words, never a schema-invented taxonomy.
     * Encrypted at rest (free text can carry anything the patient said);
     * TEXT because the AES-GCM+Base64 payload outgrows the plaintext cap.
     */
    @Size(max = 100)
    @Column(name = "ethnicity", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String ethnicity;

    @NotBlank @Size(max = 100)
    // Not unique (QA D926): a child carries the mother's number. The database
    // never had the constraint (V1); only the H2 test schema did.
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "phone_number_primary", columnDefinition = "TEXT", nullable = false)
    private String phoneNumberPrimary;

    @Size(max = 100)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "phone_number_secondary", columnDefinition = "TEXT")
    private String phoneNumberSecondary;

    // Nullable since V107: phone-first patients have no email address.
    @Email(message = "{validation.email.invalid}") @Size(max = 150)
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "email", columnDefinition = "TEXT", unique = true)
    private String email;

    /** Set when a registration SMS OTP was confirmed for the primary phone (V107). */
    @Column(name = "phone_verified_at")
    private LocalDateTime phoneVerifiedAt;

    /** Exact recipient confirmed for clinical notices; legacy registration stamps alone are not proof. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "verified_sms_recipient", columnDefinition = "TEXT")
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String verifiedSmsRecipient;

    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "verified_email_recipient", columnDefinition = "TEXT")
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String verifiedEmailRecipient;

    public void setPhoneNumberPrimary(String value) {
        if (!java.util.Objects.equals(phoneNumberPrimary, value)) {
            verifiedSmsRecipient = null;
            phoneVerifiedAt = null;
        }
        phoneNumberPrimary = value;
    }

    public void setEmail(String value) {
        if (!java.util.Objects.equals(email, value)) verifiedEmailRecipient = null;
        email = value;
    }

    /* ── Blind indexes (V530): keyed, one-way entries of the identifiers above, written by
       PatientIdentifierIndexListener on every insert and update while an index key is configured.
       Never set by hand, never serialised, never logged. All null when nothing is indexed. ── */

    /** Entry of {@link #email} ({@code BlindIndex.Label.PATIENT_EMAIL}). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "email_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String emailBidx;

    /** Entry of {@link #phoneNumberPrimary}, the whole international number. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "phone_primary_e164_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String phonePrimaryE164Bidx;

    /** Entry of {@link #phoneNumberPrimary}, its national subscriber digits: narrows candidates only. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "phone_primary_sub8_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String phonePrimarySub8Bidx;

    /** Entry of {@link #phoneNumberSecondary}, the whole international number. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "phone_secondary_e164_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String phoneSecondaryE164Bidx;

    /** Entry of {@link #phoneNumberSecondary}, its national subscriber digits. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "phone_secondary_sub8_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String phoneSecondarySub8Bidx;

    /** Entry of the family name as the duplicate check blocks on it. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "family_key_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String familyKeyBidx;

    /**
     * Entry of the whole name (first, middle, last). The name search tokens are made from the same
     * words, so a row whose name no longer gives this entry has tokens to rewrite.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "name_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String nameBidx;

    /**
     * The id of the index key this row's entries and name search tokens were made under; null while
     * the row is not indexed. A row whose id is not the active key's is the next rebuild run's to redo.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "search_index_key_id", length = 32)
    private String searchIndexKeyId;

    @Size(max = 100)
    @Column(name = "emergency_contact_name", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String emergencyContactName;

    @Size(max = 20)
    @Column(name = "emergency_contact_phone", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String emergencyContactPhone;

    @Size(max = 50)
    @Column(name = "emergency_contact_relationship", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String emergencyContactRelationship;

    @Size(max = 5)
    @Column(name = "blood_type", length = 5)
    private String bloodType;

    @Size(max = 2048)
    @Column(name = "allergies", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String allergies;

    @Size(max = 2048)
    @Column(name = "medical_history_summary", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String medicalHistorySummary;

    @Size(max = 255)
    @Column(name = "preferred_pharmacy", length = 255)
    private String preferredPharmacy;

    @Size(max = 2000)
    @Column(name = "care_team_notes", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String careTeamNotes;

    @Size(max = 2048)
    @Column(name = "chronic_conditions", columnDefinition = "TEXT")
    @Convert(converter = EncryptedStringConverter.class)
    private String chronicConditions;

    /** Resuscitation status, e.g. FULL_CODE, DNR, DNI, COMFORT_ONLY. */
    @Column(name = "code_status", length = 30)
    private String codeStatus;

    /* ── Patient photo (V126). A storage path, DELIBERATELY not a public
       URL: /uploads/** is served permitAll, and a patient photo is PHI —
       the binary is streamed through the authenticated
       GET /patients/{id}/photo endpoint instead. ─────────────────────── */

    @Column(name = "photo_file_path", length = 1024)
    private String photoFilePath;

    @Column(name = "photo_content_type", length = 100)
    private String photoContentType;

    @Column(name = "photo_updated_at")
    private java.time.LocalDateTime photoUpdatedAt;

    @Column(name = "organization_id")
    private UUID organizationId;

    /**
     * The FIRST hospital this patient was registered at. Informational since
     * E9 #57: the tenant filter scopes a patient by their registrations
     * ({@code TenantScopeSpecification#patientScope}), so a patient linked to a
     * second hospital is visible there without this column changing. Do not
     * key any access rule on it.
     */
    @Column(name = "hospital_id")
    private UUID hospitalId;

    @Column(name = "department_id")
    private UUID departmentId;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    /**
     * When this patient died (V135, Tier 2 item 29).
     *
     * <p>Deliberately a flag ON THE PATIENT rather than a join to
     * {@code DeathRecord}: every sweep and worklist that must skip the dead
     * reads it, and those need a column scan rather than a join. Reaching for a
     * join in a safety check is how the cross-tenant holes in lab acknowledge
     * and read-back happened.
     *
     * <p>Distinct from {@link #active}, which is an administrative
     * soft-delete. A deceased patient's record stays fully readable — their
     * chart is still evidence, and the mortality register is built from it.
     */
    @Column(name = "deceased_at")
    private LocalDateTime deceasedAt;

    public boolean isDeceased() {
        return deceasedAt != null;
    }

    /**
     * E8 #54 — a restricted chart (VIP, staff member, own or family record):
     * every read at the hospital needs a live break-the-glass session, even
     * from staff with a registration-based relationship. Set by a hospital
     * administrator with a reason; plain columns, no association, so the
     * policy can read it without a join or a lazy proxy.
     */
    @Builder.Default
    @Column(name = "chart_restricted", nullable = false)
    private boolean chartRestricted = false;

    @Column(name = "chart_restriction_reason", length = 512)
    private String chartRestrictionReason;

    @Column(name = "chart_restricted_at")
    private LocalDateTime chartRestrictedAt;

    @Column(name = "chart_restricted_by_user_id")
    private UUID chartRestrictedByUserId;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true,
        foreignKey = @ForeignKey(name = "fk_patient_user"))
    private User user;

    /**
     * Batch-loaded: a FHIR Patient search maps a page of up to 50 patients,
     * and each walks this collection (its MRN identifier).
     */
    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    @BatchSize(size = 50)
    private Set<PatientHospitalRegistration> hospitalRegistrations = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<Appointment> appointments = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<Encounter> encounters = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<BillingInvoice> billingInvoices = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<PatientInsurance> patientInsurances = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<LabOrder> labOrders = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<PatientAllergy> allergyEntries = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "patient", cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<PatientVitalSign> vitalSignCaptures = new HashSet<>();

    /* ---------- Lifecycle normalization ---------- */
    @PrePersist @PreUpdate
    private void normalize() {
        if (email != null) email = email.trim().toLowerCase();
        if (firstName != null) firstName = firstName.trim();
        if (middleName != null) middleName = middleName.trim();
        if (lastName != null) lastName = lastName.trim();
        if (gender != null) gender = gender.trim();
        if (bloodType != null) bloodType = bloodType.trim().toUpperCase();
        if (phoneNumberPrimary != null) phoneNumberPrimary = phoneNumberPrimary.trim();
        if (phoneNumberSecondary != null) phoneNumberSecondary = phoneNumberSecondary.trim();
        if (emergencyContactPhone != null) emergencyContactPhone = emergencyContactPhone.trim();
        if (addressLine1 != null) addressLine1 = addressLine1.trim();
        if (addressLine2 != null) addressLine2 = addressLine2.trim();
        if (preferredPharmacy != null) preferredPharmacy = preferredPharmacy.trim();
    }

    /* ---------- Convenience helpers ---------- */

    public boolean isRegisteredInHospital(UUID hospitalId) {
        if (hospitalId == null || hospitalRegistrations == null) return false;
        return hospitalRegistrations.stream()
            .filter(reg -> reg != null && reg.getHospital() != null && reg.getHospital().getId() != null)
            .anyMatch(reg -> hospitalId.equals(reg.getHospital().getId()) && reg.isActive());
    }

    public String getMrnForHospital(UUID hospitalId) {
        if (hospitalId == null || hospitalRegistrations == null) return null;
        return hospitalRegistrations.stream()
            .filter(reg -> reg != null && reg.getHospital() != null && reg.getHospital().getId() != null)
            .filter(reg -> hospitalId.equals(reg.getHospital().getId()))
            .map(PatientHospitalRegistration::getMrn)
            .findFirst()
            .orElse(null);
    }

    public Hospital getPrimaryHospital() {
        if (hospitalRegistrations == null) return null;
        return hospitalRegistrations.stream()
            .filter(reg -> reg != null && reg.isActive())
            .map(PatientHospitalRegistration::getHospital)
            .filter(h -> h != null && h.getId() != null)
            .findFirst()
            .orElse(null);
    }

    @Transient
    public String getFullName() {
        String f = firstName != null ? firstName.trim() : "";
        String m = middleName != null && !middleName.isBlank() ? (" " + middleName.trim()) : "";
        String l = lastName != null ? (" " + lastName.trim()) : "";
        String full = (f + m + l).trim();
        return full.isEmpty() ? null : full;
    }

    @Override
    public UUID getTenantOrganizationId() {
        return organizationId;
    }

    @Override
    public UUID getTenantHospitalId() {
        return hospitalId;
    }

    @Override
    public UUID getTenantDepartmentId() {
        return departmentId;
    }

    @Override
    public void applyTenantScope(HospitalContext context) {
        HospitalContext effectiveContext = (context != null) ? context : HospitalContext.empty();

        if (organizationId == null && effectiveContext.getActiveOrganizationId() != null) {
            organizationId = effectiveContext.getActiveOrganizationId();
        }
        if (hospitalId == null && ActingScopeResolver.pinnedHospitalIdOf(effectiveContext) != null) {
            hospitalId = ActingScopeResolver.pinnedHospitalIdOf(effectiveContext);
        }
        if (departmentId == null && !effectiveContext.getPermittedDepartmentIds().isEmpty()) {
            departmentId = effectiveContext.getPermittedDepartmentIds().iterator().next();
        }

        Hospital primaryHospital = getPrimaryHospital();
        if (hospitalId == null && primaryHospital != null && primaryHospital.getId() != null) {
            hospitalId = primaryHospital.getId();
        }
        if (organizationId == null && primaryHospital != null && primaryHospital.getOrganization() != null
            && primaryHospital.getOrganization().getId() != null) {
            organizationId = primaryHospital.getOrganization().getId();
        }
    }
}
