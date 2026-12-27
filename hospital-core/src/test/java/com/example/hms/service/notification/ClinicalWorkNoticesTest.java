package com.example.hms.service.notification;

import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ClinicalWorkNoticesTest {
    private final NotificationService bell = mock(NotificationService.class);
    private final News2CareTeam teams = mock(News2CareTeam.class);
    private final ClinicalWorkNotices notices = new ClinicalWorkNotices(bell, mock(StaffRepository.class), teams);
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
    void referralMessagesFollowDirection() {
        Staff sender = reader();
        Staff receiver = reader();
        receiver.getUser().setUsername("receiver");
        var referral = mock(GeneralReferral.class);
        when(referral.getId()).thenReturn(id);
        when(referral.getHospital()).thenReturn(sender.getHospital());
        when(referral.getReceivingProvider()).thenReturn(receiver);
        when(referral.getReferringProvider()).thenReturn(sender);
        notices.submitted(referral);
        notices.rejected(referral);
        verify(bell).createNotification("clinicalWork.referral.received", new Object[0], "receiver", "ANNOUNCEMENT", id);
        verify(bell).createNotification("clinicalWork.referral.declined", new Object[0], "reader", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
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
    void chartNoticeExcludesAuthorAndReportsAnEmptyTeam() {
        Staff author = reader();
        UUID patient = UUID.randomUUID();
        when(teams.chartReaders(site, patient)).thenReturn(new LinkedHashSet<>(Set.of("reader")));
        assertThat(notices.chartUpdated(patient, site, author, id)).isFalse();
        verifyNoInteractions(bell);
        when(teams.chartReaders(site, patient)).thenReturn(new LinkedHashSet<>(Set.of("reader", "team")));
        assertThat(notices.chartUpdated(patient, site, author, id)).isTrue();
        verify(bell).createNotification("clinicalWork.chart.updated", new Object[0], "team", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }
}
