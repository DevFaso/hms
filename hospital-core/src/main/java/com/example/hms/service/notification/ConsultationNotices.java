package com.example.hms.service.notification;

import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.model.Staff;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Store the bell item with the clinical write. NotificationService pushes it after commit. */
@Service
@RequiredArgsConstructor
public class ConsultationNotices {
    private final NotificationService notifications;
    private final News2CareTeam teams;

    public void requested(ConsultationUrgency urgency, Staff consultant, UUID hospital, UUID id) {
        if (urgency == null || urgency == ConsultationUrgency.ROUTINE || hospital == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, consultant, hospital);
        if (readers.isEmpty()) readers.addAll(teams.onCallDoctors(hospital));
        for (String reader : readers) {
            notifications.createNotification("clinicalWork.consultation.urgent", new Object[0], reader,
                "CONSULTATION_UPDATE", id);
        }
    }

    private static void addActive(Set<String> readers, Staff provider, UUID hospital) {
        if (provider == null || !provider.isActive() || hospital == null || provider.getHospital() == null
                || !hospital.equals(provider.getHospital().getId())) return;
        var user = provider.getUser();
        if (user != null && user.isActive() && !user.isDeleted() && user.getUsername() != null) {
            readers.add(user.getUsername());
        }
    }
}
