package com.example.hms.repository;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingStudyImage;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * r94: the worklist's visible-image counts are aggregated in the database. Each
 * query is one reader's rule of {@code ImagingStudyImageService.readable()}; a
 * withdrawn image is never counted, and only the ids bound are counted.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Worklist visible-image counts (r94)")
class ImagingStudyImageWorklistCountRepositoryTest {

    @Autowired private ImagingStudyImageRepository images;
    @Autowired private TestEntityManager em;

    private Hospital hospital;
    private Patient patient;
    /** A draft report, a released one and a voided one, with one image each, plus study images. */
    private ImagingOrder mixed;
    /** Only study images, and no released report. */
    private ImagingOrder unreleased;
    /** Not bound by any query: its images must never be counted. */
    private ImagingOrder notRendered;

    @BeforeEach
    void setUp() {
        Organization organization = em.persist(Organization.builder()
            .name("Count Network").code("ORG-IC").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = em.persist(Hospital.builder()
            .name("Count Hospital").code("HIC1")
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+22655509").email("hic1@hospital.test")
            .organization(organization).build());
        patient = em.persist(Patient.builder()
            .firstName("Test").lastName("Patient").dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F")
            .address("Patient address").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary("+22678000009").email("ic@patient.test")
            .organizationId(organization.getId()).hospitalId(hospital.getId())
            .user(em.persist(com.example.hms.model.User.builder()
                .username("patient-ic").passwordHash("hashed-password")
                .email("patient-ic@count.test").firstName("Test").lastName("Patient")
                .phoneNumber("+22676000019").isActive(true).build()))
            .build());

        mixed = order();
        image(mixed, null, null);
        image(mixed, null, LocalDateTime.now()); // withdrawn
        image(mixed, report(mixed, false, ImagingReportStatus.PRELIMINARY), null);
        image(mixed, report(mixed, true, ImagingReportStatus.FINAL), null);
        image(mixed, report(mixed, true, ImagingReportStatus.CANCELLED), null);

        unreleased = order();
        image(unreleased, null, null);
        image(unreleased, report(unreleased, false, ImagingReportStatus.PRELIMINARY), null);

        notRendered = order();
        image(notRendered, null, null);
        em.flush();
        em.clear();
    }

    @Test
    void eachRuleCountsInTheDatabaseOnlyTheBoundOrders() {
        List<UUID> bound = List.of(mixed.getId(), unreleased.getId());

        assertThat(asMap(images.countWorklistAll(bound)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(mixed.getId(), 4L, unreleased.getId(), 2L));
        assertThat(asMap(images.countWorklistStudyOrReleasedReport(bound)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(mixed.getId(), 2L, unreleased.getId(), 1L));
        assertThat(asMap(images.countWorklistStudyOnly(bound)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(mixed.getId(), 1L, unreleased.getId(), 1L));
        // Released: the released report's image, and the study image of a study with a released report.
        assertThat(asMap(images.countWorklistReleased(bound)))
            .containsExactlyInAnyOrderEntriesOf(Map.of(mixed.getId(), 2L));
    }

    private static Map<UUID, Long> asMap(List<Object[]> rows) {
        Map<UUID, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    private ImagingOrder order() {
        return em.persist(ImagingOrder.builder()
            .patient(patient).hospital(hospital).modality(ImagingModality.XRAY)
            .studyType("Chest").orderedAt(LocalDateTime.now()).build());
    }

    private ImagingReport report(ImagingOrder order, boolean signed, ImagingReportStatus status) {
        ImagingReport report = ImagingReport.builder()
            .imagingOrder(order).hospital(hospital).reportStatus(status).build();
        if (signed) {
            report.setSignedAt(LocalDateTime.now());
        }
        return em.persist(report);
    }

    private void image(ImagingOrder order, ImagingReport report, LocalDateTime withdrawnAt) {
        ImagingStudyImage image = ImagingStudyImage.builder()
            .imagingOrder(order).imagingReport(report).hospitalId(hospital.getId())
            .storageKey("/uploads/imaging-images/" + UUID.randomUUID() + ".jpg")
            .contentType("image/jpeg").sizeBytes(10).build();
        image.setWithdrawnAt(withdrawnAt);
        em.persist(image);
    }
}
