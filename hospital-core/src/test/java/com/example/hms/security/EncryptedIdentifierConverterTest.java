package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptedColumnRegistry;
import com.example.hmsprobe.identifier.ProbeBadge;
import com.example.hmsprobe.identifier.ProbeBadgeRepository;
import com.example.hmsprobe.identifier.ProbeNameRow;
import com.example.hmsprobe.identifier.ProbePerson;
import com.example.hmsprobe.identifier.ProbePersonRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The identifier converter on a real Hibernate mapping: what the switch does, that the key-rotation
 * registry sees its columns, and that every projection form the repositories use on identifier columns
 * returns the plain value when the column is encrypted.
 *
 * <p>The mapping is two probe entities outside the application's packages, on an in-memory database
 * built for the test, so no application table and no application entity is involved.
 */
@DisplayName("Identifier converter: the switch, the rotation registry and projections")
class EncryptedIdentifierConverterTest {

    private static final String FAMILY_NAME = "Testé-Diallo";
    private static final String EMAIL = "awa.test@example.org";

    private EncryptionKeyRing fieldRingBefore;
    private boolean switchBefore;
    private SessionFactory sessionFactory;
    private EntityManager entityManager;
    private ProbePersonRepository people;
    private ProbeBadgeRepository badges;

    @BeforeEach
    void setUp() {
        fieldRingBefore = EncryptionKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("field", Base64.getEncoder().encodeToString(key),
            "list", "", "active", "", EncryptionKeyRing.Encoding.BASE64));

        sessionFactory = new Configuration()
            .addAnnotatedClass(ProbePerson.class)
            .addAnnotatedClass(ProbeBadge.class)
            .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
            .setProperty("hibernate.connection.url", "jdbc:h2:mem:identifier-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1")
            .setProperty("hibernate.connection.username", "sa")
            .setProperty("hibernate.connection.password", "")
            .setProperty("hibernate.hbm2ddl.auto", "create-drop")
            .buildSessionFactory();
        entityManager = sessionFactory.createEntityManager();
        JpaRepositoryFactory repositories = new JpaRepositoryFactory(entityManager);
        people = repositories.getRepository(ProbePersonRepository.class);
        badges = repositories.getRepository(ProbeBadgeRepository.class);
    }

    @AfterEach
    void tearDown() {
        if (entityManager != null) {
            entityManager.close();
        }
        if (sessionFactory != null) {
            sessionFactory.close();
        }
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
    }

    /** Stores one person and one badge, then empties the persistence context so every read hits the table. */
    private UUID store() {
        UUID id = UUID.randomUUID();
        entityManager.getTransaction().begin();
        ProbePerson person = new ProbePerson(id, FAMILY_NAME, EMAIL, "BF");
        entityManager.persist(person);
        entityManager.persist(new ProbeBadge(UUID.randomUUID(), person, "midwife"));
        entityManager.getTransaction().commit();
        entityManager.clear();
        return id;
    }

    private String storedFamilyName(UUID id) {
        return (String) entityManager.createNativeQuery("SELECT family_name FROM probe_person WHERE id = :id")
            .setParameter("id", id).getSingleResult();
    }

    // ---- the switch --------------------------------------------------------------------------------

    @Test
    @DisplayName("switch off (the default): the value is stored as it is")
    void offStoresTheValueAsItIs() {
        IdentifierEncryptionSwitch.setForTesting(false);
        UUID id = store();

        assertThat(storedFamilyName(id)).isEqualTo(FAMILY_NAME);
        assertThat(entityManager.find(ProbePerson.class, id).getFamilyName()).isEqualTo(FAMILY_NAME);
    }

    @Test
    @DisplayName("switch off needs no key at all")
    void offNeedsNoKey() {
        IdentifierEncryptionSwitch.setForTesting(false);
        EncryptionKeyHolder.setRingForTesting(null);
        UUID id = store();

        assertThat(storedFamilyName(id)).isEqualTo(FAMILY_NAME);
    }

    @Test
    @DisplayName("switch on: the value is stored as key-ring ciphertext and read back plain")
    void onStoresCiphertext() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        String stored = storedFamilyName(id);
        assertThat(stored).doesNotContain("Diallo");
        assertThat(EncryptedStringConverter.CIPHER.isCiphertext(stored)).isTrue();
        assertThat(entityManager.find(ProbePerson.class, id).getFamilyName()).isEqualTo(FAMILY_NAME);
    }

    @Test
    @DisplayName("rows of both kinds are read in either position of the switch")
    void bothKindsAreReadInEitherPosition() {
        IdentifierEncryptionSwitch.setForTesting(false);
        UUID plain = store();
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID encrypted = store();

        for (boolean on : new boolean[] {true, false}) {
            IdentifierEncryptionSwitch.setForTesting(on);
            entityManager.clear();
            assertThat(entityManager.find(ProbePerson.class, plain).getFamilyName()).isEqualTo(FAMILY_NAME);
            assertThat(entityManager.find(ProbePerson.class, encrypted).getFamilyName()).isEqualTo(FAMILY_NAME);
        }
    }

    @Test
    @DisplayName("null and empty values are stored as they are, switch on")
    void nullAndEmptyAreNotEncrypted() {
        IdentifierEncryptionSwitch.setForTesting(true);
        EncryptedIdentifierConverter converter = new EncryptedIdentifierConverter();
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToDatabaseColumn("")).isEmpty();
    }

    // ---- the rotation registry ---------------------------------------------------------------------

    @Test
    @DisplayName("the key-rotation registry finds a column under the identifier converter, in the field family")
    void theRegistryRecognisesTheConverter() {
        EncryptedColumnRegistry registry = new EncryptedColumnRegistry(sessionFactory);

        assertThat(registry.columns())
            .filteredOn(column -> "ProbePerson".equals(column.entity()))
            .extracting(EncryptedColumn::label, EncryptedColumn::family, EncryptedColumn::shape)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("probe_person.family_name", EncryptedColumn.Family.FIELD,
                    EncryptedColumn.Shape.TEXT),
                org.assertj.core.groups.Tuple.tuple("probe_person.email", EncryptedColumn.Family.FIELD,
                    EncryptedColumn.Shape.TEXT));
        assertThat(registry.columns()).as("the plain column is not one")
            .noneMatch(column -> column.label().equals("probe_person.country"));
        assertThat(registry.unsupported()).isEmpty();
    }

    // ---- projections -------------------------------------------------------------------------------

    @Test
    @DisplayName("a JPQL constructor expression returns the plain value of an encrypted column")
    void constructorExpression() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        assertThat(people.constructorExpression(id)).containsExactly(new ProbeNameRow(id, FAMILY_NAME, EMAIL, "BF"));
    }

    @Test
    @DisplayName("a scalar select returns the plain value")
    void scalarSelect() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        assertThat(people.scalar(id)).contains(FAMILY_NAME);
    }

    @Test
    @DisplayName("a DISTINCT multi-column select into Object[] returns plain values")
    void distinctArray() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        List<Object[]> rows = people.distinctArray(PageRequest.of(0, 10));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsExactly(id, FAMILY_NAME, EMAIL, "BF");
    }

    @Test
    @DisplayName("a select through an association into Object[] returns plain values")
    void arrayThroughAnAssociation() {
        IdentifierEncryptionSwitch.setForTesting(true);
        store();

        List<Object[]> rows = badges.arrayThroughAssociation(PageRequest.of(0, 10));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)[1]).isEqualTo(FAMILY_NAME);
        assertThat(rows.get(0)[2]).isEqualTo(EMAIL);
    }

    @Test
    @DisplayName("an interface projection selected by alias returns plain values")
    void interfaceProjection() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        List<ProbePersonRepository.NameView> views = people.interfaceProjection(List.of(id));
        assertThat(views).hasSize(1);
        assertThat(views.get(0).getFamilyName()).isEqualTo(FAMILY_NAME);
        assertThat(views.get(0).getEmail()).isEqualTo(EMAIL);
    }

    @Test
    @DisplayName("an open projection reading the loaded entity returns plain values")
    void openProjection() {
        IdentifierEncryptionSwitch.setForTesting(true);
        store();

        List<ProbeBadgeRepository.BadgeView> views = badges.findAllByJobTitle("midwife");
        assertThat(views).hasSize(1);
        assertThat(views.get(0).getPersonEmail()).isEqualTo(EMAIL);
        assertThat(views.get(0).getPersonFamilyName()).isEqualTo(FAMILY_NAME);
    }

    @Test
    @DisplayName("a native query does NOT decrypt: it returns what the table holds")
    void aNativeQueryReturnsTheStoredValue() {
        IdentifierEncryptionSwitch.setForTesting(true);
        UUID id = store();

        // The reason a projection over an identifier column must stay JPQL (IdentifierProjectionFormTest).
        String stored = people.nativeScalar(id);
        assertThat(stored).isNotEqualTo(FAMILY_NAME);
        assertThat(EncryptedStringConverter.CIPHER.isCiphertext(stored)).isTrue();
    }
}
