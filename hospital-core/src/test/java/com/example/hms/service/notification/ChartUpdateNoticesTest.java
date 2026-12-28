package com.example.hms.service.notification;

import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ChartUpdateNoticesTest {
    private final NotificationService bell = mock(NotificationService.class);
    private final News2CareTeam teams = mock(News2CareTeam.class);
    private final ChartUpdateNotices notices = new ChartUpdateNotices(bell, teams);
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
