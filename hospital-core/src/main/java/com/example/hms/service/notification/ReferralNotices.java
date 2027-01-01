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
    private final com.example.hms.repository.DepartmentRepository departments;

    private static final java.util.List<String> DOCTOR_ROLES = java.util.List.of("ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON");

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
        toSender(referral, "clinicalWork.referral.declined");
    }

    /** QA r126 A-05: the sender learns that the receiving side took the referral on. */
    public void accepted(GeneralReferral referral) {
        toSender(referral, "clinicalWork.referral.accepted");
    }

    /** QA r126 A-05: the sender learns that the report is ready; the report itself stays on the referral. */
    public void completed(GeneralReferral referral) {
        toSender(referral, "clinicalWork.referral.completed");
    }

    /** QA r126 A-05: nobody acted in time; the sender is the one who can send the patient elsewhere. */
    public void expired(GeneralReferral referral) {
        toSender(referral, "clinicalWork.referral.expired");
    }

    /** QA r126 A-05: the named receiver stops expecting a patient the sender withdrew. */
    public void cancelled(GeneralReferral referral) {
        if (referral.getSubmittedAt() == null) return;
        var hospital = referral.getReceivingHospital() != null ? referral.getReceivingHospital() : referral.getHospital();
        if (hospital == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, referral.getReceivingProvider(), hospital.getId());
        var sender = referral.getReferringProvider();
        if (sender != null && sender.getUser() != null) readers.remove(sender.getUser().getUsername());
        send(readers, "clinicalWork.referral.cancelled", referral.getId());
    }

    /** QA r126 A-05, same class: the midwife who referred within the hospital learns the obstetrician closed it. */
    public void obstetricClosed(Staff midwife, UUID hospital, UUID referralId, String closedBy) {
        var readers = new LinkedHashSet<String>();
        addActive(readers, midwife, hospital);
        readers.removeIf(name -> name.equalsIgnoreCase(closedBy));
        send(readers, "clinicalWork.referral.obstetricClosed", referralId);
    }

    /**
     * QA r127 A-02: a midwife's obstetric referral reached nobody. It names no receiver when it is written (the
     * obstetrician is the doctor who acknowledges it), so the notice goes to the doctors who can take it on:
     * the doctors of the hospital's maternity and obstetric departments ({@code ObstetricDepartments}); for a
     * referral that is not routine, the doctors on call as well. The sender is left out before each stand-in is
     * decided, so a referral written by the only obstetric doctor still reaches somebody: the doctors on call,
     * else every doctor of the hospital, else its administrators (as {@link #submitted} ends).
     *
     * @return how many people were told; the caller logs a referral nobody could be told about
     */
    public int obstetricSubmitted(UUID hospital, UUID referralId, boolean routine, String sender) {
        if (hospital == null) return 0;
        var readers = new LinkedHashSet<String>();
        for (var department : departments.findByHospitalId(hospital)) {
            if (!com.example.hms.service.maternity.ObstetricDepartments.isObstetric(department)) continue;
            for (String role : DOCTOR_ROLES) {
                readers.addAll(staff.findActiveUsernamesByHospitalDepartmentAndRole(hospital, department.getId(), role));
            }
        }
        if (!routine) readers.addAll(teams.onCallDoctors(hospital));
        dropSender(readers, sender);
        if (readers.isEmpty()) {
            readers.addAll(teams.onCallDoctors(hospital));
            dropSender(readers, sender);
        }
        if (readers.isEmpty()) {
            for (String role : DOCTOR_ROLES) readers.addAll(staff.findActiveUsernamesByHospitalAndRole(hospital, role));
            dropSender(readers, sender);
        }
        if (readers.isEmpty()) {
            readers.addAll(staff.findActiveUsernamesByHospitalAndRole(hospital, "ROLE_HOSPITAL_ADMIN"));
            dropSender(readers, sender);
        }
        send(readers, routine ? "clinicalWork.referral.obstetricReceived" : "clinicalWork.referral.obstetricReceivedUrgent",
            referralId);
        return readers.size();
    }

    private static void dropSender(Set<String> readers, String sender) {
        readers.removeIf(name -> name == null || name.isBlank() || name.equalsIgnoreCase(sender));
    }

    private void toSender(GeneralReferral referral, String key) {
        if (referral.getHospital() == null) return;
        var readers = new LinkedHashSet<String>();
        addActive(readers, referral.getReferringProvider(), referral.getHospital().getId());
        send(readers, key, referral.getId());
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
