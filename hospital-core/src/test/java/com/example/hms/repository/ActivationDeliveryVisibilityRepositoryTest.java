package com.example.hms.repository;

import com.example.hms.enums.FacilityType;
import com.example.hms.model.ActivationDeliveryState;
import com.example.hms.model.Hospital;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.specification.UserRoleHospitalAssignmentSpecification;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R112-K3-02 on a real database: the « Messages d'activation » filter lists the
 * pending invitations whose activation message did not reach the person, only
 * inside the caller's hospital scope, and stops listing one once it is
 * resolved, superseded by a successful attempt, or activated.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("activation delivery problems (R112-K3-02)")
class ActivationDeliveryVisibilityRepositoryTest {

    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private ActivationDeliveryStateRepository deliveries;
    @Autowired private TestEntityManager em;

    private Hospital hospitalA;
    private Hospital hospitalB;
    private Role nurse;
    private int seq;

    @BeforeEach
    void setUp() {
        hospitalA = hospital("HDLVA");
        hospitalB = hospital("HDLVB");
        nurse = em.persist(Role.builder().name("Nurse").code("ROLE_NURSE").description("Nurse").build());
        em.flush();
    }

    private Hospital hospital(String code) {
        seq++;
        Hospital hospital = Hospital.builder()
            .name("Facility " + code).code(code)
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+2265558" + seq)
            .email(code.toLowerCase() + "@facility.test").build();
        hospital.setFacilityType(FacilityType.HOSPITAL);
        return em.persist(hospital);
    }

    private UserRoleHospitalAssignment pending(String name, Hospital hospital) {
        seq++;
        User user = em.persist(User.builder()
            .username(name).passwordHash("hashed-password")
            .email(name + "@delivery.test").firstName(name).lastName("User")
            .phoneNumber("+2267911" + seq).isActive(false).isDeleted(false).build());
        return em.persist(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-DLV" + seq).description("assignment")
            .user(user).hospital(hospital).role(nurse).confirmationCode("123456")
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(false).build());
    }

    private void delivery(UserRoleHospitalAssignment a, String channel, String outcome, String reason) {
        em.persist(ActivationDeliveryState.builder()
            .assignmentId(a.getId()).hospitalId(a.getHospital().getId()).userId(a.getUser().getId())
            .channel(channel).outcome(outcome).reasonCode(reason).targetMasked("+226*****12")
            .attemptedAt(LocalDateTime.now()).attemptCount(1).build());
    }

    private Set<String> problemsAt(Hospital hospital) {
        Specification<UserRoleHospitalAssignment> listing = UserRoleHospitalAssignmentSpecification
            .belongsToAnyHospital(Set.of(hospital.getId()))
            .and(UserRoleHospitalAssignmentSpecification.hasActivationDeliveryProblem(true));
        return assignments.findAll(listing).stream()
            .map(a -> a.getUser().getUsername())
            .collect(java.util.stream.Collectors.toSet());
    }

    @Test
    @DisplayName("a hospital admin's filter lists its own hospital's failed invitations, never another hospital's")
    void crossHospital() {
        delivery(pending("failed-a", hospitalA), "SMS", "FAILED", "PROVIDER_UNREACHABLE");
        delivery(pending("skipped-a", hospitalA), "SMS", "SKIPPED", "RECIPIENT_NOT_ALLOWED");
        delivery(pending("unknown-a", hospitalA), "SMS", "UNKNOWN", "PROVIDER_NO_ANSWER");
        delivery(pending("failed-b", hospitalB), "SMS", "FAILED", "PROVIDER_UNREACHABLE");
        em.flush();

        assertThat(problemsAt(hospitalA)).containsExactlyInAnyOrder("failed-a", "skipped-a", "unknown-a");
        assertThat(problemsAt(hospitalB)).containsExactly("failed-b");
    }

    @Test
    @DisplayName("a sent message, a queued mail and a channel with no contact are not problems")
    void notProblems() {
        UserRoleHospitalAssignment sent = pending("sent", hospitalA);
        delivery(sent, "SMS", "SENT", null);
        delivery(sent, "EMAIL", "SKIPPED", "NO_CONTACT");
        delivery(pending("queued", hospitalA), "EMAIL", "QUEUED", null);
        pending("never-tried", hospitalA);
        em.flush();

        assertThat(problemsAt(hospitalA)).isEmpty();
    }

    @Test
    @DisplayName("the code shown in person, or entered, takes the invitation off the list")
    void resolvedOrActivated() {
        UserRoleHospitalAssignment shown = pending("shown", hospitalA);
        delivery(shown, "SMS", "FAILED", "PROVIDER_UNREACHABLE");
        UserRoleHospitalAssignment activated = pending("activated", hospitalA);
        delivery(activated, "SMS", "FAILED", "PROVIDER_UNREACHABLE");
        em.flush();
        assertThat(problemsAt(hospitalA)).containsExactlyInAnyOrder("shown", "activated");

        assertThat(deliveries.resolveAll(shown.getId(), ActivationDeliveryState.RESOLUTION_CODE_SHOWN,
            LocalDateTime.now())).isEqualTo(1);
        activated.setActive(true);
        activated.setConfirmationVerifiedAt(LocalDateTime.now());
        em.persistAndFlush(activated);
        em.clear();

        assertThat(problemsAt(hospitalA)).isEmpty();
        assertThat(deliveries.findByAssignmentId(shown.getId())).singleElement()
            .satisfies(row -> assertThat(row.getResolution()).isEqualTo("CODE_SHOWN"));
    }

    @Test
    @DisplayName("the stored target is the masked one and the row is unique per channel")
    void maskedAndUnique() {
        UserRoleHospitalAssignment a = pending("masked", hospitalA);
        delivery(a, "SMS", "FAILED", "PROVIDER_UNREACHABLE");
        em.flush();
        assertThat(deliveries.findByAssignmentIdAndChannel(a.getId(), "SMS")).get()
            .satisfies(row -> assertThat(row.getTargetMasked()).isEqualTo("+226*****12")
                .doesNotContain(a.getUser().getPhoneNumber().substring(4)));
        assertThat(deliveries.deleteByAssignment(a.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("a masked e-mail with a long domain is stored whole, not lost to a column limit")
    void longMaskedEmail() {
        UserRoleHospitalAssignment a = pending("longmail", hospitalA);
        String masked = "a***@" + "d".repeat(200) + ".example.test";
        em.persist(ActivationDeliveryState.builder()
            .assignmentId(a.getId()).hospitalId(a.getHospital().getId()).userId(a.getUser().getId())
            .channel("EMAIL").outcome("FAILED").reasonCode("PROVIDER_UNREACHABLE").targetMasked(masked)
            .attemptedAt(LocalDateTime.now()).attemptCount(1).build());
        em.flush();
        assertThat(deliveries.findByAssignmentIdAndChannel(a.getId(), "EMAIL")).get()
            .satisfies(row -> assertThat(row.getTargetMasked()).isEqualTo(masked));
    }
}
