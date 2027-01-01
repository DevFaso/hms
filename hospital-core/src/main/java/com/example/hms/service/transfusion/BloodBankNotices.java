package com.example.hms.service.transfusion;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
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
import com.example.hms.security.RoleExpansion;
import com.example.hms.service.lab.CriticalResultRecipients;
import com.example.hms.service.support.StaffNoticeDelivery;
import com.example.hms.service.support.StaffNoticeDelivery.About;
import com.example.hms.service.support.StaffNoticeDelivery.Notice;
import com.example.hms.service.support.StaffNoticeDelivery.Reader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA R117: what the bedside and the blood bank tell each other as it happens. An emergency request reaches the
 * blood bank of the hospital at once, and a transfusion reaction reaches the blood bank and the doctors of the
 * patient. Everyone told holds an active assignment at the hospital of the record, and the texts name the patient
 * and the request or the bag, never a clinical detail.
 *
 * <p>A severe reaction is also an urgent alert on the escalation ladder, which tells the doctors and the laboratory
 * director and waits for an acknowledgement; this notice then tells the rest of the blood bank.
 */
@Component
@RequiredArgsConstructor
public class BloodBankNotices {

    private static final String URGENT_TITLE_KEY = "transfusion.urgentRequest.inBasketTitle";
    private static final String URGENT_BODY_KEY = "transfusion.urgentRequest.inBasketBody";
    public static final String EMERGENCY_TITLE_KEY = "transfusion.emergencyRequest.inBasketTitle";
    public static final String EMERGENCY_BODY_KEY = "transfusion.emergencyRequest.inBasketBody";
    /** The reference is the request; a bag going out, or the request cancelled, closes the notice. */
    public static final String EMERGENCY_REFERENCE_TYPE = "TRANSFUSION_EMERGENCY_REQUEST";
    public static final String REACTION_TITLE_KEY = "transfusion.reaction.notice.inBasketTitle";
    public static final String REACTION_BODY_KEY = "transfusion.reaction.notice.inBasketBody";
    /** The reference is the reaction. */
    public static final String REACTION_REFERENCE_TYPE = "TRANSFUSION_REACTION_NOTICE";

    /** The blood bank of a hospital: its laboratory, as TransfusionController admits it. */
    public static final Set<String> BLOOD_BANK_ROLE_CODES = Set.of(SecurityConstants.ROLE_LAB_DIRECTOR,
        SecurityConstants.ROLE_LAB_SCIENTIST, SecurityConstants.ROLE_LAB_TECHNICIAN, SecurityConstants.ROLE_LAB_MANAGER);

    /** Who asks for blood and answers for the patient who receives it. */
    public static final Set<String> CLINICIAN_ROLE_CODES = Set.of(SecurityConstants.ROLE_DOCTOR,
        RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON, SecurityConstants.ROLE_MIDWIFE);

    private static final Set<String> DIRECTOR_ROLE_CODES = Set.of(SecurityConstants.ROLE_LAB_DIRECTOR);

    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AdmissionRepository admissionRepository;
    private final UserRepository userRepository;
    private final CriticalResultRecipients doctors;
    private final StaffNoticeDelivery delivery;

    /** An emergency request was made: urgent, for everybody of the blood bank. In the request's transaction. */
    public void emergencyRequested(TransfusionRequest request) {
        UUID hospitalId = idOf(request.getHospital());
        if (request.getId() == null || hospitalId == null) {
            return;
        }
        Patient patient = request.getPatient();
        boolean urgent = request.getUrgency() == com.example.hms.enums.TransfusionUrgency.URGENT;
        delivery.afterCommit(new Notice(hospitalId, EMERGENCY_REFERENCE_TYPE, request.getId(), InBasketItemType.TASK,
            InBasketPriority.URGENT, urgent ? URGENT_TITLE_KEY : EMERGENCY_TITLE_KEY,
            urgent ? URGENT_BODY_KEY : EMERGENCY_BODY_KEY,
            List.of(nameOf(patient), Objects.requireNonNullElse(request.getUnitsRequested(), 1)),
            about(patient, request.getEncounter())), holders(hospitalId, BLOOD_BANK_ROLE_CODES));
    }

    /** The emergency request is answered: a bag went out, or the request was cancelled. */
    public void emergencyAnswered(UUID requestId) {
        delivery.withdraw(requestId, EMERGENCY_REFERENCE_TYPE);
    }

    /** A reaction was recorded. In the reaction's transaction; whoever recorded it is not told. */
    public void reactionRecorded(TransfusionReaction reaction) {
        TransfusionAdministration administration = reaction.getAdministration();
        UUID hospitalId = idOf(reaction.getHospital());
        if (reaction.getId() == null || hospitalId == null || administration == null) {
            return;
        }
        UUID reporter = userIdOf(reaction.getReportedBy());
        Patient patient = reaction.getPatient();
        TransfusionRequest request = administration.getRequest();
        boolean severe = reaction.isSevere();
        List<Reader> bloodBank = without(holders(hospitalId, BLOOD_BANK_ROLE_CODES), reporter);
        Set<Reader> inBasket = new LinkedHashSet<>(bloodBank);
        Set<Reader> bell = new LinkedHashSet<>(bloodBank);
        if (severe) {
            // The ladder files the alert of the doctors and the task of the laboratory directors: not twice.
            holders(hospitalId, DIRECTOR_ROLE_CODES).forEach(inBasket::remove);
        } else {
            List<Reader> clinicians = clinicians(request, patient, hospitalId, reporter);
            inBasket.addAll(clinicians);
            bell.addAll(clinicians);
        }
        String unit = administration.getBloodUnit() == null || administration.getBloodUnit().getUnitNumber() == null
            ? "" : administration.getBloodUnit().getUnitNumber();
        delivery.afterCommit(new Notice(hospitalId, REACTION_REFERENCE_TYPE, reaction.getId(), InBasketItemType.TASK,
            severe ? InBasketPriority.URGENT : InBasketPriority.NORMAL, REACTION_TITLE_KEY, REACTION_BODY_KEY,
            List.of(nameOf(patient), unit), about(patient, request == null ? null : request.getEncounter())),
            inBasket, bell);
    }

    /** The doctor who answers for the patient's open stay at the hospital: the attending, else who admitted. */
    public Optional<String> responsibleDoctorUsername(UUID patientId, UUID hospitalId) {
        return responsibleDoctor(patientId, hospitalId).map(User::getUsername);
    }

    /**
     * Who asked for the blood and who answers for the patient, while they still work at the hospital; when neither
     * can be told, the covering doctor.
     */
    private List<Reader> clinicians(TransfusionRequest request, Patient patient, UUID hospitalId, UUID reporter) {
        Set<User> named = new LinkedHashSet<>();
        Staff requester = request == null ? null : request.getRequestedBy();
        if (requester != null && requester.getUser() != null) {
            named.add(requester.getUser());
        }
        responsibleDoctor(patient == null ? null : patient.getId(), hospitalId).ifPresent(named::add);
        List<Reader> able = without(named.stream()
            .filter(user -> assignmentRepository.existsActiveWitness(user.getId(), hospitalId, CLINICIAN_ROLE_CODES))
            .map(Reader::of).toList(), reporter);
        if (!able.isEmpty()) {
            return able;
        }
        Set<String> cover = new LinkedHashSet<>();
        doctors.cover(hospitalId, requester == null || requester.getUser() == null
            ? null : requester.getUser().getUsername()).forEach(username -> cover.add(username.toLowerCase(Locale.ROOT)));
        return cover.isEmpty() ? List.of()
            : without(userRepository.findByUsernameInIgnoreCase(List.copyOf(cover)).stream().map(Reader::of).toList(), reporter);
    }

    private Optional<User> responsibleDoctor(UUID patientId, UUID hospitalId) {
        if (patientId == null || hospitalId == null) {
            return Optional.empty();
        }
        return admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId, AdmissionStatus.OPEN)
            .stream()
            .max(Comparator.comparing(Admission::getAdmissionDateTime, Comparator.nullsFirst(Comparator.naturalOrder())))
            .map(stay -> stay.getAttendingPhysician() != null ? stay.getAttendingPhysician() : stay.getAdmittingProvider())
            .map(Staff::getUser);
    }

    private List<Reader> holders(UUID hospitalId, Set<String> roles) {
        return assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, roles).stream()
            .map(Reader::of).distinct().toList();
    }

    private static List<Reader> without(Collection<Reader> readers, UUID userId) {
        List<Reader> kept = new ArrayList<>(readers);
        kept.removeIf(reader -> Objects.equals(reader.userId(), userId));
        return kept;
    }

    private static UUID idOf(Hospital hospital) {
        return hospital == null ? null : hospital.getId();
    }

    private static UUID userIdOf(Staff staff) {
        return staff == null || staff.getUser() == null ? null : staff.getUser().getId();
    }

    private static String nameOf(Patient patient) {
        return patient == null || patient.getFullName() == null ? "" : patient.getFullName();
    }

    private static About about(Patient patient, Encounter encounter) {
        return new About(patient == null ? null : patient.getId(), patient == null ? null : patient.getFullName(),
            encounter == null ? null : encounter.getId());
    }
}
