package com.example.hms.service.notification;

import com.example.hms.enums.ConsultationUrgency;
import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Staff;
import com.example.hms.repository.StaffRepository;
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
public class ClinicalWorkNotices {
    private final NotificationService notifications;
    private final StaffRepository staff;
    private final News2CareTeam teams;

    public void submitted(GeneralReferral referral) {
        var hospital = referral.getReceivingHospital();
        if (hospital == null && referral.getTargetFacilityName() != null
                && !referral.getTargetFacilityName().isBlank() && referral.getReceivingProvider() == null
                && referral.getTargetDepartment() == null) {
            return;
        }
        if (hospital == null) hospital = referral.getHospital();
        if (hospital == null || hospital.getId() == null) return;
        UUID site = hospital.getId();
        var readers = new LinkedHashSet<String>();
        addActive(readers, referral.getReceivingProvider(), site);
        if (readers.isEmpty() && referral.getTargetDepartment() != null) {
            for (String role : Set.of("ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON")) {
                readers.addAll(staff.findActiveUsernamesByHospitalDepartmentAndRole(
                    site, referral.getTargetDepartment().getId(), role));
            }
        }
        if (readers.isEmpty()) readers.addAll(teams.onCallDoctors(site));
        send(readers, "clinicalWork.referral.received", referral.getId());
    }

    public void rejected(GeneralReferral referral) {
        if (referral.getHospital() == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, referral.getReferringProvider(), referral.getHospital().getId());
        send(readers, "clinicalWork.referral.declined", referral.getId());
    }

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

    private static void addActive(Set<String> readers, Staff provider, UUID hospital) {
        if (provider == null || !provider.isActive() || hospital == null || provider.getHospital() == null
                || !hospital.equals(provider.getHospital().getId())) return;
        var user = provider.getUser();
        if (user != null && user.isActive() && !user.isDeleted() && user.getUsername() != null) {
            readers.add(user.getUsername());
        }
    }
}
