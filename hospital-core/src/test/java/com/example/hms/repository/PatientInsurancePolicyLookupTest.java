package com.example.hms.repository;

import com.example.hms.enums.EligibilityCheckType;
import com.example.hms.enums.EligibilityScheme;
import com.example.hms.enums.EligibilityStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.InsurerClaimLine;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientGuarantor;
import com.example.hms.model.PatientInsurance;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.insurance.EligibilityCheck;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.IdentifierEncryptionSwitch;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.IndexTestKeys;
import com.example.hms.security.index.InsurancePolicyIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The six lookups of a patient's policy by its number answer the same whether the number is compared in
 * SQL (no index key), compared as stored over the patient's rows (an index key), or stored encrypted as
 * well (the switch on): the whole number, whatever its case, within the lookup's own scope. The row's
 * index entry is written but never decides an answer.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@DisplayName("Policy lookups: the same answer with no index key, with an index key, and encrypted")
class PatientInsurancePolicyLookupTest {

    /** How the policy number is stored and looked up. */
    enum Mode {
        /** No index key, nothing encrypted: today's behaviour. */
        COMPARED_IN_SQL,
        /** An index key: the lookups compare the stored number of the patient's rows. Stored readable. */
        INDEXED,
        /** An index key and the switch on: the number is stored encrypted. */
        ENCRYPTED
    }

    @Autowired private PatientInsuranceRepository insurances;
    @Autowired private TestEntityManager em;
    @Autowired private JdbcTemplate jdbc;

    private EncryptionKeyRing indexRingBefore;
    private EncryptionKeyRing fieldRingBefore;
    private boolean switchBefore;

    private Hospital hospitalA;
    private Hospital hospitalB;
    private UserRoleHospitalAssignment deskA;
    private UserRoleHospitalAssignment deskB;
    private Patient awa;
    private Patient binta;
    private int seq;

    @BeforeEach
    void setUp() {
        indexRingBefore = BlindIndexKeyHolder.getRing();
        fieldRingBefore = EncryptionKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        BlindIndexKeyHolder.setRingForTesting(null);
        IdentifierEncryptionSwitch.setForTesting(false);
        byte[] fieldKey = new byte[32];
        java.util.Arrays.fill(fieldKey, (byte) 0x5a);
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("field",
            Base64.getEncoder().encodeToString(fieldKey), "list", "", "active", "", EncryptionKeyRing.Encoding.BASE64));

        Organization organization = em.persist(Organization.builder()
            .name("Réseau Police").code("ORG-POL").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospitalA = hospital(organization, "HPOLA", "+22655571");
        hospitalB = hospital(organization, "HPOLB", "+22655572");
        Role role = em.persist(Role.builder().name("Accueil").code("ROLE_RECEPTIONIST").description("Accueil").build());
        deskA = assignment(user("accueil-a"), hospitalA, role);
        deskB = assignment(user("accueil-b"), hospitalB, role);
        awa = patient("Awa", "Kaboré");
        binta = patient("Binta", "Sawadogo");
    }

    @AfterEach
    void tearDown() {
        BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
    }

    private void enter(Mode mode) {
        BlindIndexKeyHolder.setRingForTesting(mode == Mode.COMPARED_IN_SQL ? null : IndexTestKeys.single());
        IdentifierEncryptionSwitch.setForTesting(mode == Mode.ENCRYPTED);
    }

    private Hospital hospital(Organization organization, String code, String phone) {
        return em.persist(Hospital.builder().name("Clinique " + code).code(code).city("Ouagadougou")
            .country("Burkina Faso").address("1 rue Fictive").phoneNumber(phone)
            .email(code.toLowerCase() + "@clinique.test").organization(organization).build());
    }

    private User user(String name) {
        seq++;
        return em.persist(User.builder().username(name + seq).passwordHash("hashed-password")
            .email(name + seq + "@police.test").firstName("Compte").lastName("Fictif")
            .phoneNumber("+22678110" + String.format("%03d", seq)).isActive(true).build());
    }

    private UserRoleHospitalAssignment assignment(User user, Hospital hospital, Role role) {
        seq++;
        return em.persist(UserRoleHospitalAssignment.builder().assignmentCode("ASSIGN-POL" + seq)
            .description("accueil").user(user).hospital(hospital).role(role).startDate(LocalDate.now())
            .assignedAt(LocalDateTime.now()).active(true).build());
    }

    private Patient patient(String firstName, String lastName) {
        return em.persist(Patient.builder().firstName(firstName).lastName(lastName)
            .dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F").country("Burkina Faso")
            .phoneNumberPrimary("+22670110" + String.format("%03d", ++seq)).user(user("patiente")).build());
    }

    private PatientInsurance coverage(Patient patient, UserRoleHospitalAssignment desk, String payerCode,
                                      String providerName, String policyNumber) {
        return em.persist(PatientInsurance.builder().patient(patient).assignment(desk).payerCode(payerCode)
            .providerName(providerName).policyNumber(policyNumber).groupNumber("GRP-" + payerCode)
            .subscriberName("Souscripteur " + payerCode).build());
    }

    private String stored(String column, UUID id) {
        return jdbc.queryForObject("SELECT " + column + " FROM clinical.patient_insurances WHERE id = ?",
            String.class, id);
    }

    @ParameterizedTest
    @EnumSource(Mode.class)
    @DisplayName("each of the six lookups finds the policy by its whole number, whatever its case, in its scope")
    void theSixLookupsAnswerTheSameInEveryMode(Mode mode) {
        enter(mode);
        UUID atA = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A").getId();
        UUID untagged = coverage(awa, null, "SONAR", "Sonar Vie", "ZX 900").getId();
        coverage(awa, deskB, "CNAM", "Mutuelle Faso", "B-777");
        coverage(binta, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A");
        em.flush();
        em.clear();
        UUID a = hospitalA.getId();
        UUID b = hospitalB.getId();
        UUID patient = awa.getId();

        // 1. By insurer name, as this hospital holds it.
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "mutuelle faso", "POL-123/a")).map(PatientInsurance::getId).contains(atA);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, b, "Mutuelle Faso", "Pol-123/A")).as("another hospital's row is not found").isEmpty();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "Mutuelle Faso", "POL123A")).as("the whole number: its separators count").isEmpty();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "Autre Mutuelle", "Pol-123/A")).isEmpty();

        // 2. By insurer name, tagged to no hospital yet.
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, "SONAR VIE", "zx 900")).map(PatientInsurance::getId).contains(untagged);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, "Sonar Vie", "ZX900")).isEmpty();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, "Mutuelle Faso", "Pol-123/A")).as("a tagged row is not an untagged one").isEmpty();

        // 3. Whether the hospital holds the number for the patient.
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, "pol-123/a", a)).isTrue();
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, "pol-123/a", b)).isFalse();
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, "b-777", b)).isTrue();
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, "B777", b)).isFalse();

        // 4. By payer code, as this hospital holds it.
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "cnam", "POL-123/A")).map(PatientInsurance::getId).contains(atA);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "cnam", "B-777")).as("hospital B's policy is not found at A").isEmpty();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "SONAR", "Pol-123/A")).isEmpty();

        // 5. By payer code, tagged to no hospital yet.
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, "sonar", "ZX 900")).map(PatientInsurance::getId).contains(untagged);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, "sonar", "ZX 9000")).isEmpty();

        // 6. Whether the patient holds this policy of this payer.
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, "cnam", "b-777")).isTrue();
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, "sonar", "b-777")).isFalse();
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            binta.getId(), "CNAM", "B-777")).as("another patient's policy").isFalse();

        // What the table holds in this mode.
        assertThat(stored("policy_number_bidx", atA) != null).isEqualTo(mode != Mode.COMPARED_IN_SQL);
        if (mode == Mode.ENCRYPTED) {
            assertThat(stored("policy_number", atA)).startsWith("gcm").doesNotContain("Pol-123");
            assertThat(stored("group_number", atA)).startsWith("gcm").doesNotContain("GRP");
            assertThat(stored("subscriber_name", atA)).startsWith("gcm").doesNotContain("Souscripteur");
        } else {
            assertThat(stored("policy_number", atA)).isEqualTo("Pol-123/A");
            assertThat(stored("group_number", atA)).isEqualTo("GRP-CNAM");
            assertThat(stored("subscriber_name", atA)).isEqualTo("Souscripteur CNAM");
        }
        PatientInsurance read = insurances.findById(atA).orElseThrow();
        assertThat(read.getPolicyNumber()).isEqualTo("Pol-123/A");
        assertThat(read.getGroupNumber()).isEqualTo("GRP-CNAM");
        assertThat(read.getSubscriberName()).isEqualTo("Souscripteur CNAM");
    }

    private String stored(String table, String column, UUID id) {
        return jdbc.queryForObject("SELECT " + column + " FROM " + table + " WHERE id = ?", String.class, id);
    }

    @ParameterizedTest
    @EnumSource(Mode.class)
    @DisplayName("the guarantor, the bordereau line snapshot and the eligibility check are stored as the switch "
        + "says, and read back the same")
    void theOtherInsuranceIdentifiersFollowTheSwitch(Mode mode) {
        enter(mode);
        UUID guarantor = em.persist(PatientGuarantor.builder().patient(awa).hospital(hospitalA)
            .fullName("Moussa Kaboré").relationship("PERE").phone("+226 70 22 33 44")
            .email("moussa.k@example.org").address("Secteur 12, Ouagadougou").build()).getId();
        UUID line = em.persist(InsurerClaimLine.builder().hospitalId(hospitalA.getId()).batchId(UUID.randomUUID())
            .shareId(UUID.randomUUID()).invoiceId(UUID.randomUUID()).invoiceItemId(UUID.randomUUID())
            .claimedAmount(new BigDecimal("8000")).patientName("Awa Kaboré").patientMrn("MRN-000123")
            .policyNumber("Pol-123/A").subscriberName("Moussa Kaboré").build()).getId();
        UUID check = em.persist(EligibilityCheck.builder().patient(awa).hospital(hospitalA)
            .scheme(EligibilityScheme.MUTUELLE_BF).checkType(EligibilityCheckType.COVERAGE)
            .status(EligibilityStatus.ELIGIBLE).requestedAt(LocalDateTime.now()).memberId("MBR-55-901")
            .payerResponseText("Adhérente à jour, Awa Kaboré").build()).getId();
        em.flush();
        em.clear();

        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("Moussa Kaboré", stored("clinical.patient_guarantors", "full_name", guarantor));
        raw.put("+226 70 22 33 44", stored("clinical.patient_guarantors", "phone", guarantor));
        raw.put("moussa.k@example.org", stored("clinical.patient_guarantors", "email", guarantor));
        raw.put("Secteur 12, Ouagadougou", stored("clinical.patient_guarantors", "address", guarantor));
        raw.put("MRN-000123", stored("billing.insurer_claim_lines", "patient_mrn", line));
        raw.put("Pol-123/A", stored("billing.insurer_claim_lines", "policy_number", line));
        raw.put("MBR-55-901", stored("clinical.eligibility_checks", "member_id", check));
        raw.put("Adhérente à jour, Awa Kaboré", stored("clinical.eligibility_checks", "payer_response_text", check));
        raw.forEach((plain, inTable) -> {
            if (mode == Mode.ENCRYPTED) {
                assertThat(inTable).startsWith("gcm").doesNotContain(plain);
            } else {
                assertThat(inTable).isEqualTo(plain);
            }
        });

        PatientGuarantor readGuarantor = em.find(PatientGuarantor.class, guarantor);
        assertThat(List.of(readGuarantor.getFullName(), readGuarantor.getPhone(), readGuarantor.getEmail(),
            readGuarantor.getAddress())).containsExactly("Moussa Kaboré", "+226 70 22 33 44",
            "moussa.k@example.org", "Secteur 12, Ouagadougou");
        InsurerClaimLine readLine = em.find(InsurerClaimLine.class, line);
        assertThat(readLine.getPatientMrn()).isEqualTo("MRN-000123");
        assertThat(readLine.getPolicyNumber()).isEqualTo("Pol-123/A");
        assertThat(readLine.getClaimedAmount()).isEqualByComparingTo("8000");
        assertThat(readLine.toString()).doesNotContain("MRN-000123").doesNotContain("Pol-123/A");
        EligibilityCheck readCheck = em.find(EligibilityCheck.class, check);
        assertThat(readCheck.getMemberId()).isEqualTo("MBR-55-901");
        assertThat(readCheck.getPayerResponseText()).isEqualTo("Adhérente à jour, Awa Kaboré");
    }

    @Test
    @DisplayName("rows of both kinds are read in either position of the switch")
    void bothKindsAreReadInEitherPosition() {
        enter(Mode.ENCRYPTED);
        UUID encrypted = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A").getId();
        em.flush();
        enter(Mode.INDEXED);
        UUID readable = coverage(awa, deskA, "SONAR", "Sonar Vie", "ZX 900").getId();
        em.flush();
        em.clear();
        assertThat(stored("policy_number", encrypted)).startsWith("gcm");
        assertThat(stored("policy_number", readable)).isEqualTo("ZX 900");

        for (Mode mode : List.of(Mode.INDEXED, Mode.ENCRYPTED)) {
            enter(mode);
            em.clear();
            assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), "CNAM", "pol-123/a")).as(mode.name()).isTrue();
            assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), "SONAR", "zx 900")).as(mode.name()).isTrue();
        }
    }

    @Test
    @DisplayName("a coverage row written gets the entry of its number as stored, and a changed number a new entry")
    void theEntryFollowsTheNumber() {
        enter(Mode.INDEXED);
        PatientInsurance row = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "  Pol-123/A ");
        em.flush();
        assertThat(stored("policy_number", row.getId())).isEqualTo("Pol-123/A");
        assertThat(stored("policy_number_bidx", row.getId()))
            .isEqualTo(InsurancePolicyIndex.entry("Pol-123/A")).startsWith("legacy.");
        assertThat(row.toString()).doesNotContain(stored("policy_number_bidx", row.getId()));

        row.setPolicyNumber("QR-555");
        em.flush();
        assertThat(stored("policy_number_bidx", row.getId())).isEqualTo(InsurancePolicyIndex.entry("qr555"));
    }

    @Test
    @DisplayName("with no index key a row is written with no entry, and a row indexed before loses it when rewritten")
    void noIndexKeyNoEntry() {
        PatientInsurance plain = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A");
        em.flush();
        assertThat(stored("policy_number_bidx", plain.getId())).isNull();

        enter(Mode.INDEXED);
        plain.setGroupNumber("GRP-2");
        em.flush();
        assertThat(stored("policy_number_bidx", plain.getId())).isNotNull();

        enter(Mode.COMPARED_IN_SQL);
        plain.setGroupNumber("GRP-3");
        em.flush();
        assertThat(stored("policy_number_bidx", plain.getId())).as("it could no longer follow the number").isNull();
    }

    @Test
    @DisplayName("a row written before the index key was set is found before the rebuild run reaches it")
    void aRowNotIndexedYetIsFound() {
        UUID id = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A").getId();
        em.flush();
        em.clear();
        enter(Mode.INDEXED);
        assertThat(stored("policy_number_bidx", id)).isNull();

        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), hospitalA.getId(), "CNAM", "pol-123/a")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            awa.getId(), "CNAM", "pol-123/a")).isTrue();
    }

    @Test
    @DisplayName("during an index-key rotation a row indexed under the previous key is still found")
    void aRowOnThePreviousKeyIsFound() {
        enter(Mode.INDEXED);
        UUID id = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A").getId();
        em.flush();
        em.clear();
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(BlindIndex.isCurrent(stored("policy_number_bidx", id))).isFalse();

        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), hospitalA.getId(), "Mutuelle Faso", "POL-123/A")).map(PatientInsurance::getId).contains(id);
    }

    @ParameterizedTest
    @EnumSource(Mode.class)
    @DisplayName("a number changed without its entry being made again is found by the new number, not the old")
    void aRowWhoseEntryIsOutOfDateIsFound(Mode mode) {
        enter(mode);
        UUID id = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "CNAM-12").getId();
        em.flush();
        em.clear();
        String entryBefore = stored("policy_number_bidx", id);
        // What a build that does not index, or a statement run by hand, leaves behind.
        jdbc.update("UPDATE clinical.patient_insurances SET policy_number = ? WHERE id = ?", "CNAM-012", id);
        assertThat(stored("policy_number_bidx", id)).isEqualTo(entryBefore);
        UUID patient = awa.getId();
        UUID a = hospitalA.getId();

        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "CNAM", "cnam-012")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, "Mutuelle Faso", "CNAM-012")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, "CNAM-012", a)).isTrue();
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, "CNAM", "CNAM-012")).isTrue();
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, "CNAM", "CNAM-12")).as("the former number").isFalse();
    }

    @ParameterizedTest
    @EnumSource(Mode.class)
    @DisplayName("an untagged row whose entry is out of date is found by its new number")
    void anUntaggedRowWhoseEntryIsOutOfDateIsFound(Mode mode) {
        enter(mode);
        UUID id = coverage(awa, null, "SONAR", "Sonar Vie", "ZX 900").getId();
        em.flush();
        em.clear();
        jdbc.update("UPDATE clinical.patient_insurances SET policy_number = ? WHERE id = ?", "ZX 901", id);

        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), "Sonar Vie", "zx 901")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), "SONAR", "zx 901")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), "SONAR", "ZX 900")).isEmpty();
    }

    @Test
    @DisplayName("a row whose entry was made under an index key no longer in the ring is still found")
    void aRowOnAKeyNoLongerInTheRingIsFound() {
        enter(Mode.INDEXED);
        UUID id = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "Pol-123/A").getId();
        em.flush();
        em.clear();
        jdbc.update("UPDATE clinical.patient_insurances SET policy_number_bidx = ? WHERE id = ?",
            "retired.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", id);

        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                awa.getId(), hospitalA.getId(), "CNAM", "pol-123/a")).map(PatientInsurance::getId).contains(id);
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            awa.getId(), "Pol-123/A", hospitalA.getId())).isTrue();
    }

    @ParameterizedTest
    @EnumSource(Mode.class)
    @DisplayName("a null payer code matches the rows that have none, and a null insurer name matches no row")
    void aNullPayerCodeOrInsurerName(Mode mode) {
        enter(mode);
        UUID freeText = coverage(awa, deskA, null, "Mutuelle Faso", "AB-1").getId();
        UUID untagged = coverage(awa, null, null, "Sonar Vie", "ZX 900").getId();
        coverage(awa, deskA, "CNAM", "Mutuelle Faso", "CN-5");
        em.flush();
        em.clear();
        UUID patient = awa.getId();
        UUID a = hospitalA.getId();

        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, null, "ab-1")).isTrue();
        assertThat(insurances.existsByPatient_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
            patient, null, "CN-5")).as("that row has a payer code").isFalse();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, null, "AB-1")).map(PatientInsurance::getId).contains(freeText);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, null, "zx 900")).map(PatientInsurance::getId).contains(untagged);
        assertThat(insurances
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, a, null, "AB-1")).isEmpty();
        assertThat(insurances
            .findFirstByPatient_IdAndAssignmentIsNullAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patient, null, "ZX 900")).isEmpty();
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            patient, null, a)).isFalse();
    }

    @Test
    @DisplayName("a number with no letter and no digit has no entry, and is still found by what it is")
    void aNumberWithNothingToIndex() {
        enter(Mode.INDEXED);
        UUID id = coverage(awa, deskA, "CNAM", "Mutuelle Faso", "--/--").getId();
        em.flush();
        em.clear();
        assertThat(stored("policy_number_bidx", id)).isNull();

        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            awa.getId(), "--/--", hospitalA.getId())).isTrue();
        assertThat(insurances.existsByPatient_IdAndPolicyNumberIgnoreCaseAndAssignment_Hospital_Id(
            awa.getId(), "--", hospitalA.getId())).isFalse();
    }
}
