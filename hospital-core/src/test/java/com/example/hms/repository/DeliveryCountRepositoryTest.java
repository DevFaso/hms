package com.example.hms.repository;

import com.example.hms.enums.DeliveryMode;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.model.labor.LaborEpisode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deliveries figure of the DHIS2 export on H2: what counts (one per birth episode, by birth
 * time, in the window), and that one hospital's count holds no delivery of another's.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Deliveries per hospital and period: definition and tenant isolation")
class DeliveryCountRepositoryTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Autowired private DeliveryRecordRepository deliveryRecordRepository;
    @Autowired private TestEntityManager em;

    private Organization organization;
    private Hospital hospitalA;
    private Hospital hospitalB;
    private int sequence;

    @BeforeEach
    void setUp() {
        organization = em.persist(Organization.builder()
            .name("Delivery Network").code("ORG-DN").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospitalA = hospital("A");
        hospitalB = hospital("B");

        // Hospital A, November: three deliveries, one of twins (still one delivery), one on the first instant.
        delivery(hospitalA, FROM.plusDays(3), 1, true);
        delivery(hospitalA, FROM.plusDays(9), 2, true);
        delivery(hospitalA, FROM, 1, false);
        // Hospital A, outside the window: the last instant of October and the first of December.
        delivery(hospitalA, FROM.minusSeconds(1), 1, true);
        delivery(hospitalA, TO, 1, true);
        // Hospital B, November: five deliveries.
        for (int i = 0; i < 5; i++) {
            delivery(hospitalB, FROM.plusDays(10 + i), 1, true);
        }
        em.flush();
        em.clear();
    }

    @Test
    @DisplayName("a hospital's deliveries of the window: one per birth, twins once, a stillbirth included")
    void countsTheWindow() {
        assertThat(count(hospitalA.getId())).isEqualTo(3);
    }

    @Test
    @DisplayName("one hospital's count holds none of another hospital's deliveries; an unknown hospital counts none")
    void tenantIsolation() {
        assertThat(count(hospitalA.getId())).isEqualTo(3);
        assertThat(count(hospitalB.getId())).isEqualTo(5);
        assertThat(count(UUID.randomUUID())).isZero();
    }

    private long count(UUID hospitalId) {
        return deliveryRecordRepository
            .countByHospital_IdAndBirthDateTimeGreaterThanEqualAndBirthDateTimeLessThan(hospitalId, FROM, TO);
    }

    private Hospital hospital(String tag) {
        return em.persist(Hospital.builder()
            .name("Delivery Hospital " + tag).code("HD" + tag)
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+2265551" + (tag.equals("A") ? 1 : 2)).email("hd" + tag.toLowerCase() + "@hospital.test")
            .organization(organization).build());
    }

    private void delivery(Hospital hospital, LocalDateTime bornAt, int infants, boolean liveBirth) {
        sequence++;
        User user = em.persist(User.builder()
            .username("mother-" + sequence).passwordHash("hashed-password")
            .email("mother" + sequence + "@deliveries.test").firstName("Mother").lastName("N" + sequence)
            .phoneNumber("+22676" + String.format("%06d", sequence)).isActive(true).build());
        Patient mother = em.persist(Patient.builder()
            .firstName("Test").lastName("Mother " + sequence).dateOfBirth(LocalDate.of(1996, 5, 2)).gender("F")
            .address("Patient address").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary("+22678" + String.format("%06d", sequence))
            .email("m" + sequence + "@patient.test")
            .organizationId(organization.getId()).hospitalId(hospital.getId()).user(user).build());
        LaborEpisode episode = em.persist(LaborEpisode.builder()
            .patient(mother).hospital(hospital).admittedAt(bornAt.minusHours(6)).build());
        em.persist(DeliveryRecord.builder()
            .episode(episode).patient(mother).hospital(hospital)
            .birthDateTime(bornAt).deliveryMode(DeliveryMode.values()[0])
            .numberOfInfants(infants).liveBirth(liveBirth).build());
    }
}
