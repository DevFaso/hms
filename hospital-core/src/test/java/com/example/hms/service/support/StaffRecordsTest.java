package com.example.hms.service.support;

import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.SessionStaffRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Which of a person's staff records a request means")
class StaffRecordsTest {

    private static final UUID PERSON = UUID.randomUUID();
    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID HOSPITAL_C = UUID.randomUUID();

    private final StaffRepository repository = mock(StaffRepository.class);
    private final Staff atA = record(HOSPITAL_A, 2);
    private final Staff atB = record(HOSPITAL_B, 1);

    private static Staff record(UUID hospitalId, int daysAgo) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        staff.setCreatedAt(LocalDateTime.of(2026, 1, 10, 8, 0).minusDays(daysAgo));
        return staff;
    }

    @Test
    @DisplayName("the one at the hospital named; without one there, or without a hospital, the oldest")
    void atTheHospital() {
        when(repository.findByUserIdAndHospitalId(PERSON, HOSPITAL_B)).thenReturn(Optional.of(atB));
        when(repository.findByUserIdAndHospitalId(PERSON, HOSPITAL_C)).thenReturn(Optional.empty());
        when(repository.findFirstByUserIdOrderByCreatedAtAsc(PERSON)).thenReturn(Optional.of(atA));

        assertThat(StaffRecords.at(repository, PERSON, HOSPITAL_B)).contains(atB);
        assertThat(StaffRecords.at(repository, PERSON, HOSPITAL_C)).contains(atA);
        assertThat(StaffRecords.at(repository, PERSON, null)).contains(atA);
        assertThat(StaffRecords.at(repository, null, HOSPITAL_B)).isEmpty();
    }

    @Test
    @DisplayName("their work is read at the hospital acted at, by any record of theirs; with none named, at the oldest's")
    void theirWork() {
        when(repository.findByUserIdAndHospitalId(PERSON, HOSPITAL_B)).thenReturn(Optional.of(atB));
        when(repository.findByUserIdAndHospitalId(PERSON, HOSPITAL_C)).thenReturn(Optional.empty());
        when(repository.findFirstByUserIdOrderByCreatedAtAsc(PERSON)).thenReturn(Optional.of(atA));
        try {
            com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(PERSON, HOSPITAL_B);
            assertThat(StaffRecords.work(repository, PERSON)).contains(new StaffRecords.Work(atB.getId(), HOSPITAL_B));
            com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(PERSON, HOSPITAL_C);
            assertThat(StaffRecords.work(repository, PERSON)).as("no record here: never the other hospital's work")
                .contains(new StaffRecords.Work(atA.getId(), HOSPITAL_C));
        } finally {
            com.example.hms.security.tenant.ActingScopeTestSupport.clear();
        }
        assertThat(StaffRecords.work(repository, PERSON)).contains(new StaffRecords.Work(atA.getId(), HOSPITAL_A));
        assertThat(StaffRecords.work(repository, UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("the same choice among records already read, whatever their order")
    void picked() {
        assertThat(StaffRecords.pick(List.of(atA, atB), HOSPITAL_B)).contains(atB);
        assertThat(StaffRecords.pick(List.of(atB, atA), HOSPITAL_C)).contains(atA);
        assertThat(StaffRecords.pick(List.of(atB, atA), null)).contains(atA);
        assertThat(StaffRecords.pick(List.of(), HOSPITAL_A)).isEmpty();
        assertThat(StaffRecords.pick(null, HOSPITAL_A)).isEmpty();
    }

    @Test
    @DisplayName("a session is described by a record of a hospital it works at, its first hospital's before another")
    void ofASession() {
        var nurseAtB = List.of(new SessionStaffRecord.WorkRow(HOSPITAL_B, "ROLE_NURSE"));
        var both = List.of(new SessionStaffRecord.WorkRow(HOSPITAL_A, "ROLE_NURSE"),
            new SessionStaffRecord.WorkRow(HOSPITAL_B, "ROLE_NURSE"));
        var everywhere = List.of(new SessionStaffRecord.WorkRow(null, "ROLE_SUPER_ADMIN"),
            new SessionStaffRecord.WorkRow(HOSPITAL_B, "ROLE_DOCTOR"));

        assertThat(SessionStaffRecord.of(List.of(atA, atB), nurseAtB, HOSPITAL_B)).contains(atB);
        assertThat(SessionStaffRecord.of(List.of(atA, atB), both, HOSPITAL_B)).contains(atB);
        assertThat(SessionStaffRecord.of(List.of(atB, atA), both, null)).contains(atA);
        assertThat(SessionStaffRecord.of(List.of(atA, atB), everywhere, null))
            .as("the hospital worked at before one the unbound role merely reaches").contains(atB);
        assertThat(SessionStaffRecord.of(List.of(atA), nurseAtB, HOSPITAL_B)).isEmpty();
        assertThat(SessionStaffRecord.of(null, nurseAtB, HOSPITAL_B)).isEmpty();
    }
}
