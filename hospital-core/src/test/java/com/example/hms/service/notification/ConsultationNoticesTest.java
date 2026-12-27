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
        notices.requested(ConsultationUrgency.ROUTINE, consultant, site, id);
        verifyNoInteractions(bell);
        notices.requested(ConsultationUrgency.URGENT, consultant, site, id);
        verify(bell).createNotification("clinicalWork.consultation.urgent", new Object[0], "reader", "CONSULTATION_UPDATE", id);
        consultant.setActive(false);
        when(teams.onCallDoctors(site)).thenReturn(Set.of("cover"));
        notices.requested(ConsultationUrgency.STAT, consultant, site, id);
        verify(bell).createNotification("clinicalWork.consultation.urgent", new Object[0], "cover", "CONSULTATION_UPDATE", id);
        verifyNoMoreInteractions(bell);
    }


    @Test
    void incompleteRequestsDoNotPageAnyone() {
        notices.requested(null, reader(), site, id);
        notices.requested(ConsultationUrgency.URGENT, reader(), null, id);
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
        verifyNoInteractions(bell);
    }

    private void checkUnavailable(Staff provider) {
        notices.requested(ConsultationUrgency.STAT, provider, site, id);
        verify(teams).onCallDoctors(site);
        clearInvocations(teams);
    }
}
