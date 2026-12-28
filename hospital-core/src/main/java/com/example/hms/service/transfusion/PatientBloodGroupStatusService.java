package com.example.hms.service.transfusion;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.RhFactor;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientBloodGroup;
import com.example.hms.payload.dto.BloodGroupStatusDTO;
import com.example.hms.payload.dto.transfusion.AntibodyStatusResponseDTO;
import com.example.hms.payload.dto.transfusion.GroupKnownElsewhereDTO;
import com.example.hms.repository.PatientBloodGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D3901 (r77, High): the one place that says what the patient's blood group IS on a screen.
 *
 * <p>Before it, the record showed {@code Patient.bloodType} (typed at registration or by a doctor's PATCH) in red
 * bold as if verified, never the laboratory's grouping, so a patient grouped B+ by the laboratory read « A+ » in the
 * header, the safety strip, the Dossier médical, the nurse station and the printed summary. Now every response that
 * carries the typed group carries a {@link BloodGroupStatusDTO} beside it, built here:
 * <ul>
 *   <li>the CONFIRMED group is read, never copied: the blood bank's current (not superseded) grouping at the acting
 *       hospital. A new grouping, a correction (which supersedes) and a repeat are therefore on the record the
 *       moment the laboratory saves them, and nothing typed on the chart can overwrite them;</li>
 *   <li>the DECLARED group is {@code Patient.bloodType}, unchanged and still editable by a doctor, nurse or midwife
 *       (a patient's card is useful information before the laboratory has grouped them), always labelled
 *       « déclaré (non vérifié) »;</li>
 *   <li>a disagreement is flagged, and the confirmed group wins on screen.</li>
 * </ul>
 * The allo-immunisation flag ({@link PositiveAntibodyScreenService}) is added on the reads of one chart only: it
 * follows the patient to every hospital, and each time another hospital's record is shown the read is accounted.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PatientBloodGroupStatusService {

    private final PatientBloodGroupRepository bloodGroupRepository;
    /** Lazy: the antibody service reaches the in-basket and the users; the mappers that call this must not. */
    private final ObjectProvider<PositiveAntibodyScreenService> antibodyScreen;

    /**
     * V380: the permanent RhD positive exposure flag, read for the patient at every hospital like the antibody
     * flag. Lazy for the same reason; set by the container, absent in a test that builds this by hand.
     */
    private ObjectProvider<OPositiveReleaseAuthorityService> positiveAuthority;

    @org.springframework.beans.factory.annotation.Autowired
    public void setPositiveAuthority(ObjectProvider<OPositiveReleaseAuthorityService> positiveAuthority) {
        this.positiveAuthority = positiveAuthority;
    }

    /**
     * QA D4151: the severe transfusion reaction on record, for the safety line of one chart. Lazy like the
     * others; absent in a test that builds this by hand.
     */
    private ObjectProvider<SevereTransfusionReactionLookup> reactions;

    @org.springframework.beans.factory.annotation.Autowired
    public void setReactions(ObjectProvider<SevereTransfusionReactionLookup> reactions) {
        this.reactions = reactions;
    }

    /**
     * QA D4151 (r81) and its review: a severe reaction stopped the transfusion, alerted the doctors and the
     * laboratory, and then appeared nowhere on the patient's record: the next prescriber of blood saw nothing.
     * It follows the patient to every hospital, like the antibody flag, with the hospital that holds it.
     */
    private void withSevereReaction(BloodGroupStatusDTO status, UUID patientId, UUID hospitalId) {
        SevereTransfusionReactionLookup lookup = reactions == null ? null : reactions.getIfAvailable();
        if (lookup == null) {
            return;
        }
        Optional<SevereTransfusionReactionLookup.SevereReaction> newest = lookup.shownAt(patientId, hospitalId);
        status.setSevereTransfusionReaction(newest.isPresent());
        newest.ifPresent(reaction -> {
            status.setSevereTransfusionReactionType(reaction.type());
            status.setSevereTransfusionReactionAt(reaction.onsetAt());
            status.setSevereTransfusionReactionHospitalName(reaction.hospitalName());
        });
    }

    /** Declared and confirmed, for a read at {@code hospitalId}. No hospital (an unscoped read): declared only. */
    public BloodGroupStatusDTO of(Patient patient, UUID hospitalId) {
        if (patient == null) {
            return null;
        }
        Optional<PatientBloodGroup> current = patient.getId() == null || hospitalId == null
            ? Optional.empty()
            : bloodGroupRepository.findCurrentWithHospital(patient.getId(), hospitalId);
        return build(patient.getBloodType(), current.orElse(null));
    }

    /**
     * {@link #of} for many patients at one hospital, in one read: a ward's list must not read per row (QA D1314).
     * Keyed by patient id; every patient given has an entry.
     */
    public java.util.Map<UUID, BloodGroupStatusDTO> ofAll(java.util.Collection<Patient> patients, UUID hospitalId) {
        java.util.Map<UUID, PatientBloodGroup> current = new java.util.HashMap<>();
        java.util.List<UUID> ids = patients.stream().map(Patient::getId).filter(java.util.Objects::nonNull).toList();
        if (hospitalId != null && !ids.isEmpty()) {
            bloodGroupRepository.findCurrentForPatients(hospitalId, ids)
                .forEach(group -> current.put(group.getPatient().getId(), group));
        }
        java.util.Map<UUID, BloodGroupStatusDTO> out = new java.util.HashMap<>();
        for (Patient patient : patients) {
            if (patient.getId() != null) {
                out.put(patient.getId(), build(patient.getBloodType(), current.get(patient.getId())));
            }
        }
        return out;
    }

    /**
     * {@link #of} with the allo-immunisation flag and the antibody identified, for the reads of one chart (the
     * patient record, the safety strip). The flag is read for the patient at every hospital.
     */
    public BloodGroupStatusDTO withAntibodies(Patient patient, UUID hospitalId) {
        BloodGroupStatusDTO status = of(patient, hospitalId);
        if (status == null || patient.getId() == null) {
            return status;
        }
        withSharedGrouping(status, patient, hospitalId);
        withExposure(status, patient.getId(), hospitalId);
        withSevereReaction(status, patient.getId(), hospitalId);
        PositiveAntibodyScreenService screens = antibodyScreen.getIfAvailable();
        if (screens == null) {
            return status;
        }
        AntibodyStatusResponseDTO antibodies = screens.status(patient.getId(), hospitalId);
        status.setAlloImmunised(antibodies != null && antibodies.isAlloImmunised());
        if (antibodies != null && antibodies.isIdentified()) {
            status.setAntibodySpecificities(antibodies.getAntibodySpecificities());
        }
        return status;
    }

    /**
     * QA R116-P5-06: a group the laboratory of hospital A confirmed read « Non renseigné » at hospital B. With no
     * grouping here, the chart shows the newest current grouping of a hospital the patient's sharing rules open to
     * this one ({@link com.example.hms.service.recordaccess.RecordAccessPolicy#readableHospitalIds}), flagged
     * {@code confirmedElsewhere} (re-check before transfusing), and the read is accounted. The blood bank's own
     * grouping endpoints are untouched: compatibility is decided on this hospital's grouping only.
     */
    private void withSharedGrouping(BloodGroupStatusDTO status, Patient patient, UUID hospitalId) {
        if (status.getConfirmed() != null || hospitalId == null) {
            return;
        }
        Optional<PatientBloodGroup> shared = sharedGrouping(patient.getId(), hospitalId);
        if (shared.isEmpty()) {
            return;
        }
        BloodGroupStatusDTO elsewhere = build(patient.getBloodType(), shared.get());
        status.setConfirmed(elsewhere.getConfirmed());
        status.setConfirmedAt(elsewhere.getConfirmedAt());
        status.setConfirmedHospitalName(elsewhere.getConfirmedHospitalName());
        status.setDiscrepancy(elsewhere.isDiscrepancy());
        status.setConfirmedElsewhere(Boolean.TRUE);
    }

    /**
     * The newest current grouping of another hospital that the patient's sharing rules open to a read at
     * {@code hospitalId} by the caller, accounted as a cross-hospital read. The one place that decides it, for the
     * chart and for the blood bank alike.
     */
    private Optional<PatientBloodGroup> sharedGrouping(UUID patientId, UUID hospitalId) {
        com.example.hms.service.recordaccess.RecordAccessPolicy policy =
            recordAccessPolicy == null ? null : recordAccessPolicy.getIfAvailable();
        if (policy == null) {
            return Optional.empty();
        }
        UUID requester = com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        java.util.Set<UUID> readable = policy.readableHospitalIds(requester, patientId, hospitalId);
        if (readable == null || readable.isEmpty()) {
            return Optional.empty();
        }
        Optional<PatientBloodGroup> shared = bloodGroupRepository.findCurrentAtEveryHospital(patientId).stream()
            .filter(group -> group.getHospital() != null && group.getHospital().getId() != null
                && !hospitalId.equals(group.getHospital().getId()) && readable.contains(group.getHospital().getId()))
            .findFirst();
        if (shared.isEmpty()) {
            return shared;
        }
        com.example.hms.service.recordaccess.CrossHospitalReachRecorder recorder =
            reachRecorder == null ? null : reachRecorder.getIfAvailable();
        if (recorder != null) {
            recorder.recordReach(patientId, hospitalId, requester, null,
                com.example.hms.service.recordaccess.CrossHospitalReachRecorder.reachOf(
                    java.util.Collections.singletonList(shared.get().getHospital().getId()), hospitalId),
                "Cross-hospital blood group read on the treatment relationship");
        }
        return shared;
    }

    /**
     * QA r125 I-01: a woman typed O negative at hospital A read « not typed » on every screen of hospital B's blood
     * bank, while B's chart said the group. For a patient with no current grouping at {@code hospitalId}, what
     * another hospital typed, under the same sharing rules as the chart ({@link #sharedGrouping}) and accounted
     * the same way. Empty when this hospital has typed the patient: its own grouping is the one shown.
     *
     * <p>It is information for the reader and nothing else. The answer is text and a flag
     * ({@link GroupKnownElsewhereDTO}); the release, crossmatch and compatibility rules keep reading this
     * hospital's grouping only, so a patient known elsewhere stays untyped here for every one of them. A read that
     * fails shows nothing and never fails the blood bank's own answer.
     *
     * <p>Review of #1924: the blood bank calls this while it answers a write (an emergency request just saved).
     * A read that threw inside that transaction marked it rollback-only, and catching the exception did not save
     * the request. The read therefore runs in a read-only transaction of its own: whatever happens to it, the
     * caller's transaction is untouched.
     */
    public Optional<GroupKnownElsewhereDTO> knownElsewhere(UUID patientId, UUID hospitalId) {
        if (patientId == null || hospitalId == null) {
            return Optional.empty();
        }
        try {
            org.springframework.transaction.PlatformTransactionManager manager =
                transactionManager == null ? null : transactionManager.getIfAvailable();
            if (manager == null) {
                return readKnownElsewhere(patientId, hospitalId);
            }
            org.springframework.transaction.support.TransactionTemplate ownTransaction =
                new org.springframework.transaction.support.TransactionTemplate(manager);
            ownTransaction.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            ownTransaction.setReadOnly(true);
            GroupKnownElsewhereDTO known = ownTransaction.execute(
                status -> readKnownElsewhere(patientId, hospitalId).orElse(null));
            return Optional.ofNullable(known);
        } catch (RuntimeException ex) {
            log.warn("Blood group known at another hospital not read for patient {} at hospital {}: {}",
                patientId, hospitalId, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Optional<GroupKnownElsewhereDTO> readKnownElsewhere(UUID patientId, UUID hospitalId) {
        if (bloodGroupRepository.findCurrentWithHospital(patientId, hospitalId).isPresent()) {
            return Optional.empty();
        }
        return sharedGrouping(patientId, hospitalId)
            .filter(group -> label(group.getAboGroup(), group.getRhFactor()) != null)
            .map(group -> new GroupKnownElsewhereDTO(label(group.getAboGroup(), group.getRhFactor()),
                group.getRhFactor() == RhFactor.NEGATIVE, group.getPerformedAt(), group.getHospital().getName()));
    }

    /** The transaction manager, for the read above; absent in a test that builds this by hand. */
    private ObjectProvider<org.springframework.transaction.PlatformTransactionManager> transactionManager;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTransactionManager(
            ObjectProvider<org.springframework.transaction.PlatformTransactionManager> transactionManager) {
        this.transactionManager = transactionManager;
    }

    private ObjectProvider<com.example.hms.service.recordaccess.RecordAccessPolicy> recordAccessPolicy;
    private ObjectProvider<com.example.hms.service.recordaccess.CrossHospitalReachRecorder> reachRecorder;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecordAccessPolicy(
            ObjectProvider<com.example.hms.service.recordaccess.RecordAccessPolicy> recordAccessPolicy) {
        this.recordAccessPolicy = recordAccessPolicy;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReachRecorder(
            ObjectProvider<com.example.hms.service.recordaccess.CrossHospitalReachRecorder> reachRecorder) {
        this.reachRecorder = reachRecorder;
    }

    private void withExposure(BloodGroupStatusDTO status, UUID patientId, UUID hospitalId) {
        OPositiveReleaseAuthorityService exposures = positiveAuthority == null ? null : positiveAuthority.getIfAvailable();
        if (exposures == null) {
            return;
        }
        OPositiveReleaseAuthorityService.RhdExposure exposure = exposures.exposureShownAt(patientId, hospitalId);
        status.setRhdPositiveExposed(exposure != null);
        status.setRhdPositiveExposedAt(exposure == null ? null : exposure.issuedAt());
        status.setRhdPositiveExposureConfirmed(exposure == null ? null : exposure.confirmed());
    }

    /**
     * The patient's OWN record (patient portal), which belongs to no single hospital: the newest current grouping
     * of any hospital that grouped them. It is their own result.
     */
    public BloodGroupStatusDTO ofOwnRecord(Patient patient) {
        if (patient == null) {
            return null;
        }
        PatientBloodGroup newest = patient.getId() == null ? null
            : bloodGroupRepository.findCurrentAtEveryHospital(patient.getId()).stream().findFirst().orElse(null);
        return build(patient.getBloodType(), newest);
    }

    /**
     * QA D3901 (Rex P2): the group as a proxy (a delegate of the patient) reads it: the value only, declared and
     * confirmed and whether they differ. Where and when the laboratory grouped the patient is activity at a
     * hospital, which the proxy sensitivity filter does not open, and the antibody is clinical detail: both dropped.
     */
    public static BloodGroupStatusDTO forProxy(BloodGroupStatusDTO status) {
        if (status == null) {
            return null;
        }
        return BloodGroupStatusDTO.builder()
            .declared(status.getDeclared())
            .confirmed(status.getConfirmed())
            .discrepancy(status.isDiscrepancy())
            .build();
    }

    /** The declared group alone: the shape of a response built where no grouping can be looked up. */
    public static BloodGroupStatusDTO declaredOnly(String declared) {
        return build(declared, null);
    }

    private static BloodGroupStatusDTO build(String declaredRaw, PatientBloodGroup current) {
        String declared = normalise(declaredRaw);
        String confirmed = current == null ? null : label(current.getAboGroup(), current.getRhFactor());
        Hospital lab = current == null ? null : current.getHospital();
        return BloodGroupStatusDTO.builder()
            .declared(declared)
            .confirmed(confirmed)
            .confirmedAt(current == null ? null : current.getPerformedAt())
            .confirmedHospitalName(lab == null ? null : lab.getName())
            .discrepancy(declared != null && confirmed != null && !declared.equals(confirmed))
            .build();
    }

    /** « B+ », « O- »: the chart's notation, so a declared and a confirmed group compare as text. */
    public static String label(AboGroup abo, RhFactor rh) {
        if (abo == null || rh == null) {
            return null;
        }
        return abo.name() + (rh == RhFactor.POSITIVE ? "+" : "-");
    }

    private static String normalise(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }
}
