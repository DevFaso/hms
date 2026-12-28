package com.example.hms.service.support;

import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who is still told about a record of a hospital: the person named on it while their staff record, account and
 * role are switched on and the staff record has not moved to another hospital.
 */
@DisplayName("A person named on a record is told while they still work at its hospital")
class ActivePractitionerGuardStillAtTest {

    private final Hospital here = hospital();
    private final Hospital elsewhere = hospital();

    @Test
    void aCurrentStaffMemberOfTheHospitalIsTold() {
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, true), here)).isTrue();
    }

    @Test
    void anEndedRoleIsNotTold() {
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, false), here)).isFalse();
    }

    @Test
    void aStaffRecordOrAnAccountSwitchedOffIsNotTold() {
        assertThat(ActivePractitionerGuard.stillAt(staff(here, false, true, true), here)).isFalse();
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, false, true), here)).isFalse();
        assertThat(ActivePractitionerGuard.stillAt(null, here)).isFalse();
    }

    @Test
    void aStaffRecordThatMovedToAnotherHospitalIsNotToldOfWhatItLeftBehind() {
        assertThat(ActivePractitionerGuard.stillAt(staff(elsewhere, true, true, true), here)).isFalse();
    }

    @Test
    void aRecordWithNoHospitalSaysNothingAboutAMove() {
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, true), (Hospital) null)).isTrue();
        assertThat(ActivePractitionerGuard.stillAt(staff(null, true, true, true), here)).isTrue();
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, true), new Hospital())).isTrue();
    }

    @Test
    void aRecordHoldingItsHospitalAsAnIdIsReadTheSameWay() {
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, true), here.getId())).isTrue();
        assertThat(ActivePractitionerGuard.stillAt(staff(elsewhere, true, true, true), here.getId())).isFalse();
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, false), here.getId())).isFalse();
        assertThat(ActivePractitionerGuard.stillAt(staff(here, true, true, true), (UUID) null)).isTrue();
    }

    private static Hospital hospital() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        return hospital;
    }

    private static Staff staff(Hospital at, boolean recordOn, boolean accountOn, boolean roleOn) {
        return Staff.builder()
            .hospital(at)
            .active(recordOn)
            .user(User.builder().username("someone").isActive(accountOn).build())
            .assignment(UserRoleHospitalAssignment.builder().active(roleOn).build())
            .build();
    }
}
