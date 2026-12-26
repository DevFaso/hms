package com.example.hms.service.transfusion;

import com.example.hms.enums.InBasketPriority;
import com.example.hms.enums.TransfusionReactionSeverity;
import com.example.hms.enums.TransfusionUrgency;
import com.example.hms.model.Admission;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.TransfusionAdministration;
import com.example.hms.model.TransfusionReaction;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.model.User;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.lab.CriticalResultRecipients;
import com.example.hms.service.support.StaffNoticeDelivery;
import com.example.hms.service.support.StaffNoticeDelivery.Notice;
import com.example.hms.service.support.StaffNoticeDelivery.Reader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA R117: who is told of an emergency blood request and of a transfusion reaction, and how urgently. */
@SuppressWarnings("unchecked")
class BloodBankNoticesTest {

    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final CriticalResultRecipients doctors = mock(CriticalResultRecipients.class);
    private final StaffNoticeDelivery delivery = mock(StaffNoticeDelivery.class);
    private final BloodBankNotices notices = new BloodBankNotices(assignments, admissions, users, doctors, delivery);

    private final Hospital hospital = new Hospital();
    private final Patient patient = new Patient();
    private final User technician = user("lab.tech");
    private final User director = user("lab.director");
    private final User requester = user("dr.requester");
    private final User attending = user("dr.attending");
    private final User nurse = user("nurse");

    @BeforeEach
    void setUp() {
        hospital.setId(UUID.randomUUID());
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Awa");
        patient.setLastName("Test");
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospital.getId(), BloodBankNotices.BLOOD_BANK_ROLE_CODES))
            .thenReturn(List.of(technician, director));
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospital.getId(), Set.of("ROLE_LAB_DIRECTOR")))
            .thenReturn(List.of(director));
        when(assignments.existsActiveWitness(any(), eq(hospital.getId()), eq(BloodBankNotices.CLINICIAN_ROLE_CODES)))
            .thenReturn(true);
        Admission stay = new Admission();
        stay.setAttendingPhysician(staff(attending));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(eq(patient.getId()), eq(hospital.getId()), any()))
            .thenReturn(List.of(stay));
    }

    private static User user(String username) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        return user;
    }

    private static Staff staff(User user) {
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        return staff;
    }

    private TransfusionRequest request() {
        TransfusionRequest request = new TransfusionRequest();
        request.setId(UUID.randomUUID());
        request.setHospital(hospital);
        request.setPatient(patient);
        request.setRequestedBy(staff(requester));
        request.setUnitsRequested(2);
        request.setUrgency(TransfusionUrgency.EMERGENCY);
        request.setIndication("Postpartum haemorrhage");
        return request;
    }

    private TransfusionReaction reaction(TransfusionReactionSeverity severity) {
        BloodUnit bag = new BloodUnit();
        bag.setUnitNumber("BAG-1");
        TransfusionAdministration administration = new TransfusionAdministration();
        administration.setRequest(request());
        administration.setBloodUnit(bag);
        TransfusionReaction reaction = new TransfusionReaction();
        reaction.setId(UUID.randomUUID());
        reaction.setHospital(hospital);
        reaction.setPatient(patient);
        reaction.setAdministration(administration);
        reaction.setSeverity(severity);
        reaction.setSignsSymptoms("Chills, dyspnoea");
        reaction.setReportedBy(staff(nurse));
        return reaction;
    }

    private Notice told(List<String> inBasket, List<String> bell) {
        ArgumentCaptor<Notice> notice = ArgumentCaptor.forClass(Notice.class);
        ArgumentCaptor<Collection<Reader>> items = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Collection<Reader>> rings = ArgumentCaptor.forClass(Collection.class);
        verify(delivery).afterCommit(notice.capture(), items.capture(), rings.capture());
        assertThat(items.getValue()).extracting(Reader::username).containsExactlyInAnyOrderElementsOf(inBasket);
        assertThat(rings.getValue()).extracting(Reader::username).containsExactlyInAnyOrderElementsOf(bell);
        return notice.getValue();
    }

    @Test
    void anEmergencyRequestIsUrgentForEverybodyOfTheBloodBank_andNamesNoIndication() {
        TransfusionRequest request = request();

        notices.emergencyRequested(request);

        ArgumentCaptor<Notice> notice = ArgumentCaptor.forClass(Notice.class);
        ArgumentCaptor<Collection<Reader>> readers = ArgumentCaptor.forClass(Collection.class);
        verify(delivery).afterCommit(notice.capture(), readers.capture());
        assertThat(readers.getValue()).extracting(Reader::username).containsExactlyInAnyOrder("lab.tech", "lab.director");
        assertThat(notice.getValue().priority()).isEqualTo(InBasketPriority.URGENT);
        assertThat(notice.getValue().hospitalId()).isEqualTo(hospital.getId());
        assertThat(notice.getValue().referenceId()).isEqualTo(request.getId());
        assertThat(notice.getValue().args().toString()).doesNotContain("haemorrhage");
    }

    @Test
    void aSevereReactionIsUrgentForTheBloodBank_andLeavesTheDoctorsAndTheDirectorsTaskToTheLadder() {
        notices.reactionRecorded(reaction(TransfusionReactionSeverity.SEVERE));

        Notice notice = told(List.of("lab.tech"), List.of("lab.tech", "lab.director"));
        assertThat(notice.priority()).isEqualTo(InBasketPriority.URGENT);
        assertThat(notice.args().toString()).doesNotContain("dyspnoea");
    }

    @Test
    void anotherReactionTellsTheBloodBank_whoAskedForTheBlood_andTheAttendingDoctor() {
        notices.reactionRecorded(reaction(TransfusionReactionSeverity.MILD));

        List<String> everybody = List.of("lab.tech", "lab.director", "dr.requester", "dr.attending");
        assertThat(told(everybody, everybody).priority()).isEqualTo(InBasketPriority.NORMAL);
        verify(doctors, never()).cover(any(), any());
    }

    @Test
    void whoReportedTheReactionIsNotTold() {
        TransfusionReaction reaction = reaction(TransfusionReactionSeverity.MILD);
        reaction.setReportedBy(staff(attending));

        notices.reactionRecorded(reaction);

        List<String> others = List.of("lab.tech", "lab.director", "dr.requester");
        told(others, others);
    }

    @Test
    void whenNeitherDoctorWorksHereAnyMoreTheCoveringOneIsTold() {
        User cover = user("dr.cover");
        when(assignments.existsActiveWitness(any(), any(), any())).thenReturn(false);
        when(doctors.cover(hospital.getId(), "dr.requester")).thenReturn(Set.of("Dr.Cover"));
        when(users.findByUsernameInIgnoreCase(List.of("dr.cover"))).thenReturn(List.of(cover));

        notices.reactionRecorded(reaction(TransfusionReactionSeverity.MODERATE));

        List<String> readers = List.of("lab.tech", "lab.director", "dr.cover");
        told(readers, readers);
    }

    @Test
    void theAdmittingDoctorAnswersForAStayWithNoAttendingOne() {
        Admission stay = new Admission();
        stay.setAdmittingProvider(staff(requester));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(any(), any(), any())).thenReturn(List.of(stay));

        assertThat(notices.responsibleDoctorUsername(patient.getId(), hospital.getId())).contains("dr.requester");
        assertThat(notices.responsibleDoctorUsername(null, hospital.getId())).isEmpty();
    }
}
