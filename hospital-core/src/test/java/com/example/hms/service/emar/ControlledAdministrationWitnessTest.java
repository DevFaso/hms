package com.example.hms.service.emar;

import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.pharmacy.PrescriptionControlledResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D922 (decision 2026-10-28): the witness of a controlled dose at administration. */
class ControlledAdministrationWitnessTest {

    private final PrescriptionControlledResolver resolver = mock(PrescriptionControlledResolver.class);
    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final com.example.hms.service.pharmacy.ControlledWitnessConfirmation confirmation =
        mock(com.example.hms.service.pharmacy.ControlledWitnessConfirmation.class);
    private final ControlledAdministrationWaste waste = mock(ControlledAdministrationWaste.class);
    private final ControlledAdministrationWitness witness =
        new ControlledAdministrationWitness(resolver, assignments, users, confirmation, waste);

    private final UUID nurse = UUID.randomUUID();
    private final UUID colleague = UUID.randomUUID();
    private final Hospital hospital = new Hospital();
    private final Prescription morphine = new Prescription();

    @BeforeEach
    void setUp() {
        hospital.setId(UUID.randomUUID());
        morphine.setHospital(hospital);
        morphine.setMedicationName("Morphine");
    }

    @Test
    void aControlledDoseNeedsAWitness() {
        when(resolver.isControlled(morphine)).thenReturn(true);

        assertThatThrownBy(() -> witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, null, nurse))
            .isInstanceOf(BusinessException.class)
            // QA D1282: the refusal names the field, so the dose dialog marks the witness picker.
            .hasFieldOrPropertyWithValue("field", "witnessUserId");
    }

    @Test
    void theNurseGivingItCannotWitnessIt() {
        when(resolver.isControlled(morphine)).thenReturn(true);

        assertThatThrownBy(() -> witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, nurse, nurse))
            .isInstanceOf(BusinessException.class);
        verify(assignments, never()).existsActiveWitness(any(), any(), any());
    }

    @Test
    void theWitnessMustBeAnActiveClinicianOfThePrescriptionsHospital() {
        when(resolver.isControlled(morphine)).thenReturn(true);
        when(assignments.existsActiveWitness(eq(colleague), eq(hospital.getId()), any())).thenReturn(false);

        assertThatThrownBy(() -> witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, colleague, nurse))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void aColleagueOfTheHospitalWitnessesIt() {
        User other = new User();
        other.setId(colleague);
        when(resolver.isControlled(morphine)).thenReturn(true);
        when(assignments.existsActiveWitness(colleague, hospital.getId(),
            ControlledAdministrationWitness.WITNESS_ROLE_CODES)).thenReturn(true);
        when(users.findById(colleague)).thenReturn(Optional.of(other));
        when(confirmation.isConfirmedForAdministration(colleague, nurse, hospital.getId())).thenReturn(true);

        assertThat(witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, colleague, nurse)).isSameAs(other);
    }

    /** QA R97-28: a colleague picked in the list who has not confirmed themselves is not a witness. */
    @Test
    void aWitnessWhoHasNotConfirmedIsRefused() {
        User other = new User();
        other.setId(colleague);
        when(resolver.isControlled(morphine)).thenReturn(true);
        when(assignments.existsActiveWitness(colleague, hospital.getId(),
            ControlledAdministrationWitness.WITNESS_ROLE_CODES)).thenReturn(true);
        when(users.findById(colleague)).thenReturn(Optional.of(other));
        when(confirmation.isConfirmedForAdministration(colleague, nurse, hospital.getId())).thenReturn(false);

        assertThatThrownBy(() -> witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, colleague, nurse))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("field", "witnessUserId")
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.witness.notConfirmed");
    }

    /** QA R97-28: a confirmation given to another colleague, or at another hospital, confirms nothing here. */
    @Test
    void theConfirmationIsAskedForThisNurseAtThisHospital() {
        User other = new User();
        other.setId(colleague);
        when(resolver.isControlled(morphine)).thenReturn(true);
        when(assignments.existsActiveWitness(colleague, hospital.getId(),
            ControlledAdministrationWitness.WITNESS_ROLE_CODES)).thenReturn(true);
        when(users.findById(colleague)).thenReturn(Optional.of(other));
        when(confirmation.isConfirmedForAdministration(any(), any(), any())).thenReturn(false);
        when(confirmation.isConfirmedForAdministration(colleague, nurse, hospital.getId())).thenReturn(true);

        witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, colleague, nurse);

        verify(confirmation).isConfirmedForAdministration(colleague, nurse, hospital.getId());
    }

    /** QA R97-28: at the bedside the witness is never the person giving the dose. */
    @Test
    void theNurseCannotConfirmAsTheirOwnWitness() {
        User self = new User();
        self.setId(nurse);

        UUID hospitalId = hospital.getId();
        assertThatThrownBy(() -> witness.confirmWitness(nurse, "secret", self, hospitalId))
            .isInstanceOf(BusinessException.class);
        verify(confirmation, never()).confirmForAdministration(any(), any(), any(), any());
    }

    /** QA R97-28: only an active nurse, midwife or doctor of the same hospital confirms. */
    @Test
    void aColleagueOfAnotherHospitalCannotConfirm() {
        User self = new User();
        self.setId(nurse);
        when(assignments.existsActiveWitness(colleague, hospital.getId(),
            ControlledAdministrationWitness.WITNESS_ROLE_CODES)).thenReturn(false);

        UUID hospitalId = hospital.getId();
        assertThatThrownBy(() -> witness.confirmWitness(colleague, "secret", self, hospitalId))
            .isInstanceOf(BusinessException.class);
        verify(confirmation, never()).confirmForAdministration(any(), any(), any(), any());
    }

    /** QA R97-28: an eligible colleague confirms with their own factor, for this nurse at this hospital. */
    @Test
    void anEligibleColleagueConfirmsWithTheirOwnFactor() {
        User self = new User();
        self.setId(nurse);
        User other = new User();
        other.setId(colleague);
        when(assignments.existsActiveWitness(colleague, hospital.getId(),
            ControlledAdministrationWitness.WITNESS_ROLE_CODES)).thenReturn(true);
        when(users.findById(colleague)).thenReturn(Optional.of(other));

        witness.confirmWitness(colleague, "secret", self, hospital.getId());

        verify(confirmation).confirmForAdministration(other, self, hospital.getId(), "secret");
    }

    @Test
    void noWitnessForAnOrdinaryDrugOrADoseNotGiven() {
        when(resolver.isControlled(morphine)).thenReturn(false);
        assertThat(witness.resolve(morphine, MedicationAdministrationStatus.GIVEN, colleague, nurse)).isNull();

        when(resolver.isControlled(morphine)).thenReturn(true);
        assertThat(witness.resolve(morphine, MedicationAdministrationStatus.HELD, null, nurse)).isNull();
        assertThat(witness.resolve(morphine, MedicationAdministrationStatus.REFUSED, null, nurse)).isNull();
    }
}
