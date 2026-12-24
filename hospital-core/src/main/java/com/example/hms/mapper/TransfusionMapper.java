package com.example.hms.mapper;

import com.example.hms.enums.AboGroup;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.EmergencyBloodRelease;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientBloodGroup;
import com.example.hms.model.Staff;
import com.example.hms.model.TransfusionAdministration;
import com.example.hms.model.TransfusionCrossmatch;
import com.example.hms.model.TransfusionReaction;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.model.User;
import com.example.hms.payload.dto.transfusion.BloodUnitResponseDTO;
import com.example.hms.payload.dto.transfusion.CrossmatchResponseDTO;
import com.example.hms.payload.dto.transfusion.EmergencyBloodReleaseResponseDTO;
import com.example.hms.payload.dto.transfusion.PatientBloodGroupResponseDTO;
import com.example.hms.payload.dto.transfusion.TransfusionAdministrationResponseDTO;
import com.example.hms.payload.dto.transfusion.TransfusionReactionResponseDTO;
import com.example.hms.payload.dto.transfusion.TransfusionRequestResponseDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Entity to DTO for the transfusion module (Tier 2 item 28).
 *
 * <p>Derived flags — {@code screenCurrent}, {@code expired}, {@code usable},
 * {@code severe} — are computed on READ rather than stored, the stance NEWS2
 * took in V130. A unit does not become expired when somebody looks at it, and a
 * stored staleness flag is a staleness bug waiting to happen.
 */
@Component
@RequiredArgsConstructor
public class TransfusionMapper {

    /**
     * The derived flags below — screenCurrent, expired, usable — are all
     * "is this still valid NOW" questions, so the clock is injected here too
     * rather than read inline.
     */
    private final Clock clock;

    public PatientBloodGroupResponseDTO toDto(PatientBloodGroup group) {
        if (group == null) {
            return null;
        }
        return PatientBloodGroupResponseDTO.builder()
            .id(group.getId())
            .patientId(group.getPatient() != null ? group.getPatient().getId() : null)
            .patientName(patientName(group.getPatient()))
            .hospitalId(group.getHospital() != null ? group.getHospital().getId() : null)
            .aboGroup(group.getAboGroup())
            .rhFactor(group.getRhFactor())
            .antibodyScreen(group.getAntibodyScreen())
            .antibodyDetail(group.getAntibodyDetail())
            .specimenCollectedAt(group.getSpecimenCollectedAt())
            .performedAt(group.getPerformedAt())
            .expiresAt(group.getExpiresAt())
            .performedByName(staffName(group.getPerformedBy()))
            .superseded(group.getSuperseded())
            .screenCurrent(group.screenIsCurrent(LocalDateTime.now(clock)))
            .notes(group.getNotes())
            .correctionReason(group.getCorrectionReason())
            .createdAt(group.getCreatedAt())
            .build();
    }

    public BloodUnitResponseDTO toDto(BloodUnit unit) {
        if (unit == null) {
            return null;
        }
        return BloodUnitResponseDTO.builder()
            .id(unit.getId())
            .hospitalId(unit.getHospital() != null ? unit.getHospital().getId() : null)
            .requestId(unit.getRequest() != null ? unit.getRequest().getId() : null)
            .unitNumber(unit.getUnitNumber())
            .productType(unit.getProductType())
            .aboGroup(unit.getAboGroup())
            .rhFactor(unit.getRhFactor())
            .volumeMl(unit.getVolumeMl())
            .collectedOn(unit.getCollectedOn())
            .expiresOn(unit.getExpiresOn())
            .expired(unit.isExpiredOn(LocalDate.now(clock)))
            .source(unit.getSource())
            .status(unit.getStatus())
            .discardReason(unit.getDiscardReason())
            .notes(unit.getNotes())
            .awaitingReturn(unit.getStatus() == com.example.hms.enums.BloodUnitStatus.ISSUED
                && unit.getRequest() != null && unit.getRequest().isTerminal())
            .returnOutcome(unit.getReturnOutcome())
            .returnRecordedAt(unit.getReturnRecordedAt())
            .returnRecordedByName(unit.getReturnRecordedByName())
            .returnNote(unit.getReturnNote())
            .createdAt(unit.getCreatedAt())
            .build();
    }

    /** A crossmatch with the releases of its request: says whether one let the bag out since the result was marked. */
    public CrossmatchResponseDTO toDto(TransfusionCrossmatch crossmatch, List<EmergencyBloodRelease> releases) {
        CrossmatchResponseDTO dto = toDto(crossmatch);
        if (dto != null && crossmatch.isInvalidated() && releases != null && crossmatch.getBloodUnit() != null) {
            dto.setReleasedSinceInvalidation(releases.stream()
                .filter(release -> release.getBloodUnit() != null
                    && crossmatch.getBloodUnit().getId().equals(release.getBloodUnit().getId()))
                .anyMatch(crossmatch::isReleasedSinceInvalidation));
        }
        return dto;
    }

    public CrossmatchResponseDTO toDto(TransfusionCrossmatch crossmatch) {
        if (crossmatch == null) {
            return null;
        }
        BloodUnit unit = crossmatch.getBloodUnit();
        return CrossmatchResponseDTO.builder()
            .id(crossmatch.getId())
            .requestId(crossmatch.getRequest() != null ? crossmatch.getRequest().getId() : null)
            .bloodUnitId(unit != null ? unit.getId() : null)
            .unitNumber(unit != null ? unit.getUnitNumber() : null)
            .compatible(crossmatch.getCompatible())
            .method(crossmatch.getMethod())
            .incompatibilityReason(crossmatch.getIncompatibilityReason())
            .performedByName(staffName(crossmatch.getPerformedBy()))
            .performedAt(crossmatch.getPerformedAt())
            .expiresAt(crossmatch.getExpiresAt())
            .usable(crossmatch.isUsableAt(LocalDateTime.now(clock)))
            .invalidatedAt(crossmatch.getInvalidatedAt())
            .invalidationReason(crossmatch.getInvalidationReason())
            .sampleCollectedAt(crossmatch.getSampleCollectedAt())
            .antiglobulinMethod(crossmatch.getAntiglobulinMethod())
            .antigenNegative(crossmatch.getAntigenNegative())
            .rhKellMatched(crossmatch.getRhKellMatched())
            // Advisory only — computed from the pairing, never stored, and
            // deliberately not part of compatible/usable. See the DTO field.
            .plateletPairingPendingConfirmation(pendingConfirmation(crossmatch, unit))
            .build();
    }

    /**
     * Whether this crossmatch is the O-platelets-to-a-B-recipient pairing
     * whose intent is still an open clinical question (2026-08-26).
     *
     * <p>Fails to {@code false} on missing data rather than raising a flag
     * about a pairing it cannot actually identify — the opposite of the
     * fail-closed stance {@code AboGroup} takes, and correct here: this is an
     * advisory, and a spurious one costs a clinician's attention for nothing.
     */
    private boolean pendingConfirmation(TransfusionCrossmatch crossmatch, BloodUnit unit) {
        TransfusionRequest request = crossmatch.getRequest();
        if (unit == null || request == null || request.getBloodGroup() == null) {
            return false;
        }
        return AboGroup.isPlateletPairingPendingConfirmation(
            request.getBloodGroup().getAboGroup(),
            unit.getAboGroup(),
            request.getProductType());
    }

    public TransfusionRequestResponseDTO toDto(TransfusionRequest request,
                                               List<BloodUnit> units,
                                               List<TransfusionCrossmatch> crossmatches) {
        return toDto(request, units, crossmatches, List.of());
    }

    public EmergencyBloodReleaseResponseDTO toDto(EmergencyBloodRelease release) {
        BloodUnit unit = release.getBloodUnit();
        return EmergencyBloodReleaseResponseDTO.builder()
            .id(release.getId())
            .bloodUnitId(unit != null ? unit.getId() : null)
            .unitNumber(unit != null ? unit.getUnitNumber() : null)
            .releaseType(release.getReleaseType())
            .reason(release.getReason())
            .authoriserName(userName(release.getAuthoriser()))
            .issuedByName(userName(release.getIssuedBy()))
            .issuedAt(release.getIssuedAt())
            .antibodyWarning(Boolean.TRUE.equals(release.getAntibodyWarning()))
            .negativeUnobtainableStated(Boolean.TRUE.equals(release.getNegativeUnobtainableStated()))
            .negativeUnitsShown(release.getNegativeUnitsShown())
            .build();
    }

    /** The name a colleague knows this person by; the sign-in name when no name is on record. */
    public static String userName(User user) {
        if (user == null) {
            return null;
        }
        String first = user.getFirstName();
        String last = user.getLastName();
        String combined = ((first != null ? first.trim() : "") + " " + (last != null ? last.trim() : "")).trim();
        return combined.isEmpty() ? user.getUsername() : combined;
    }

    public TransfusionRequestResponseDTO toDto(TransfusionRequest request,
                                               List<BloodUnit> units,
                                               List<TransfusionCrossmatch> crossmatches,
                                               List<EmergencyBloodRelease> releases) {
        if (request == null) {
            return null;
        }
        PatientBloodGroup group = request.getBloodGroup();
        Patient patient = request.getPatient();
        // MRN is per-hospital (a patient registered at two facilities holds
        // two), so it is resolved against THIS request's hospital rather than
        // read off the patient as if it were a single global identifier.
        UUID hospitalId = request.getHospital() != null ? request.getHospital().getId() : null;
        TransfusionRequestResponseDTO.TransfusionRequestResponseDTOBuilder builder = TransfusionRequestResponseDTO.builder()
            .id(request.getId())
            .authorUserId(authorUserId(request))
            .hospitalId(hospitalId)
            .encounterId(request.getEncounter() != null ? request.getEncounter().getId() : null)
            .productType(request.getProductType())
            .unitsRequested(request.getUnitsRequested())
            .indication(request.getIndication())
            .urgency(request.getUrgency())
            .status(request.getStatus())
            .requestedByName(staffName(request.getRequestedBy()))
            .requestedAt(request.getRequestedAt())
            .requiredBy(request.getRequiredBy())
            .cancelReason(request.getCancelReason())
            .notes(request.getNotes())
            .units(units == null ? List.of() : units.stream().map(this::toDto).toList())
            .crossmatches(crossmatches == null ? List.of()
                : crossmatches.stream().map(crossmatch -> toDto(crossmatch, releases)).toList())
            .emergencyReleases(releases == null ? List.of() : releases.stream().map(this::toDto).toList())
            .createdAt(request.getCreatedAt());
        withPatient(builder, patient, hospitalId);
        withBloodGroup(builder, group);
        return builder.build();
    }

    private static UUID authorUserId(TransfusionRequest request) {
        return request.getRequestedBy() != null && request.getRequestedBy().getUser() != null
            ? request.getRequestedBy().getUser().getId() : null;
    }

    /** The patient's identity at this request's hospital, and the group recorded on the chart. */
    private void withPatient(TransfusionRequestResponseDTO.TransfusionRequestResponseDTOBuilder builder,
                             Patient patient, UUID hospitalId) {
        if (patient == null) {
            return;
        }
        builder.patientId(patient.getId())
            .patientName(patientName(patient))
            .patientMrn(hospitalId != null ? patient.getMrnForHospital(hospitalId) : null)
            .patientDateOfBirth(patient.getDateOfBirth())
            // QA r70 D3221: the chart's group, shown beside the lab-typed one, never in its place.
            .patientDeclaredBloodType(patient.getBloodType());
    }

    /** The type and screen the request stands on; an untyped request has none (and no current screen). */
    private void withBloodGroup(TransfusionRequestResponseDTO.TransfusionRequestResponseDTOBuilder builder,
                                PatientBloodGroup group) {
        if (group == null) {
            builder.screenCurrent(false);
            return;
        }
        builder.bloodGroupId(group.getId())
            .patientAboGroup(group.getAboGroup())
            .patientRhFactor(group.getRhFactor())
            .screenCurrent(group.screenIsCurrent(LocalDateTime.now(clock)));
    }

    public TransfusionAdministrationResponseDTO toDto(TransfusionAdministration administration,
                                                      List<TransfusionReaction> reactions,
                                                      TransfusionCrossmatch crossmatch) {
        if (administration == null) {
            return null;
        }
        BloodUnit unit = administration.getBloodUnit();
        return TransfusionAdministrationResponseDTO.builder()
            .id(administration.getId())
            .requestId(administration.getRequest() != null ? administration.getRequest().getId() : null)
            .bloodUnitId(unit != null ? unit.getId() : null)
            .unitNumber(unit != null ? unit.getUnitNumber() : null)
            .patientId(administration.getPatient() != null ? administration.getPatient().getId() : null)
            .patientName(patientName(administration.getPatient()))
            .status(administration.getStatus())
            .startedAt(administration.getStartedAt())
            .completedAt(administration.getCompletedAt())
            .volumeTransfusedMl(administration.getVolumeTransfusedMl())
            .administeredByName(staffName(administration.getAdministeredBy()))
            .verifiedByName(staffName(administration.getVerifiedBy()))
            .verificationMethod(administration.getVerificationMethod())
            .verifierConfirmedAt(administration.getVerifierConfirmedAt())
            .verifierConfirmationMethod(administration.getVerifierConfirmationMethod())
            .unitVolumeMl(unit != null ? unit.getVolumeMl() : null)
            .baselineTemperatureCelsius(administration.getBaselineTemperatureCelsius())
            .baselineHeartRateBpm(administration.getBaselineHeartRateBpm())
            .baselineSystolicBpMmHg(administration.getBaselineSystolicBpMmHg())
            .baselineDiastolicBpMmHg(administration.getBaselineDiastolicBpMmHg())
            .baselineRespiratoryRateBpm(administration.getBaselineRespiratoryRateBpm())
            .baselineSpo2Percent(administration.getBaselineSpo2Percent())
            .baselineVitalsMissing(administration.hasNoBaselineVitals())
            .stopReason(administration.getStopReason())
            .notes(administration.getNotes())
            .reactions(reactions == null ? List.of() : reactions.stream().map(this::toDto).toList())
            .crossmatch(toDto(crossmatch))
            .build();
    }

    public TransfusionReactionResponseDTO toDto(TransfusionReaction reaction) {
        if (reaction == null) {
            return null;
        }
        return TransfusionReactionResponseDTO.builder()
            .id(reaction.getId())
            .administrationId(reaction.getAdministration() != null ? reaction.getAdministration().getId() : null)
            .patientId(reaction.getPatient() != null ? reaction.getPatient().getId() : null)
            .patientName(patientName(reaction.getPatient()))
            .reactionType(reaction.getReactionType())
            .severity(reaction.getSeverity())
            .onsetAt(reaction.getOnsetAt())
            .signsSymptoms(reaction.getSignsSymptoms())
            .actionsTaken(reaction.getActionsTaken())
            .unitReturnedToLab(reaction.getUnitReturnedToLab())
            .reportedByName(staffName(reaction.getReportedBy()))
            .reportedAt(reaction.getReportedAt())
            .severe(reaction.isSevere())
            .build();
    }

    private String patientName(Patient patient) {
        return patient != null ? patient.getFullName() : null;
    }

    private String staffName(Staff staff) {
        if (staff == null) {
            return null;
        }
        String full = staff.getFullName();
        return full != null && !full.isBlank() ? full : staff.getName();
    }
}
