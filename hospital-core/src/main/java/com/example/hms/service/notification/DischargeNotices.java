package com.example.hms.service.notification;

import com.example.hms.model.Admission;
import com.example.hms.model.DischargeApproval;
import com.example.hms.model.Staff;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.support.ActivePractitionerGuard;
import com.example.hms.service.vitals.News2CareTeam;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * QA r127 A-04: a nurse's discharge request told no doctor, and the doctor's answer told the nurse nothing: each
 * found out by opening the list. The bell item is stored with the clinical write (NotificationService pushes it
 * after the commit). In-app only: no SMS, no e-mail. The patient is named, as on the list the notice points to.
 *
 * <ul>
 *   <li>Requested: the doctor responsible for each open stay (attending, else admitting); when none of them has
 *       an active account here, the doctors on call. Never the requester.</li>
 *   <li>Approved or refused: the nurse who asked, unless she is the one who answered.</li>
 *   <li>Closed with the stay (A-03): the nurse who asked, since her request will get no answer.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class DischargeNotices {

    static final String REQUESTED_KEY = "dischargeApproval.notice.requested";
    static final String APPROVED_KEY = "dischargeApproval.notice.approved";
    static final String REJECTED_KEY = "dischargeApproval.notice.rejected";
    static final String CLOSED_WITH_STAY_KEY = "dischargeApproval.notice.closedWithStay";
    private static final String TYPE = "ANNOUNCEMENT";

    private final NotificationService notifications;
    private final News2CareTeam teams;

    public void requested(DischargeApproval approval, Collection<Admission> openStays) {
        UUID site = siteOf(approval);
        if (site == null) {
            return;
        }
        Set<String> readers = new LinkedHashSet<>();
        if (openStays != null) {
            for (Admission stay : openStays) {
                addActive(readers, stay.getAttendingPhysician() != null ? stay.getAttendingPhysician()
                    : stay.getAdmittingProvider(), site);
            }
        }
        String requester = usernameOf(approval.getNurse());
        readers.removeIf(name -> name.equalsIgnoreCase(requester));
        if (readers.isEmpty()) {
            readers.addAll(teams.onCallDoctors(site));
            readers.removeIf(name -> name.equalsIgnoreCase(requester));
        }
        send(readers, REQUESTED_KEY, approval);
    }

    public void approved(DischargeApproval approval) {
        toRequester(approval, APPROVED_KEY, usernameOf(approval.getDoctor()));
    }

    public void rejected(DischargeApproval approval) {
        toRequester(approval, REJECTED_KEY, usernameOf(approval.getDoctor()));
    }

    public void closedWithStay(DischargeApproval approval) {
        toRequester(approval, CLOSED_WITH_STAY_KEY, null);
    }

    private void toRequester(DischargeApproval approval, String key, String actor) {
        UUID site = siteOf(approval);
        if (site == null) {
            return;
        }
        Set<String> readers = new LinkedHashSet<>();
        addActive(readers, approval.getNurse(), site);
        readers.removeIf(name -> name.equalsIgnoreCase(actor));
        send(readers, key, approval);
    }

    private void send(Set<String> readers, String key, DischargeApproval approval) {
        Object patient = approval.getPatient() != null && approval.getPatient().getFullName() != null
            ? approval.getPatient().getFullName() : NotificationLocalizer.key("patient.fallback.generic");
        for (String reader : readers) {
            notifications.createNotification(key, new Object[] {patient}, reader, TYPE, approval.getId());
        }
    }

    private static UUID siteOf(DischargeApproval approval) {
        return approval == null || approval.getHospital() == null ? null : approval.getHospital().getId();
    }

    private static String usernameOf(Staff staff) {
        return staff == null || staff.getUser() == null ? null : staff.getUser().getUsername();
    }

    private static void addActive(Set<String> readers, Staff provider, UUID hospital) {
        if (provider == null || !ActivePractitionerGuard.stillAt(provider, hospital)) {
            return;
        }
        String username = usernameOf(provider);
        if (username != null && !username.isBlank()) {
            readers.add(username);
        }
    }
}
