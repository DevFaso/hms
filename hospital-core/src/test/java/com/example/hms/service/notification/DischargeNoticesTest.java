package com.example.hms.service.notification;

import com.example.hms.model.Admission;
import com.example.hms.model.DischargeApproval;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** QA r127 A-04: a discharge request and its answer ring a bell. */
@ExtendWith(MockitoExtension.class)
class DischargeNoticesTest {

    @Mock private NotificationService notifications;
    @Mock private News2CareTeam teams;

    private DischargeNotices notices;
    private Hospital hospital;
    private DischargeApproval approval;

    @BeforeEach
    void setUp() {
        notices = new DischargeNotices(notifications, teams);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Test");
        patient.setLastName("Patient");
        approval = new DischargeApproval();
        approval.setId(UUID.randomUUID());
        approval.setHospital(hospital);
        approval.setPatient(patient);
        approval.setNurse(staff("nurse.one"));
    }

    private Staff staff(String username) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setActive(true);
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setActive(true);
        return staff;
    }

    @Test
    @DisplayName("requested: the stay's attending doctor is told, by name of the patient, never the requester")
    void aRequestTellsTheAttendingDoctor() {
        Admission stay = new Admission();
        stay.setAttendingPhysician(staff("dr.attending"));
        stay.setAdmittingProvider(staff("dr.admitting"));
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        notices.requested(approval, List.of(stay));

        verify(notifications).createNotification(eq(DischargeNotices.REQUESTED_KEY), args.capture(),
            eq("dr.attending"), eq("ANNOUNCEMENT"), eq(approval.getId()));
        assertThat(args.getValue()).containsExactly("Test Patient");
        verify(notifications, never()).createNotification(any(), any(), eq("nurse.one"), any(), any(UUID.class));
        verifyNoInteractions(teams);
    }

    @Test
    @DisplayName("requested with no doctor on the stay: the doctors on call are told")
    void aRequestFallsBackToTheDoctorsOnCall() {
        when(teams.onCallDoctors(hospital.getId())).thenReturn(new LinkedHashSet<>(Set.of("dr.oncall", "nurse.one")));

        notices.requested(approval, List.of(new Admission()));

        verify(notifications).createNotification(eq(DischargeNotices.REQUESTED_KEY), any(), eq("dr.oncall"),
            eq("ANNOUNCEMENT"), eq(approval.getId()));
        verify(notifications, never()).createNotification(any(), any(), eq("nurse.one"), any(), any(UUID.class));
    }

    @Test
    @DisplayName("approved, refused, closed with the stay: the nurse who asked is told")
    void anAnswerTellsTheNurse() {
        approval.setDoctor(staff("dr.attending"));

        notices.approved(approval);
        notices.rejected(approval);
        notices.closedWithStay(approval);

        for (String key : List.of(DischargeNotices.APPROVED_KEY, DischargeNotices.REJECTED_KEY,
                DischargeNotices.CLOSED_WITH_STAY_KEY)) {
            verify(notifications).createNotification(eq(key), any(), eq("nurse.one"), eq("ANNOUNCEMENT"),
                eq(approval.getId()));
        }
    }

    @Test
    @DisplayName("every notice exists in French, English and Spanish and names the patient")
    void everyNoticeIsWrittenInTheThreeLanguages() {
        org.springframework.context.MessageSource bundles = com.example.hms.i18n.TestMessageSources.bundles();
        for (String key : List.of(DischargeNotices.REQUESTED_KEY, DischargeNotices.APPROVED_KEY,
                DischargeNotices.REJECTED_KEY, DischargeNotices.CLOSED_WITH_STAY_KEY)) {
            for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
                assertThat(bundles.getMessage(key, new Object[] {"Test Patient"}, locale))
                    .as(key + " " + locale).contains("Test Patient").doesNotContain("{0}");
            }
        }
    }
}
