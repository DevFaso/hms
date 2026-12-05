package com.example.hms.model.pharmacy;

import com.example.hms.enums.PartnerSmsConsentMethod;
import com.example.hms.model.BaseEntity;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * K4-M3 rule (a): the patient's consent to one SMS offer of one prescription to one pharmacy (V496).
 *
 * <p>Immutable once written (no setters): a new consent is a new row, and the gate reads the latest one for
 * the prescription and the pharmacy. What it records follows section 6.4 of the research note: the line
 * covered (as a fingerprint the gate compares with the prescription when the SMS leaves), the pharmacy the
 * patient chose, that the free-choice and SMS-risk statements were read, who attested, when, how, in what
 * language, and the result of the sensitive-medicine check that ran first.
 */
@Entity
@Table(
    name = "partner_sms_consents",
    schema = "clinical",
    indexes = {
        @Index(name = "idx_partner_sms_consent_rx_pharmacy", columnList = "prescription_id, pharmacy_id"),
        @Index(name = "idx_partner_sms_consent_patient", columnList = "patient_id")
    }
)
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"prescription", "pharmacy", "patient", "hospital", "attestedBy", "representativeName"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class PartnerSmsConsent extends BaseEntity {

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "prescription_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_partner_sms_consent_prescription"))
    private Prescription prescription;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pharmacy_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_partner_sms_consent_pharmacy"))
    private Pharmacy pharmacy;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "patient_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_partner_sms_consent_patient"))
    private Patient patient;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "hospital_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_partner_sms_consent_hospital"))
    private Hospital hospital;

    /** The line covered: a hash of medicine, strength, form and quantity, compared again when the SMS leaves. */
    @NotNull
    @Column(name = "line_fingerprint", nullable = false, length = 64)
    private String lineFingerprint;

    /** The SMS template version the consent was given for (what the pharmacy will read). */
    @NotNull
    @Column(name = "template_version", nullable = false, length = 40)
    private String templateVersion;

    /** The free-choice statement (« vous pouvez aller dans la pharmacie de votre choix ») was read. */
    @Column(name = "free_choice_statement_read", nullable = false)
    private boolean freeChoiceStatementRead;

    /** The SMS-risk statement (not encrypted; the pharmacy phone may be shared) was read. */
    @Column(name = "sms_risk_statement_read", nullable = false)
    private boolean smsRiskStatementRead;

    /** The version of the statements read, so a later wording change does not rewrite what was said. */
    @NotNull
    @Column(name = "statement_version", nullable = false, length = 40)
    private String statementVersion;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "method", nullable = false, length = 20)
    private PartnerSmsConsentMethod method;

    /** The patient's reply message id, for {@link PartnerSmsConsentMethod#PATIENT_REPLY} only. */
    @Column(name = "patient_reply_message_id", length = 120)
    private String patientReplyMessageId;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "attested_by_user_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_partner_sms_consent_attested_by"))
    private User attestedBy;

    /** The attesting staff member's role at the time (e.g. ROLE_PHARMACIST). */
    @Column(name = "attested_by_role", length = 60)
    private String attestedByRole;

    @NotNull
    @Column(name = "attested_at", nullable = false)
    private LocalDateTime attestedAt;

    /** FR, MOORE, DIOULA, FULFULDE or OTHER. */
    @NotNull
    @Column(name = "language", nullable = false, length = 20)
    private String language;

    @Column(name = "interpreter_used", nullable = false)
    private boolean interpreterUsed;

    /** Who consented for the patient (a parent, a guardian), when it was not the patient. Encrypted at rest. */
    @Convert(converter = EncryptedStringConverter.class)
    @Column(name = "representative_name", columnDefinition = "TEXT")
    private String representativeName;

    @Column(name = "representative_relationship", length = 60)
    private String representativeRelationship;

    /** The sensitive-medicine check that ran before the consent was taken: always NONE on a stored row. */
    @NotNull
    @Column(name = "sensitive_check_result", nullable = false, length = 30)
    private String sensitiveCheckResult;

    @NotNull
    @Column(name = "sensitive_catalogue_version", nullable = false, length = 40)
    private String sensitiveCatalogueVersion;
}
