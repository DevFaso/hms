package com.example.hms.repository;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R116 RT1-L1: an order with no body region is a duplicate candidate of an order that names one; the
 * service then compares the exams. Before, a region on the new order hid every earlier order without one,
 * and the same exam could be ordered again with no warning.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Imaging duplicate candidates include orders with no region (R116 RT1-L1)")
class ImagingOrderDuplicateCandidatesRepositoryTest {

    @Autowired private ImagingOrderRepository orders;
    @Autowired private TestEntityManager em;

    private Hospital hospital;
    private Patient patient;

    @BeforeEach
    void setUp() {
        Organization organization = em.persist(Organization.builder()
            .name("Dup Network").code("ORG-DUP").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = em.persist(Hospital.builder()
            .name("Dup Hospital").code("HDUP1")
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+22655519").email("hdup1@hospital.test")
            .organization(organization).build());
        patient = em.persist(Patient.builder()
            .firstName("Test").lastName("Patient").dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F")
            .address("Patient address").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary("+22678000019").email("dup@patient.test")
            .organizationId(organization.getId()).hospitalId(hospital.getId())
            .user(em.persist(com.example.hms.model.User.builder()
                .username("patient-dup").passwordHash("hashed-password")
                .email("patient-dup@count.test").firstName("Test").lastName("Patient")
                .phoneNumber("+22676000029").isActive(true).build()))
            .build());

        em.flush();
    }

    @Test
    void aRegionedOrderFindsTheSameRegionAndTheOrdersWithNone() {
        ImagingOrder pelvis = order("Bassin");
        ImagingOrder chest = order("Thorax");
        ImagingOrder noRegion = order(null);
        ImagingOrder blankRegion = order("  ");
        em.flush();
        em.clear();

        List<ImagingOrder> found = orders.findPotentialDuplicates(patient.getId(), hospital.getId(),
            ImagingModality.XRAY, "bassin", LocalDateTime.now().minusDays(30));

        assertThat(found).extracting(ImagingOrder::getId)
            .containsExactlyInAnyOrder(pelvis.getId(), noRegion.getId(), blankRegion.getId())
            .doesNotContain(chest.getId());
    }

    private ImagingOrder order(String region) {
        return em.persist(ImagingOrder.builder()
            .patient(patient).hospital(hospital).modality(ImagingModality.XRAY).bodyRegion(region)
            .studyType("Radiographie").orderedAt(LocalDateTime.now()).build());
    }
}
