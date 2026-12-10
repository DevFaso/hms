package com.example.hms.security.rotation;

import com.example.hms.enums.*;
import com.example.hms.model.*;
import com.example.hms.model.highrisk.*;
import com.example.hms.repository.*;
import com.example.hms.security.*;
import com.example.hms.security.index.*;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.context.*;
import com.example.hms.service.AuditEventLogService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
class CopiedIdentifierPersistenceTest {
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    private EncryptionKeyRing field, index;
    private boolean enabled;
    @BeforeEach void before() {
        field = EncryptionKeyHolder.getRing(); index = BlindIndexKeyHolder.getRing(); enabled = IdentifierEncryptionSwitch.isOn();
        EncryptionKeyHolder.setRingForTesting(IndexTestKeys.field()); BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.single());
        IdentifierEncryptionSwitch.setForTesting(true);
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
    }
    @AfterEach void after() {
        IdentifierEncryptionSwitch.setForTesting(enabled); EncryptionKeyHolder.setRingForTesting(field);
        BlindIndexKeyHolder.setRingForTesting(index); HospitalContextHolder.clear();
    }
    private User user() {
        var user = User.builder().username("copied-" + UUID.randomUUID()).passwordHash("synthetic")
            .email(UUID.randomUUID() + "@example.test").firstName("Fictional").lastName("Account").isActive(true).build();
        em.persist(user); return user;
    }
    @Test void inBasketFreeTextAndArgumentsAreSealedButLegacyArraysStillRead() {
        var item = InBasketItem.builder().recipientUser(user()).itemType(InBasketItemType.values()[0])
            .patientName("Fictional Patient").title("Fictional Patient result").body("Call +22670123456")
            .titleArgs(List.of("Fictional Patient", 12)).bodyArgs(List.of("+22670123456")).build();
        em.persist(item); em.flush(); em.clear();
        var raw = jdbc.queryForMap("SELECT patient_name, title, body, title_args, body_args FROM clinical.in_basket_items WHERE id = ?", item.getId());
        assertThat(raw.toString()).doesNotContain("Fictional Patient", "+22670123456");
        assertThat(raw.get("patient_name").toString()).startsWith("gcm1:");
        var read = em.find(InBasketItem.class, item.getId());
        assertThat(read.getTitle()).isEqualTo("Fictional Patient result");
        assertThat(read.getTitleArgs()).containsExactly("Fictional Patient", 12);
        assertThat(read.getBodyArgs()).containsExactly("+22670123456");
        em.clear();
        jdbc.update("UPDATE clinical.in_basket_items SET title = ?, title_args = ? FORMAT JSON WHERE id = ?",
            "Legacy title", "[\"Legacy patient\",7]", item.getId());
        assertThat(em.find(InBasketItem.class, item.getId()).getTitleArgs()).containsExactly("Legacy patient", 7);
    }
    @Test void collectionRowsHaveIndependentRotationKeysAndReadBackWithoutExposingThem() {
        var organization = Organization.builder().name("Fictional organization").code("QA-" + UUID.randomUUID())
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build(); em.persist(organization);
        var hospital = Hospital.builder().name("Fictional hospital").code("QA-" + UUID.randomUUID()).organization(organization).build(); em.persist(hospital);
        var patient = Patient.builder().user(user()).firstName("Fictional").lastName("Patient").gender("F")
            .dateOfBirth(java.time.LocalDate.of(1990, 1, 1)).phoneNumberPrimary("+22670123456").country("Burkina Faso").build(); em.persist(patient);
        var first = HighRiskCareTeamMember.builder().name("Fictional A").contact("a@example.test").build();
        var second = HighRiskCareTeamMember.builder().name("Fictional B").contact("b@example.test").build();
        var resource = HighRiskSupportResource.builder().name("Fictional support").contact("+22670123456").build();
        var plan = HighRiskPregnancyCarePlan.builder().patient(patient).hospital(hospital)
            .careTeamMembers(new ArrayList<>(List.of(first, second))).supportResources(new ArrayList<>(List.of(resource))).build();
        em.persist(plan); em.flush(); em.clear();
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT encryption_row_id) FROM clinical.high_risk_plan_care_team_members WHERE plan_id = ?", Integer.class, plan.getId())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT member_name, contact FROM clinical.high_risk_plan_care_team_members WHERE plan_id = ?", plan.getId()).toString())
            .doesNotContain("Fictional A", "Fictional B", "a@example.test", "b@example.test");
        var columns = new EncryptedColumnRegistry(emf).columns().stream()
            .filter(c -> c.table().contains("high_risk_plan_care_team_members") || c.table().contains("high_risk_plan_support_resources")).toList();
        assertThat(columns).hasSize(4).allSatisfy(c -> assertThat(c.idColumn()).isEqualTo("encryption_row_id"));
        // Rotate every copied collection column through the real service, keyed by the individual element.
        byte[] nextKey = new byte[32]; Arrays.fill(nextKey, (byte) 42);
        byte[] previousKey = new byte[32]; for (int n = 0; n < 32; n++) previousKey[n] = (byte) (63 + n);
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("key", Base64.getEncoder().encodeToString(previousKey),
            "keys", "next:" + Base64.getEncoder().encodeToString(nextKey), "active", "next", EncryptionKeyRing.Encoding.BASE64));
        var registry = org.mockito.Mockito.mock(EncryptedColumnRegistry.class);
        org.mockito.Mockito.when(registry.columns()).thenReturn(columns);
        org.mockito.Mockito.when(registry.unsupported()).thenReturn(List.of());
        var rotation = new KeyRingReEncryptionService(jdbc, transactions, registry, new KeyRings(RotationTestDb.totp("")),
            org.mockito.Mockito.mock(AuditEventLogService.class));
        assertThat(rotation.run(100, null).reEncrypted()).isEqualTo(6);
        assertThat(rotation.run(100, null).reEncrypted()).isZero();
        assertThat(jdbc.queryForList("SELECT member_name FROM clinical.high_risk_plan_care_team_members WHERE plan_id = ?", plan.getId()))
            .allSatisfy(row -> assertThat(row.get("member_name").toString()).startsWith("gcm2:next:"));
        assertThat(em.find(HighRiskPregnancyCarePlan.class, plan.getId()).getCareTeamMembers()).extracting(HighRiskCareTeamMember::getName).containsExactly("Fictional A", "Fictional B");
    }
    @Test void rotationDiscoveryIncludesTheWholeCopiedAndContactScopeAndSealedArguments() {
        var registry = new EncryptedColumnRegistry(emf);
        assertThat(registry.columns()).extracting(EncryptedColumn::label).contains(
            "clinical.birth_plans.patient_name", "clinical.in_basket_items.patient_name", "clinical.in_basket_items.title", "clinical.in_basket_items.body",
            "clinical.patient_family_history.relative_name", "clinical.patient_treatment_consents.signed_name", "clinical.advance_directives.witness_name",
            "clinical.obgyn_referrals.patient_contact_snapshot", "clinical.obgyn_referrals.midwife_contact_snapshot",
            "security.email_change_requests.pending_email", "clinical.prescription_transmissions.payload",
            "security.user_recovery_contacts.contact_value", "security.phone_otp_challenges.phone_number");
        assertThat(registry.columns().stream().filter(c -> c.label().equals("clinical.in_basket_items.title_args") || c.label().equals("clinical.in_basket_items.body_args")))
            .hasSize(2).allSatisfy(c -> assertThat(c.shape()).isEqualTo(EncryptedColumn.Shape.SEALED_JSON));
    }
}
