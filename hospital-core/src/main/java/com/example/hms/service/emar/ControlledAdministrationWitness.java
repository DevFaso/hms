package com.example.hms.service.emar;

import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.pharmacy.ControlledWitnessConfirmation;
import com.example.hms.service.pharmacy.PrescriptionControlledResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/**
 * QA D922 (user decision 2026-10-28): the one copy of the witness rule at
 * administration. A dose of a controlled drug is GIVEN only with a second
 * clinician of the same hospital as witness, never the person giving it, as
 * real hospitals require. Both the station MAR and the eMAR record the dose
 * through {@code NurseTaskServiceImpl#recordMedicationAdministration}, which
 * calls this before anything is written.
 *
 * <p>"Controlled" is {@link PrescriptionControlledResolver}'s answer: the
 * prescriber's tick OR the hospital catalogue's flag. A drug the catalogue
 * marks controlled is always controlled, whatever the prescriber ticked; this
 * supersedes decision D654 ("the guard keys only on the prescriber's tick")
 * for administration.
 */
@Component
@RequiredArgsConstructor
public class ControlledAdministrationWitness {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_WITNESS_USER_ID = "witnessUserId";


    /** Who may witness a dose: a second nurse, midwife or doctor of the hospital. */
    public static final Set<String> WITNESS_ROLE_CODES =
        com.example.hms.security.ControlledDrugWitnessRoles.CLINICIAN_ROLE_CODES;

    private final PrescriptionControlledResolver controlledResolver;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final UserRepository userRepository;
    /** QA R97-28: the witness's own confirmation, the one the pharmacy asks of the witness of a movement. */
    private final ControlledWitnessConfirmation confirmation;
    /** QA R97-28: what was drawn and discarded; recorded only with the witness this class confirmed. */
    private final ControlledAdministrationWaste waste;

    /**
     * The witness of this administration: {@code null} when none is needed
     * (not a GIVEN dose, or not a controlled drug: any witness sent is then not
     * recorded, so the column means one thing), otherwise the validated
     * witness. Refuses, in the caller's language, a missing witness, the
     * administering user, anyone who is not an active clinician of the
     * prescription's hospital, and (QA R97-28) a witness who has not confirmed
     * themselves, for this administering user at this hospital, in the last
     * few minutes: a name picked in a list is not a witness.
     */
    public User resolve(Prescription prescription, MedicationAdministrationStatus status,
                        UUID witnessUserId, UUID administeringUserId) {
        if (status != MedicationAdministrationStatus.GIVEN || prescription == null
                || !controlledResolver.isControlled(prescription)) {
            return null;
        }
        if (witnessUserId == null) {
            // QA D1282: named, so the dose dialog marks the witness picker.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.required",
                prescription.getMedicationName() != null ? prescription.getMedicationName() : "-");
        }
        if (witnessUserId.equals(administeringUserId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.notSelf");
        }
        UUID hospitalId = prescription.getHospital() != null ? prescription.getHospital().getId() : null;
        if (hospitalId == null
                || !assignmentRepository.existsActiveWitness(witnessUserId, hospitalId, WITNESS_ROLE_CODES)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.invalid");
        }
        User witness = userRepository.findById(witnessUserId)
            .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.invalid"));
        if (!confirmation.isConfirmedForAdministration(witnessUserId, administeringUserId, hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.notConfirmed");
        }
        return witness;
    }

    /**
     * QA R97-28: the witness's own confirmation at the bedside, for the controlled doses {@code performer}
     * is about to record at {@code hospitalId}. The same eligibility as {@link #resolve} (not the performer,
     * an active nurse, midwife or doctor of this hospital), then the witness's password or authenticator
     * code ({@link ControlledWitnessConfirmation#confirm}, audited with ids only). Returns the confirmation
     * that now stands.
     */
    public StockWitnessConfirmation confirmWitness(UUID witnessUserId, String secret, User performer, UUID hospitalId) {
        if (witnessUserId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.chooseFirst");
        }
        if (performer == null || performer.getId() == null || witnessUserId.equals(performer.getId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.notSelf");
        }
        if (hospitalId == null
                || !assignmentRepository.existsActiveWitness(witnessUserId, hospitalId, WITNESS_ROLE_CODES)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.invalid");
        }
        User witness = userRepository.findById(witnessUserId)
            .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(FIELD_WITNESS_USER_ID, "nurse.mar.witness.invalid"));
        return confirmation.confirmForAdministration(witness, performer, hospitalId, secret);
    }

    /**
     * QA R97-28: the quantity drawn and the quantity discarded the nurse stated for this dose, validated
     * ({@link ControlledAdministrationWaste#resolve}); {@code confirmedWitness} is {@link #resolve}'s answer.
     */
    public ControlledAdministrationWaste.Stated statedWaste(
            Prescription prescription, MedicationAdministrationStatus status,
            java.math.BigDecimal quantityDrawn, java.math.BigDecimal wasteQuantity, User confirmedWitness) {
        return waste.resolve(prescription, status, quantityDrawn, wasteQuantity, confirmedWitness);
    }

    /** QA R97-28: keeps the stated quantities on the saved administration and writes the register's row. */
    public void recordWaste(com.example.hms.model.MedicationAdministrationRecord administration,
                            Prescription prescription, ControlledAdministrationWaste.Stated stated,
                            UUID administeringUserId) {
        if (stated != null && administration != null) {
            waste.keep(administration, prescription, stated, administeringUserId, administration.getWitnessUser());
        }
    }

    /** QA R97-28: how this colleague would confirm (TOTP, PASSWORD or UNAVAILABLE), for the picker. */
    public String confirmationMethodOf(User witness) {
        return confirmation.methodFor(witness);
    }
}
