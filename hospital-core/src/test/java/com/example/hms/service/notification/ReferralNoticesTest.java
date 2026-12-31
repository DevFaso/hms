package com.example.hms.service.notification;

import com.example.hms.model.Department;
import com.example.hms.model.GeneralReferral;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.News2CareTeam;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.mockito.Mockito.*;

class ReferralNoticesTest {
    private final NotificationService bell = mock(NotificationService.class);
    private final News2CareTeam teams = mock(News2CareTeam.class);
    private final StaffRepository staff = mock(StaffRepository.class);
    private final com.example.hms.repository.DepartmentRepository departments =
        mock(com.example.hms.repository.DepartmentRepository.class);
    private final ReferralNotices notices = new ReferralNotices(bell, staff, teams, departments);

    private Department department(String name) {
        Department department = new Department();
        department.setId(UUID.randomUUID());
        department.setName(name);
        return department;
    }

    /** QA r127 A-02: a routine obstetric referral reaches the maternity department's doctors, never its sender. */
    @Test
    void qaR127A02_aRoutineObstetricReferralReachesTheObstetricDoctors() {
        Department maternity = department("Maternité");
        Department general = department("Médecine générale");
        when(departments.findByHospitalId(site)).thenReturn(List.of(general, maternity));
        when(staff.findActiveUsernamesByHospitalDepartmentAndRole(site, maternity.getId(), "ROLE_DOCTOR"))
            .thenReturn(List.of("obstetrician", "sender"));
        when(staff.findActiveUsernamesByHospitalDepartmentAndRole(site, general.getId(), "ROLE_DOCTOR"))
            .thenReturn(List.of("generalist"));

        int told = notices.obstetricSubmitted(site, id, true, "sender");

        org.assertj.core.api.Assertions.assertThat(told).isEqualTo(1);
        verify(bell).createNotification("clinicalWork.referral.obstetricReceived", new Object[0], "obstetrician", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
        verifyNoInteractions(teams);
    }

    /** QA r127 A-02: one that is not routine also reaches the doctors on call, under its own wording. */
    @Test
    void qaR127A02_anUrgentObstetricReferralAlsoReachesTheDoctorsOnCall() {
        Department maternity = department("Gynécologie-obstétrique");
        when(departments.findByHospitalId(site)).thenReturn(List.of(maternity));
        when(staff.findActiveUsernamesByHospitalDepartmentAndRole(site, maternity.getId(), "ROLE_DOCTOR"))
            .thenReturn(List.of("obstetrician"));
        when(teams.onCallDoctors(site)).thenReturn(Set.of("cover"));

        notices.obstetricSubmitted(site, id, false, "midwife");

        verify(bell).createNotification("clinicalWork.referral.obstetricReceivedUrgent", new Object[0], "obstetrician", "ANNOUNCEMENT", id);
        verify(bell).createNotification("clinicalWork.referral.obstetricReceivedUrgent", new Object[0], "cover", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }

    /** QA r127 A-02: no obstetric doctor: the doctors on call, else every doctor, else the administrators. */
    @Test
    void qaR127A02_anObstetricReferralAlwaysFindsAStandIn() {
        when(departments.findByHospitalId(site)).thenReturn(List.of(department("Médecine générale")));
        when(teams.onCallDoctors(site)).thenReturn(Set.of("cover"));
        notices.obstetricSubmitted(site, id, true, "midwife");
        verify(bell).createNotification("clinicalWork.referral.obstetricReceived", new Object[0], "cover", "ANNOUNCEMENT", id);

        when(teams.onCallDoctors(site)).thenReturn(Set.of());
        when(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_PHYSICIAN")).thenReturn(List.of("doctor", "midwife"));
        notices.obstetricSubmitted(site, id, true, "midwife");
        verify(bell).createNotification("clinicalWork.referral.obstetricReceived", new Object[0], "doctor", "ANNOUNCEMENT", id);

        when(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_PHYSICIAN")).thenReturn(List.of());
        when(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_HOSPITAL_ADMIN")).thenReturn(List.of("admin"));
        org.assertj.core.api.Assertions.assertThat(notices.obstetricSubmitted(site, id, false, "midwife")).isEqualTo(1);
        verify(bell).createNotification("clinicalWork.referral.obstetricReceivedUrgent", new Object[0], "admin", "ANNOUNCEMENT", id);

        when(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_HOSPITAL_ADMIN")).thenReturn(List.of());
        org.assertj.core.api.Assertions.assertThat(notices.obstetricSubmitted(site, id, true, "midwife")).isZero();
        verifyNoMoreInteractions(bell);
    }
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


    @Test
    void qaR126A05_theSenderLearnsOfAcceptanceClosureAndExpiryAndTheReceiverOfAWithdrawal() {
        Staff sender = reader();
        Staff receiver = reader();
        receiver.getUser().setUsername("receiver");
        Hospital receiving = new Hospital();
        receiving.setId(UUID.randomUUID());
        receiver.setHospital(receiving);
        var referral = new GeneralReferral();
        referral.setId(id);
        referral.setHospital(sender.getHospital());
        referral.setReceivingHospital(receiving);
        referral.setReferringProvider(sender);
        referral.setReceivingProvider(receiver);
        referral.setSubmittedAt(java.time.LocalDateTime.now());

        notices.accepted(referral);
        notices.completed(referral);
        notices.expired(referral);
        notices.cancelled(referral);

        verify(bell).createNotification("clinicalWork.referral.accepted", new Object[0], "reader", "ANNOUNCEMENT", id);
        verify(bell).createNotification("clinicalWork.referral.completed", new Object[0], "reader", "ANNOUNCEMENT", id);
        verify(bell).createNotification("clinicalWork.referral.expired", new Object[0], "reader", "ANNOUNCEMENT", id);
        verify(bell).createNotification("clinicalWork.referral.cancelled", new Object[0], "receiver", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void qaR126A05_aSenderWhoLeftAndANeverSentDraftTellNobody() {
        Staff sender = reader();
        sender.setActive(false);
        Staff receiver = reader();
        receiver.getUser().setUsername("receiver");
        var referral = new GeneralReferral();
        referral.setId(id);
        referral.setHospital(sender.getHospital());
        referral.setReferringProvider(sender);
        referral.setReceivingProvider(receiver);

        notices.accepted(referral);
        notices.completed(referral);
        notices.expired(referral);
        // Cancelled as a draft: the receiver never heard of it.
        notices.cancelled(referral);
        referral.setHospital(null);
        notices.completed(referral);
        notices.cancelled(referral);

        verifyNoInteractions(bell);
    }

    @Test
    void qaR126A05_theMidwifeLearnsThatHerObstetricReferralWasClosedUnlessSheClosedIt() {
        Staff midwife = reader();
        notices.obstetricClosed(midwife, site, id, "obstetrician");
        notices.obstetricClosed(midwife, site, id, "READER");
        notices.obstetricClosed(midwife, UUID.randomUUID(), id, "obstetrician");
        verify(bell).createNotification("clinicalWork.referral.obstetricClosed", new Object[0], "reader", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void administratorReceivesUnnamedReferralWhenOnlySenderIsAvailable() {
        var referral = new GeneralReferral();
        referral.setHospital(reader().getHospital());
        referral.setReferringProvider(reader());
        referral.setId(id);
        var department = new Department();
        department.setId(UUID.randomUUID());
        referral.setTargetDepartment(department);
        when(staff.findActiveUsernamesByHospitalDepartmentAndRole(eq(site), eq(department.getId()), anyString()))
            .thenReturn(List.of("reader"));
        when(teams.onCallDoctors(site)).thenReturn(Set.of("reader"));
        when(staff.findActiveUsernamesByHospitalAndRole(site, "ROLE_HOSPITAL_ADMIN")).thenReturn(List.of("admin"));
        notices.submitted(referral);
        verify(bell).createNotification("clinicalWork.referral.received", new Object[0], "admin", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void departmentRecipientsAreDeduplicatedAndDoNotAlsoPageOnCall() {
        var referral = new GeneralReferral();
        var department = new Department();
        department.setId(UUID.randomUUID());
        referral.setId(id);
        referral.setReceivingHospital(reader().getHospital());
        referral.setTargetDepartment(department);
        when(staff.findActiveUsernamesByHospitalDepartmentAndRole(eq(site), eq(department.getId()), anyString()))
            .thenReturn(List.of("department"));
        notices.submitted(referral);
        verify(bell).createNotification("clinicalWork.referral.received", new Object[0], "department", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
        verifyNoInteractions(teams);
    }

    @Test
    void anUnstaffedDepartmentUsesTheReceivingSitesCover() {
        var referral = new GeneralReferral();
        var department = new Department();
        department.setId(UUID.randomUUID());
        referral.setTargetDepartment(department);
        referral.setId(id);
        referral.setHospital(reader().getHospital());
        referral.setTargetFacilityName(" ");
        when(teams.onCallDoctors(site)).thenReturn(Set.of("cover"));
        notices.submitted(referral);
        verify(bell).createNotification("clinicalWork.referral.received", new Object[0], "cover", "ANNOUNCEMENT", id);
        verifyNoMoreInteractions(bell);
    }

    @Test
    void externalDestinationsAndMissingSitesNeverPageTheSendingHospital() {
        var referral = new GeneralReferral();
        notices.submitted(referral);
        notices.rejected(referral);
        referral.setHospital(new Hospital());
        notices.submitted(referral);
        referral.setReferringProvider(reader());
        notices.rejected(referral);
        referral.setHospital(reader().getHospital());
        referral.setTargetFacilityName("External");
        notices.submitted(referral);
        verifyNoInteractions(staff, teams, bell);
    }

    @Test
    void onlyAnActiveLocalAccountReceivesTheNotice() {
        Staff provider = reader();
        checkUnavailable(null);
        provider.setActive(false);
        checkUnavailable(provider);
        provider.setActive(true);
        provider.setHospital(null);
        checkUnavailable(provider);
        provider.setHospital(reader().getHospital());
        provider.getHospital().setId(UUID.randomUUID());
        checkUnavailable(provider);
        provider.getHospital().setId(site);
        provider.getUser().setActive(false);
        checkUnavailable(provider);
        provider.getUser().setActive(true);
        provider.getUser().setDeleted(true);
        checkUnavailable(provider);
        provider.getUser().setDeleted(false);
        provider.getUser().setUsername(null);
        checkUnavailable(provider);
        provider.setUser(null);
        checkUnavailable(provider);
        verifyNoInteractions(bell);
    }

    private void checkUnavailable(Staff provider) {
        var referral = new GeneralReferral();
        referral.setId(id);
        referral.setHospital(reader().getHospital());
        referral.setReferringProvider(provider);
        notices.rejected(referral);
    }
}
