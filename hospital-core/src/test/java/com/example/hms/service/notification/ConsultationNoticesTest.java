package com.example.hms.service.notification;

import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.mockito.Mockito.*;

class ConsultationNoticesTest {
    private final NotificationService bell = mock(NotificationService.class);
    private final News2CareTeam teams = mock(News2CareTeam.class);
        private final ConsultationNotices notices = new ConsultationNotices(bell, teams);

    @Test
    void qaR129A02_anUrgentRequestNobodyCoversTellsTheRequesterWhoMayAssignIt() {
        when(teams.onCallDoctors(site)).thenReturn(Set.of());
        notices.requested(ConsultationUrgency.URGENT, null, site, id, "requester");
        verify(bell).createNotification(ConsultationNotices.UNADDRESSED_KEY, new Object[0], "requester",
            "CONSULTATION_UPDATE", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void qaR129A02_noAdministratorIsSentToAPageThatRefusesThem() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/java/com/example/hms/service/notification/ConsultationNotices.java"));
        org.assertj.core.api.Assertions.assertThat(source).doesNotContain("ROLE_HOSPITAL_ADMIN");
    }
    private final UUID site = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();

    private Staff reader() {
        Hospital hospital = new Hospital();
        hospital.setId(site);
        User user = new User();
        user.setUsername("reader");
        user.setActive(true);
        Staff provider = new Staff();
        provider.setUser(user);
        provider.setHospital(hospital);
        provider.setActive(true);
        return provider;
    }

    @Test
    void urgentRequestsUseTheConsultantOrOnCallCoverage() {
        Staff consultant = reader();
        notices.requested(ConsultationUrgency.ROUTINE, consultant, site, id, "requester");
        verifyNoInteractions(bell);
        notices.requested(ConsultationUrgency.URGENT, consultant, site, id, "requester");
        verify(bell).createNotification("clinicalWork.consultation.urgent", new Object[0], "reader", "CONSULTATION_UPDATE", id);
        consultant.setActive(false);
        when(teams.onCallDoctors(site)).thenReturn(Set.of("cover"));
        notices.requested(ConsultationUrgency.STAT, consultant, site, id, "requester");
        verify(bell).createNotification("clinicalWork.consultation.urgent", new Object[0], "cover", "CONSULTATION_UPDATE", id);
        verifyNoMoreInteractions(bell);
    }


    @Test
    void incompleteRequestsDoNotPageAnyone() {
        notices.requested(null, reader(), site, id, "requester");
        notices.requested(ConsultationUrgency.URGENT, reader(), null, id, "requester");
        verifyNoInteractions(teams, bell);
    }

    @Test
    void onlyAnActiveLocalAccountReceivesTheNotice() {
        Staff provider = reader();
        checkUnavailable(null);
        provider.setActive(false);
        checkUnavailable(provider);
        provider.setActive(true);
        provider.setHospital(null);
        checkUnavailable(provider);
        provider.setHospital(reader().getHospital());
        provider.getHospital().setId(UUID.randomUUID());
        checkUnavailable(provider);
        provider.getHospital().setId(site);
        provider.getUser().setActive(false);
        checkUnavailable(provider);
        provider.getUser().setActive(true);
        provider.getUser().setDeleted(true);
        checkUnavailable(provider);
        provider.getUser().setDeleted(false);
        provider.getUser().setUsername(null);
        checkUnavailable(provider);
        provider.setUser(null);
        checkUnavailable(provider);
        verify(bell, never()).createNotification(eq("clinicalWork.consultation.urgent"), any(), any(), any(),
            any(UUID.class));
    }

    @Test
    void excludesRequesterFromBothRoutes() {
        when(teams.onCallDoctors(site)).thenReturn(Set.of("reader", "cover"), Set.of("reader"), Set.of());
        notices.requested(ConsultationUrgency.STAT, reader(), site, id, "READER");
        verify(bell).createNotification("clinicalWork.consultation.urgent", new Object[0], "cover", "CONSULTATION_UPDATE", id);
        notices.requested(ConsultationUrgency.STAT, null, site, id, "reader");
        notices.requested(ConsultationUrgency.URGENT, null, site, id, "reader");
        // QA r129 A-02: with nobody else to tell, the requester learns the request reached nobody.
        verify(bell, times(2)).createNotification(ConsultationNotices.UNADDRESSED_KEY, new Object[0], "reader",
            "CONSULTATION_UPDATE", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void inactiveAssignmentFallsBack() {
        var provider = reader();
        var assignment = new com.example.hms.model.UserRoleHospitalAssignment();
        assignment.setActive(false);
        provider.setAssignment(assignment);
        checkUnavailable(provider);
    }

    private void checkUnavailable(Staff provider) {
        notices.requested(ConsultationUrgency.STAT, provider, site, id, "requester");
        verify(teams).onCallDoctors(site);
        clearInvocations(teams);
    }
}
