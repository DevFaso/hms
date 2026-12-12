package com.example.hms.service.maternity;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterType;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.EncounterRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** QA R97-38: a labour episode names its stay only when the stay is known for certain; nothing is matched later. */
class LabourStayLinkTest {

    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final LabourStayLink link = new LabourStayLink(admissions, encounters);

    private final Patient mother = new Patient();
    private final Hospital hospital = new Hospital();

    @BeforeEach
    void setUp() {
        mother.setId(UUID.randomUUID());
        hospital.setId(UUID.randomUUID());
    }

    private Admission admission(AdmissionType type) {
        Admission a = new Admission();
        a.setId(UUID.randomUUID());
        a.setPatient(mother);
        a.setHospital(hospital);
        a.setAdmissionType(type);
        return a;
    }

    private void openStays(Admission... stays) {
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(mother.getId(), hospital.getId(), AdmissionStatus.OPEN))
            .thenReturn(List.of(stays));
    }

    @Test
    void herOneOpenLabourStayIsTheOneAnEpisodeNames() {
        Admission stay = admission(AdmissionType.LABOR_DELIVERY);
        openStays(stay, admission(AdmissionType.ELECTIVE));

        assertThat(link.openLabourStayOf(mother.getId(), hospital.getId())).contains(stay.getId());
    }

    @Test
    void noStayIsNamedWhenNoneOrSeveralLabourStaysAreOpen() {
        openStays(admission(AdmissionType.ELECTIVE));
        assertThat(link.openLabourStayOf(mother.getId(), hospital.getId())).isEmpty();

        openStays(admission(AdmissionType.LABOR_DELIVERY), admission(AdmissionType.LABOR_DELIVERY));
        assertThat(link.openLabourStayOf(mother.getId(), hospital.getId())).isEmpty();
    }

    @Test
    void onlyASavedLabourAdmissionIsALabourStay() {
        assertThat(LabourStayLink.isLabourStay(admission(AdmissionType.LABOR_DELIVERY))).isTrue();
        assertThat(LabourStayLink.isLabourStay(admission(AdmissionType.ELECTIVE))).isFalse();
        assertThat(LabourStayLink.isLabourStay(null)).isFalse();
    }

    @Test
    void theStayVisitIsHerInpatientVisitOfThatStayAtThatHospital() {
        UUID stayId = UUID.randomUUID();
        DeliveryRecord delivery = DeliveryRecord.builder().patient(mother).hospital(hospital).build();
        Encounter visit = new Encounter();
        visit.setPatient(mother);
        visit.setHospital(hospital);
        visit.setEncounterType(EncounterType.INPATIENT);
        when(encounters.findFirstByAdmissionIdOrderByEncounterDateDesc(stayId)).thenReturn(Optional.of(visit));

        assertThat(link.stayEncounterOf(delivery, stayId)).containsSame(visit);

        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        visit.setPatient(other);
        assertThat(link.stayEncounterOf(delivery, stayId)).isEmpty();
    }

    @Test
    void anEpisodeWithNoLinkHasNoStayVisitAndNothingIsLookedUp() {
        DeliveryRecord delivery = DeliveryRecord.builder().patient(mother).hospital(hospital).build();

        assertThat(link.stayEncounterOf(delivery, null)).isEmpty();

        verifyNoInteractions(encounters, admissions);
    }
}
