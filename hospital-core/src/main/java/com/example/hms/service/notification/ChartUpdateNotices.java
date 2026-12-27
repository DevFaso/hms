package com.example.hms.service.notification;

import com.example.hms.model.Staff;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.UUID;

/** Store the bell item with the clinical write. NotificationService pushes it after commit. */
@Service
@RequiredArgsConstructor
public class ChartUpdateNotices {
    private final NotificationService notifications;
    private final News2CareTeam teams;

    public boolean chartUpdated(UUID patient, UUID hospital, Staff author, UUID update) {
        var readers = teams.chartReaders(hospital, patient);
        if (author.getUser() != null) readers.remove(author.getUser().getUsername());
        send(readers, "clinicalWork.chart.updated", update);
        return !readers.isEmpty();
    }

    private void send(Set<String> readers, String key, UUID id) {
        for (String reader : readers) {
            notifications.createNotification(key, new Object[0], reader, "ANNOUNCEMENT", id);
        }
    }

}
