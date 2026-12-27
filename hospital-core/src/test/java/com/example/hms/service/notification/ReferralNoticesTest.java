package com.example.hms.service.notification;

import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.mockito.Mockito.*;

class ReferralNoticesTest {
    private final NotificationService bell = mock(NotificationService.class);
    private final News2CareTeam teams = mock(News2CareTeam.class);
    private final ReferralNotices notices = new ReferralNotices(bell, mock(StaffRepository.class), teams);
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

}
