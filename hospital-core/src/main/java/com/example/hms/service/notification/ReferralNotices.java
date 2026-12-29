package com.example.hms.service.notification;

import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Staff;
import com.example.hms.service.support.ActivePractitionerGuard;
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
public class ReferralNotices {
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
        if (referral.getReceivingProvider() == null) {
            var sender = referral.getReferringProvider();
            String username = sender == null || sender.getUser() == null ? null : sender.getUser().getUsername();
            readers.remove(username);
            if (readers.isEmpty()) {
                readers.addAll(teams.onCallDoctors(site));
                readers.remove(username);
            }
            if (readers.isEmpty()) {
                readers.addAll(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_HOSPITAL_ADMIN"));
                readers.remove(username);
            }
        } else if (readers.isEmpty()) {
            readers.addAll(teams.onCallDoctors(site));
        }
        send(readers, "clinicalWork.referral.received", referral.getId());
    }

    public void rejected(GeneralReferral referral) {
        if (referral.getHospital() == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, referral.getReferringProvider(), referral.getHospital().getId());
        send(readers, "clinicalWork.referral.declined", referral.getId());
    }

    private void send(Set<String> readers, String key, UUID id) {
        for (String reader : readers) {
            notifications.createNotification(key, new Object[0], reader, "ANNOUNCEMENT", id);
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
