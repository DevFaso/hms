package com.example.hms.service.roi;

import com.example.hms.BaseIT;
import com.example.hms.enums.RoiRequestStatus;
import com.example.hms.enums.RoiRequesterType;
import com.example.hms.model.Hospital;
import com.example.hms.model.RoiRequest;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoiRequestRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

/**
 * Real transaction manager and database: one hospital's failure must not take another hospital's reminders
 * down with it. The bad row fails THROUGH a transactional repository proxy, which is what marks a shared
 * transaction rollback-only; a mock-only test cannot show that.
 */
class RoiDueReminderIntegrationTest extends BaseIT {

    @Autowired RoiDueReminderService service;
    @Autowired RoiRequestRepository requests;
    @Autowired HospitalRepository hospitals;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean UserRoleHospitalAssignmentRepository assignments;

    private Hospital hospital(String tag) {
        return hospitals.save(Hospital.builder().name("Due " + tag).code("DUE" + tag)
            .city("Ouagadougou").country("Burkina Faso").address("Test address")
            .phoneNumber("+22670000000").email(tag + "@example.test").build());
    }

    private RoiRequest due(Hospital hospital, LocalDate dueOn) {
        return requests.saveAndFlush(RoiRequest.builder().hospital(hospital).patientId(UUID.randomUUID())
            .patientName("Synthetic").requesterType(RoiRequesterType.THIRD_PARTY).requesterName("Synthetic")
            .purpose("Test").scopeDescription("FULL_RECORD").requestedOn(dueOn.minusDays(30))
            .dueOn(dueOn).status(RoiRequestStatus.PENDING).build());
    }

    private int notificationsFor(String username) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM security.notifications WHERE recipient_username = ?",
            Integer.class, username);
    }

    @Test
    void aBadRowDoesNotBlockTheOthersAndARerunSendsNothingTwice() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        LocalDate today = LocalDate.now();
        Hospital bad = hospital("b" + tag);
        Hospital good = hospital("g" + tag);
        RoiRequest badRow = due(bad, today);
        RoiRequest goodRow = due(good, today);
        String goodAdmin = "admin-" + tag;
        doReturn(List.of(goodAdmin)).when(assignments).findHospitalAdminUsernamesAt(good.getId());
        doAnswer(inv -> {
            try {
                requests.save(null); // fails through the transactional repository proxy: rollback-only if shared
            } catch (RuntimeException expected) {
                throw new IllegalStateException("synthetic failure for one hospital", expected);
            }
            return List.of();
        }).when(assignments).findHospitalAdminUsernamesAt(eq(bad.getId()));

        service.process(today);

        assertThat(requests.findById(goodRow.getId()).orElseThrow().getDueRemindedOn()).isEqualTo(today);
        assertThat(notificationsFor(goodAdmin)).isEqualTo(1);
        assertThat(requests.findById(badRow.getId()).orElseThrow().getDueRemindedOn()).isNull();

        service.process(today);
        assertThat(notificationsFor(goodAdmin)).as("a re-run sends nothing twice").isEqualTo(1);

        // The bad hospital heals: it is reminded on the next pass, once.
        doReturn(List.of("late-" + tag)).when(assignments).findHospitalAdminUsernamesAt(bad.getId());
        service.process(today);
        service.process(today);
        assertThat(notificationsFor("late-" + tag)).isEqualTo(1);
        assertThat(notificationsFor(goodAdmin)).isEqualTo(1);
        assertThat(requests.findById(badRow.getId()).orElseThrow().getDueRemindedOn()).isEqualTo(today);
    }
}
