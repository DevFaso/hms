package com.example.hms.service.notification;

import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.model.Staff;
import com.example.hms.service.support.ActivePractitionerGuard;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Store the bell item with the clinical write. NotificationService pushes it after commit. */
@Service
@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class ConsultationNotices {
    private final NotificationService notifications;
    private final News2CareTeam teams;

    /** Told to the requester: the urgent request reached nobody, and the requester chooses the consultant. */
    static final String UNADDRESSED_KEY = "clinicalWork.consultation.urgentUnaddressed";

    public void requested(ConsultationUrgency urgency, Staff consultant, UUID hospital, UUID id, String requester) {
        if (urgency == null || urgency == ConsultationUrgency.ROUTINE || hospital == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, consultant, hospital);
        readers.removeIf(name -> name.equalsIgnoreCase(requester));
        if (readers.isEmpty()) {
            readers.addAll(teams.onCallDoctors(hospital));
            readers.removeIf(name -> name == null || name.isBlank() || name.equalsIgnoreCase(requester));
        }
        if (readers.isEmpty()) {
            // QA r129 A-02: nobody is addressed and nobody is on call. Only the requester (or a super-admin) may
            // choose who answers (ConsultationServiceImpl.requireCoordinator), so the requester is told at once
            // that the request reached nobody. The administrators told since r127 are refused on the page.
            if (requester != null && !requester.isBlank()) {
                notifications.createNotification(UNADDRESSED_KEY, new Object[0], requester, "CONSULTATION_UPDATE", id);
            } else {
                log.warn("Priority consultation has no eligible recipient");
            }
            return;
        }
        for (String reader : readers) {
            notifications.createNotification("clinicalWork.consultation.urgent", new Object[0], reader,
                "CONSULTATION_UPDATE", id);
        }
    }

    private static void addActive(Set<String> readers, Staff provider, UUID hospital) {
        if (hospital == null || !ActivePractitionerGuard.stillAt(provider, hospital)
                || provider.getHospital() == null || provider.getHospital().getId() == null) return;
        var user = provider.getUser();
        if (user != null && user.getUsername() != null && !user.getUsername().isBlank()) {
            readers.add(user.getUsername());
        }
    }
}
