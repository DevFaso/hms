package com.example.hms.service;

import com.example.hms.exception.PatientAlreadyRegisteredException;
import com.example.hms.payload.dto.AdminSignupRequest;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.UserResponseDTO;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.utility.MessageUtil;
import com.example.hms.security.tenant.ActingScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * QA D626: a patient registration on {@code POST /users/admin-register}
 * creates the account AND the patient record in ONE transaction, so no caller
 * can leave a PATIENT account without a patient record behind (the old
 * two-call flow relied on the client's compensation delete).
 */
@Service
@RequiredArgsConstructor
public class PatientAccountRegistrationService {

    private final UserService userService;
    private final PatientService patientService;
    private final Validator validator;
    private final ActingScopeResolver actingScopeResolver;
    private final PatientRepository patientRepository;

    /**
     * The record is written at the hospital the account's PATIENT assignment
     * gets (UserServiceImpl.resolveHospitalForPatient): the pinned acting
     * hospital first, else the hospital the body names.
     */
    @Transactional
    public UserResponseDTO registerPatient(AdminSignupRequest request, Locale locale) {
        // QA D1414: the account carries the names too, and the record's are judged at its create.
        com.example.hms.utility.PatientIdentityRules.requireNameWithLetters("firstName", request.getFirstName(), null);
        com.example.hms.utility.PatientIdentityRules.requireNameWithLetters("lastName", request.getLastName(), null);
        UUID patientHospitalId = actingScopeResolver.current() instanceof ActingScope.Pinned pinned
            ? pinned.hospitalId()
            : request.getHospitalId();
        PatientRequestDTO patient = request.getPatient();
        UserResponseDTO user = userService.createUserWithRolesAndHospital(request);
        // QA D725: an e-mail or phone that already belongs to a patient used to
        // re-use that person's record and register it here silently, throwing
        // away every field the desk had just typed. The registrar is told
        // instead (409, rolled back with the account call) and the form offers
        // the existing record through the explicit link action.
        if (patientRepository.findByUserId(user.getId()).isPresent()) {
            throw new PatientAlreadyRegisteredException(
                MessageUtil.resolveOrRaw("patient.registration.existingRecord"));
        }
        patient.setUserId(user.getId());
        patient.setHospitalId(patientHospitalId);
        Set<ConstraintViolation<PatientRequestDTO>> violations = validator.validate(patient,
            jakarta.validation.groups.Default.class, PatientRequestDTO.HomeContacts.class);
        if (!violations.isEmpty()) {
            // Rolls the account back with it.
            throw new ConstraintViolationException(violations);
        }
        PatientResponseDTO created = patientService.createPatientByStaff(patient, locale);
        user.setPatientId(created.getId());
        return user;
    }

    /**
     * QA D1592: the patient record of a baby a recorded delivery registers,
     * through the same two steps as a desk registration: the PATIENT account
     * (at the delivering hospital, UserService.createNewbornPatientAccount),
     * then the record, its hospital registration and MRN
     * (PatientService.createNewbornPatient). One transaction with the delivery.
     * Called by NewbornRegistrationService only (NewbornRegistrationGuardTest).
     */
    @Transactional
    public PatientResponseDTO registerNewborn(AdminSignupRequest account, PatientRequestDTO patient,
                                              UUID deliveringHospitalId, Locale locale) {
        UserResponseDTO user = userService.createNewbornPatientAccount(account, deliveringHospitalId);
        if (patientRepository.findByUserId(user.getId()).isPresent()) {
            throw new PatientAlreadyRegisteredException(
                MessageUtil.resolveOrRaw("patient.registration.existingRecord"));
        }
        patient.setUserId(user.getId());
        patient.setHospitalId(deliveringHospitalId);
        return patientService.createNewbornPatient(patient, locale);
    }
}
