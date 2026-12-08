package com.example.hms.architecture;

import com.example.hms.model.BaseEntity;
import com.example.hms.model.HospitalYearSequence;
import com.example.hms.model.converter.SealedJsonListConverter;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import jakarta.persistence.Convert;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Transient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every stored text that identifies a person is encrypted, or says why it is not.
 *
 * <p>The scan reads every {@code String} field of every {@code @Entity}, {@code @Embeddable} and
 * {@code @MappedSuperclass}. A field whose name carries a word of the identifier vocabulary (name, phone,
 * email, mrn, policy, address, ...) must be one of:
 * <ul>
 *   <li><b>encrypted</b>: {@code @Convert} with {@code EncryptedStringConverter}, a subclass of it
 *       ({@code EncryptedIdentifierConverter}) or one of the two other key-ring converters;</li>
 *   <li><b>pending</b> ({@link #PENDING}): one of the 47 columns the identifier-encryption work will
 *       encrypt. The list only shrinks: a field leaves it in the change that encrypts it, and nothing
 *       is added to it;</li>
 *   <li><b>allowed</b> ({@link #ALLOWED}): readable on purpose, with the reason next to it;</li>
 * </ul>
 * A new field with such a name is in none of them, so the build fails until it is encrypted or
 * justified. An entry that no longer matches a readable field fails too, so the lists stay true.
 *
 * <p>Working plan: docs/plan/identifier-encryption-plan.md (private).
 */
@DisplayName("Identifier columns are encrypted, pending encryption, or allowed with a reason")
class IdentifierColumnEncryptionGuardTest {

    /** A field name carrying one of these words holds, by its name, something that identifies a person. */
    private static final Set<String> VOCABULARY = Set.of(
        "name", "names", "surname", "username", "phone", "mobile", "telephone", "msisdn", "fax", "email",
        "mail", "mrn", "policy", "member", "subscriber", "alias", "contact", "contacts", "national",
        "passport", "guardian", "kin", "relative", "witness", "recipient", "recipients", "address", "city",
        "zip", "postal");

    /** The words of a camel-case name: {@code phoneNumberPrimary} is phone, number, primary. */
    private static final Pattern WORD = Pattern.compile("[A-Z]?[a-z0-9]+|[A-Z]+(?![a-z])");

    /** How many columns were pending when the work started. The list only shrinks from here. */
    private static final int PENDING_AT_START = 47;

    /**
     * To encrypt, each with a blind index for its lookups: 17 columns. Then to encrypt with no index: 27
     * columns. Four of them ({@code Patient.state}, {@code PatientInsurance.groupNumber},
     * {@code EligibilityCheck.payerResponseText}, {@code PrescriptionTransmission.payload}) are outside
     * the name vocabulary and are held here by name.
     */
    private static final Set<String> PENDING = Set.of(
        "Patient.firstName", "Patient.lastName", "Patient.middleName", "Patient.phoneNumberPrimary",
        "Patient.phoneNumberSecondary", "Patient.email", "PatientHospitalRegistration.mrn",
        "PatientHospitalRegistration.patientFullName", "PatientInsurance.policyNumber",
        "EmpiIdentityAlias.aliasValue",
        "UserRecoveryContact.contactValue", "PhoneOtpChallenge.phoneNumber",
        "Patient.city", "Patient.state", "Patient.zipCode", "PatientInsurance.groupNumber",
        "PatientInsurance.subscriberName", "PatientGuarantor.fullName", "PatientGuarantor.phone",
        "PatientGuarantor.email", "PatientGuarantor.address", "InsurerClaimLine.patientMrn",
        "InsurerClaimLine.policyNumber", "EligibilityCheck.memberId", "EligibilityCheck.payerResponseText",
        "BirthPlan.patientName", "InBasketItem.patientName", "PatientFamilyHistory.relativeName",
        "PatientTreatmentConsent.signedName", "AdvanceDirective.witnessName",
        "ObgynReferral.patientContactSnapshot", "ObgynReferral.midwifeContactSnapshot",
        "HighRiskCareTeamMember.name", "HighRiskCareTeamMember.contact", "HighRiskSupportResource.name",
        "HighRiskSupportResource.contact", "EmpiMasterIdentity.mrnSnapshot", "EmailChangeRequest.pendingEmail",
        "PrescriptionTransmission.payload",
        // Found by this scan and ruled on: a patient's former city (as Patient.city), a readable copy of
        // staff e-mail addresses (as User.email), and a free-text number typed on a discharge summary,
        // which nothing holds to the facility's own.
        "PatientAddressHistory.city", "ReportDefinition.recipients", "FollowUpAppointmentEntry.phoneNumber");

    private static final String STAFF_SNAPSHOT =
        "the professional or account holder who acted, kept on the record as it was signed; not a"
        + " patient identifier";

    private static final String USERNAME =
        "a sign-in handle: the token subject, joined on throughout; stays readable by decision,"
        + " and new patient accounts get an opaque one";

    private static final String AUDIT_TRAIL =
        "the append-only audit trail: accountability data that must stay readable and searchable"
        + " for its retention; rows cannot be rewritten. Patient identifiers are kept out of its"
        + " free text going forward";

    private static final String IP_ADDRESS =
        "a technical trace, needed to investigate a security event";

    private static final String ESTABLISHMENT =
        "establishment or business contact data (a hospital, department, ward, pharmacy,"
        + " organisation, insurer or other system), not a person's";

    private static final String THING_NAME =
        "the name of a thing (a medicine, a test, a catalogue entry, a rule, a role, a report),"
        + " not of a person";

    private static final String FILE_NAME =
        "the display name of a stored file, as uploaded or generated; free text, not a structured"
        + " identifier";

    private static final String ATTRIBUTE =
        "a coded or low-cardinality attribute (a relationship, a blood group, an operator, a"
        + " contact method), not an identifier";

    private static final String ONE_WAY =
        "already one-way or masked when it is written";

    private static final Map<String, String> ALLOWED = allowed();

    private static Map<String, String> allowed() {
        Map<String, String> allowed = new LinkedHashMap<>();
        // staff snapshot
        allowed.put("AdvanceDirective.physicianName", STAFF_SNAPSHOT);
        allowed.put("BloodUnit.returnRecordedByName", STAFF_SNAPSHOT);
        allowed.put("DeathDispute.disputedByName", STAFF_SNAPSHOT);
        allowed.put("DeathDispute.resolvedByName", STAFF_SNAPSHOT);
        allowed.put("DeathRecord.enteredInErrorByName", STAFF_SNAPSHOT);
        allowed.put("EncounterNote.authorName", STAFF_SNAPSHOT);
        allowed.put("EncounterNote.signedByName", STAFF_SNAPSHOT);
        allowed.put("EncounterNoteAddendum.authorName", STAFF_SNAPSHOT);
        allowed.put("FollowUpAppointmentEntry.providerName", STAFF_SNAPSHOT);
        allowed.put("HospitalRuleSignoff.signerName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.cancelledByName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.checkedInByName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.duplicateOverrideByName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.orderingProviderName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.performedByName", STAFF_SNAPSHOT);
        allowed.put("ImagingOrder.requestedByName", STAFF_SNAPSHOT);
        allowed.put("ImagingReportStatusHistory.changedByName", STAFF_SNAPSHOT);
        allowed.put("InBasketItem.orderingProviderName", STAFF_SNAPSHOT);
        allowed.put("NurseHandoff.completedByName", STAFF_SNAPSHOT);
        allowed.put("NurseHandoff.createdByName", STAFF_SNAPSHOT);
        allowed.put("NurseHandoff.recipientName", STAFF_SNAPSHOT);
        allowed.put("NursingNote.authorName", STAFF_SNAPSHOT);
        allowed.put("NursingNote.signedByName", STAFF_SNAPSHOT);
        allowed.put("NursingNoteAddendum.authorName", STAFF_SNAPSHOT);
        allowed.put("NursingTask.completedByName", STAFF_SNAPSHOT);
        allowed.put("NursingTask.createdByName", STAFF_SNAPSHOT);
        allowed.put("OrderReviewHold.decidedByName", STAFF_SNAPSHOT);
        allowed.put("PatientHospitalRegistration.attendingPhysicianName", STAFF_SNAPSHOT);
        allowed.put("PatientProblemHistory.changedByName", STAFF_SNAPSHOT);
        allowed.put("PharmacyFill.prescriberName", STAFF_SNAPSHOT);
        allowed.put("PlatformRequest.requesterName", STAFF_SNAPSHOT);
        allowed.put("PostpartumObservation.signoffName", STAFF_SNAPSHOT);
        allowed.put("StockCount.appliedByName", STAFF_SNAPSHOT);
        allowed.put("StockCount.closedByName", STAFF_SNAPSHOT);
        allowed.put("StockCount.recordedByName", STAFF_SNAPSHOT);
        // username
        allowed.put("AuditSavedSearch.ownerUsername", USERNAME);
        allowed.put("FhirBulkExportJob.requestedByUsername", USERNAME);
        allowed.put("Notification.recipientUsername", USERNAME);
        allowed.put("PlatformDowntimeState.activatedByUsername", USERNAME);
        allowed.put("ReferralEvent.actorUsername", USERNAME);
        allowed.put("SecurityRevocation.lastRevokedByUsername", USERNAME);
        allowed.put("User.username", USERNAME);
        // audit trail
        allowed.put("AuditEventLog.userName", AUDIT_TRAIL);
        allowed.put("AuditEventLog.impersonatorUsername", AUDIT_TRAIL);
        allowed.put("AuditEventLog.hospitalName", AUDIT_TRAIL);
        allowed.put("AuditEventLog.roleName", AUDIT_TRAIL);
        allowed.put("AuditEventLog.resourceName", AUDIT_TRAIL);
        // ip address
        allowed.put("AuditEventLog.ipAddress", IP_ADDRESS);
        allowed.put("DigitalSignature.ipAddress", IP_ADDRESS);
        allowed.put("FrontendAuditEvent.ipAddress", IP_ADDRESS);
        allowed.put("PasswordResetToken.ipAddress", IP_ADDRESS);
        allowed.put("SignatureAuditEntry.ipAddress", IP_ADDRESS);
        // establishment
        allowed.put("Department.email", ESTABLISHMENT);
        allowed.put("Department.name", ESTABLISHMENT);
        allowed.put("Department.phoneNumber", ESTABLISHMENT);
        allowed.put("DepartmentTranslation.name", ESTABLISHMENT);
        allowed.put("Hospital.address", ESTABLISHMENT);
        allowed.put("Hospital.city", ESTABLISHMENT);
        allowed.put("Hospital.email", ESTABLISHMENT);
        allowed.put("Hospital.name", ESTABLISHMENT);
        allowed.put("Hospital.pacsAuthUsername", ESTABLISHMENT);
        allowed.put("Hospital.phoneNumber", ESTABLISHMENT);
        allowed.put("Hospital.tenantSchemaName", ESTABLISHMENT);
        allowed.put("Hospital.zipCode", ESTABLISHMENT);
        allowed.put("Organization.name", ESTABLISHMENT);
        allowed.put("Organization.primaryContactEmail", ESTABLISHMENT);
        allowed.put("Organization.primaryContactPhone", ESTABLISHMENT);
        allowed.put("Pharmacy.addressLine1", ESTABLISHMENT);
        allowed.put("Pharmacy.addressLine2", ESTABLISHMENT);
        allowed.put("Pharmacy.city", ESTABLISHMENT);
        allowed.put("Pharmacy.email", ESTABLISHMENT);
        allowed.put("Pharmacy.name", ESTABLISHMENT);
        allowed.put("Pharmacy.phoneNumber", ESTABLISHMENT);
        allowed.put("Pharmacy.postalCode", ESTABLISHMENT);
        allowed.put("PharmacyFill.pharmacyAddress", ESTABLISHMENT);
        allowed.put("PharmacyFill.pharmacyName", ESTABLISHMENT);
        allowed.put("PharmacyFill.pharmacyPhone", ESTABLISHMENT);
        allowed.put("Prescription.pharmacyAddress", ESTABLISHMENT);
        allowed.put("Prescription.pharmacyContact", ESTABLISHMENT);
        allowed.put("Prescription.pharmacyName", ESTABLISHMENT);
        allowed.put("GeneralReferral.targetFacilityName", ESTABLISHMENT);
        allowed.put("PlatformOwnership.ownerContactEmail", ESTABLISHMENT);
        allowed.put("Ward.name", ESTABLISHMENT);
        allowed.put("Payer.name", ESTABLISHMENT);
        allowed.put("PayerPlan.name", ESTABLISHMENT);
        allowed.put("PatientInsurance.providerName", ESTABLISHMENT);
        allowed.put("InsurerClaimLine.planName", ESTABLISHMENT);
        allowed.put("ImagingReport.externalSystemName", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressCity", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressLot", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressParcelle", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressRegion", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressSecteur", ESTABLISHMENT);
        allowed.put("ProviderVerification.addressSection", ESTABLISHMENT);
        allowed.put("ProviderVerification.companyPhone", ESTABLISHMENT);
        allowed.put("ProviderVerification.legalName", ESTABLISHMENT);
        allowed.put("ProviderVerification.managerName", ESTABLISHMENT);
        allowed.put("ProviderVerification.responsibleProfessionalName", ESTABLISHMENT);
        allowed.put("ProviderVerification.tradeName", ESTABLISHMENT);
        // thing name
        allowed.put("AdmissionOrderSet.name", THING_NAME);
        allowed.put("AuditSavedSearch.name", THING_NAME);
        allowed.put("BpaProtocol.name", THING_NAME);
        allowed.put("Dispense.medicationName", THING_NAME);
        allowed.put("DrugInteraction.drug1Name", THING_NAME);
        allowed.put("DrugInteraction.drug2Name", THING_NAME);
        allowed.put("HighRiskMedicationLog.medicationName", THING_NAME);
        allowed.put("LabInstrument.name", THING_NAME);
        allowed.put("LabInventoryItem.name", THING_NAME);
        allowed.put("LabTestDefinition.name", THING_NAME);
        allowed.put("MedicationAdministrationRecord.medicationName", THING_NAME);
        allowed.put("MedicationCatalogItem.brandName", THING_NAME);
        allowed.put("MedicationCatalogItem.genericName", THING_NAME);
        allowed.put("MedicationCatalogItem.nameFr", THING_NAME);
        allowed.put("MedicationCatalogItem.tallManName", THING_NAME);
        allowed.put("MedicationReconciliationEntry.medicationName", THING_NAME);
        allowed.put("MicroIsolate.organismName", THING_NAME);
        allowed.put("MicroSusceptibility.antibioticName", THING_NAME);
        allowed.put("OrganizationSecurityPolicy.name", THING_NAME);
        allowed.put("OrganizationSecurityRule.name", THING_NAME);
        allowed.put("PendingTestResultEntry.testName", THING_NAME);
        allowed.put("Permission.name", THING_NAME);
        allowed.put("PharmacyFill.medicationName", THING_NAME);
        allowed.put("PlatformReleaseWindow.name", THING_NAME);
        allowed.put("Prescription.medicationDisplayName", THING_NAME);
        allowed.put("Prescription.medicationName", THING_NAME);
        allowed.put("ProInstrument.name", THING_NAME);
        allowed.put("ProcedureOrder.procedureName", THING_NAME);
        allowed.put("ReferenceCatalog.name", THING_NAME);
        allowed.put("ReportDefinition.name", THING_NAME);
        allowed.put("Role.name", THING_NAME);
        allowed.put("SecurityPolicyApproval.policyName", THING_NAME);
        allowed.put("SecurityRuleSet.name", THING_NAME);
        allowed.put("ServiceTranslation.name", THING_NAME);
        allowed.put("StockCount.medicationNameEn", THING_NAME);
        allowed.put("StockCount.medicationNameFr", THING_NAME);
        allowed.put("SubscriptionPlan.name", THING_NAME);
        allowed.put("Treatment.name", THING_NAME);
        allowed.put("VisitType.name", THING_NAME);
        // file name
        allowed.put("ChatAttachment.displayName", FILE_NAME);
        allowed.put("FhirBulkExportFile.fileName", FILE_NAME);
        allowed.put("GeneralReferralAttachment.displayName", FILE_NAME);
        allowed.put("ImagingReportAttachment.fileName", FILE_NAME);
        allowed.put("PatientChartAttachment.fileName", FILE_NAME);
        allowed.put("PatientUploadedDocument.displayName", FILE_NAME);
        allowed.put("PriceListImport.fileName", FILE_NAME);
        allowed.put("ReferralAttachment.displayName", FILE_NAME);
        // attribute
        allowed.put("CashSessionCount.mobileMoneyOperator", ATTRIBUTE);
        allowed.put("IncompatibleReleaseDecision.recipientAbo", ATTRIBUTE);
        allowed.put("IncompatibleReleaseDecision.recipientRh", ATTRIBUTE);
        allowed.put("InsurerClaimLine.subscriberRelationship", ATTRIBUTE);
        allowed.put("PatientInsurance.subscriberRelationship", ATTRIBUTE);
        allowed.put("PatientFamilyHistory.relativeGender", ATTRIBUTE);
        allowed.put("PostpartumCarePlan.followUpContactMethod", ATTRIBUTE);
        allowed.put("PostpartumObservation.followUpContactMethod", ATTRIBUTE);
        // one way
        allowed.put("EmailChangeSend.addressHash", ONE_WAY);
        allowed.put("Patient.nationalUniqueIdHash", ONE_WAY);
        // The blind-index entries of the patient's e-mail address and phone numbers: keyed hashes.
        allowed.put("User.emailBidx", ONE_WAY);
        allowed.put("User.nameBidx", ONE_WAY);
        allowed.put("User.phoneE164Bidx", ONE_WAY);
        allowed.put("Patient.emailBidx", ONE_WAY);
        allowed.put("Patient.nameBidx", ONE_WAY);
        allowed.put("Patient.phonePrimaryE164Bidx", ONE_WAY);
        allowed.put("Patient.phonePrimarySub8Bidx", ONE_WAY);
        allowed.put("Patient.phoneSecondaryE164Bidx", ONE_WAY);
        allowed.put("Patient.phoneSecondarySub8Bidx", ONE_WAY);
        allowed.put("SmsDeliveryReceipt.recipientMasked", ONE_WAY);
        return allowed;
    }

    /** Every persistent {@code String} field, as {@code Class.field}. */
    private static final Map<String, Field> STRING_FIELDS = new TreeMap<>();

    private static final List<Class<?>> MAPPED_CLASSES = new ArrayList<>();

    @BeforeAll
    static void scan() throws ClassNotFoundException {
        // The stock provider keeps concrete classes only: an abstract @MappedSuperclass or abstract
        // @Entity root, whose fields every subclass stores, would never be read.
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(Embeddable.class));
        scanner.addIncludeFilter(new AnnotationTypeFilter(MappedSuperclass.class));
        for (BeanDefinition candidate : scanner.findCandidateComponents("com.example.hms")) {
            MAPPED_CLASSES.add(Class.forName(candidate.getBeanClassName()));
        }
        assertThat(MAPPED_CLASSES).as("the mapped classes are found, or the scan checks nothing")
            .hasSizeGreaterThan(250);
        assertThat(MAPPED_CLASSES).as("abstract mapped classes are read too: their fields are stored by"
            + " every subclass").contains(BaseEntity.class, HospitalYearSequence.class);
        List<String> clashes = new ArrayList<>();
        for (Class<?> type : MAPPED_CLASSES) {
            for (Field field : stringFields(type)) {
                String key = key(field);
                boolean matters = namesAnIdentifier(field.getName()) || PENDING.contains(key);
                if (STRING_FIELDS.put(key, field) != null && matters) {
                    clashes.add(key);
                }
            }
        }
        assertThat(clashes).as("two mapped classes with one simple name declare the same identifier field:"
            + " the lists here name a field as Class.field and could not tell them apart").isEmpty();
    }

    private static List<Field> stringFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            boolean persistent = !Modifier.isStatic(field.getModifiers()) && !Modifier.isTransient(field.getModifiers())
                && !field.isAnnotationPresent(Transient.class);
            if (persistent && field.getType() == String.class) {
                fields.add(field);
            }
        }
        return fields;
    }

    private static String key(Field field) {
        return field.getDeclaringClass().getSimpleName() + "." + field.getName();
    }

    static boolean namesAnIdentifier(String fieldName) {
        Matcher words = WORD.matcher(fieldName);
        while (words.find()) {
            if (VOCABULARY.contains(words.group().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean encrypted(Field field) {
        Convert convert = field.getAnnotation(Convert.class);
        if (convert == null) {
            return false;
        }
        Class<?> converter = convert.converter();
        return EncryptedStringConverter.class.isAssignableFrom(converter)
            || SealedJsonListConverter.class.equals(converter) || TotpSecretEncryptor.class.equals(converter);
    }

    /** The identifier-named, readable fields of {@code types} that no list accounts for. */
    private static Set<String> unlisted(Collection<Class<?>> types) {
        Set<String> unlisted = new TreeSet<>();
        for (Class<?> type : types) {
            for (Field field : stringFields(type)) {
                String key = key(field);
                boolean listed = PENDING.contains(key) || ALLOWED.containsKey(key);
                if (namesAnIdentifier(field.getName()) && !encrypted(field) && !listed) {
                    unlisted.add(key);
                }
            }
        }
        return unlisted;
    }

    @Test
    @DisplayName("an identifier-named text field is encrypted, pending or allowed")
    void everyIdentifierFieldIsAccountedFor() {
        assertThat(unlisted(MAPPED_CLASSES))
            .as("These fields are named like something that identifies a person and are stored readable."
                + " Encrypt each with @Convert(converter = EncryptedIdentifierConverter.class) (and a blind"
                + " index if it is looked up), or add it to ALLOWED with the reason it stays readable")
            .isEmpty();
    }

    /** A class shaped like an entity that gained an identifier nobody listed. */
    @SuppressWarnings("unused")
    private static final class UnlistedProbe {
        private String guardianPhone;
        private String nextOfKinName;
        private String status;
        @Convert(converter = EncryptedStringConverter.class)
        private String witnessEmail;
    }

    @Test
    @DisplayName("a new identifier field that nobody listed is reported")
    void aNewUnlistedIdentifierFieldFails() {
        assertThat(unlisted(List.of(UnlistedProbe.class)))
            .containsExactly("UnlistedProbe.guardianPhone", "UnlistedProbe.nextOfKinName");
    }

    @Test
    @DisplayName("the vocabulary reads the words of a field name, not its letters")
    void theVocabularyMatchesWholeWords() {
        assertThat(List.of("firstName", "phoneNumberPrimary", "emailAddress", "patientMRN", "mrnSnapshot",
            "zipCode", "nextOfKin", "username", "primaryContactPhone"))
            .allMatch(IdentifierColumnEncryptionGuardTest::namesAnIdentifier);
        assertThat(List.of("status", "renamedAt", "emailed", "capacity", "addressed", "membership", "payload"))
            .noneMatch(IdentifierColumnEncryptionGuardTest::namesAnIdentifier);
    }

    @Test
    @DisplayName("the pending list is the 47 columns still to encrypt, and only shrinks")
    void thePendingListOnlyShrinks() {
        assertThat(PENDING).as("nothing is added to the pending list: a new identifier field is encrypted"
            + " when it is added, or allowed with a reason").hasSizeLessThanOrEqualTo(PENDING_AT_START);
        List<String> stale = new ArrayList<>();
        for (String key : PENDING) {
            Field field = STRING_FIELDS.get(key);
            if (field == null || encrypted(field)) {
                stale.add(key);
            }
        }
        assertThat(stale).as("remove these from PENDING: the field is encrypted now, or is gone").isEmpty();
    }

    @Test
    @DisplayName("every allowed entry still names a readable identifier field")
    void noListEntryIsStale() {
        Set<String> stale = new TreeSet<>();
        Set<String> listed = new TreeSet<>(ALLOWED.keySet());
        for (String key : listed) {
            Field field = STRING_FIELDS.get(key);
            if (field == null || encrypted(field) || !namesAnIdentifier(field.getName())) {
                stale.add(key);
            }
        }
        assertThat(stale).as("remove these entries: the field is gone, renamed or encrypted").isEmpty();
    }

    @Test
    @DisplayName("a field is on one list only, and every entry has its reason")
    void theListsAreDisjointAndReasoned() {
        assertThat(ALLOWED.keySet()).doesNotContainAnyElementsOf(PENDING);
        assertThat(ALLOWED.values()).allMatch(reason -> reason != null && reason.length() > 20);
    }
}
