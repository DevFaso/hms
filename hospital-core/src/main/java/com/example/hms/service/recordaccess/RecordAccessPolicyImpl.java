package com.example.hms.service.recordaccess;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.RecordAccessDenialReason;
import com.example.hms.enums.RecordAccessPosture;
import com.example.hms.enums.TenantIsolationMode;
import com.example.hms.enums.TreatmentRelationshipKind;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RecordAccessPolicyImpl implements RecordAccessPolicy {

    private static final String CACHE_PREFIX = RecordAccessPolicyImpl.class.getName() + ":";

    private final HospitalRepository hospitalRepository;
    private final PatientRecordSharingOptOutRepository optOutRepository;
    private final StaffRepository staffRepository;
    private final TreatmentRelationshipResolver resolver;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final BreakGlassGate breakGlassGate;
    private final PatientRepository patientRepository;
    private final EncounterRepository encounterRepository;
    private final SensitivityClassifier sensitivityClassifier;

    public RecordAccessPolicyImpl(HospitalRepository hospitalRepository,
                                  PatientRecordSharingOptOutRepository optOutRepository,
                                  StaffRepository staffRepository,
                                  TreatmentRelationshipResolver resolver,
                                  PatientHospitalRegistrationRepository registrationRepository,
                                  BreakGlassGate breakGlassGate,
                                  PatientRepository patientRepository,
                                  EncounterRepository encounterRepository,
                                  SensitivityClassifier sensitivityClassifier) {
        this.hospitalRepository = hospitalRepository;
        this.optOutRepository = optOutRepository;
        this.staffRepository = staffRepository;
        this.resolver = resolver;
        this.registrationRepository = registrationRepository;
        this.breakGlassGate = breakGlassGate;
        this.patientRepository = patientRepository;
        this.encounterRepository = encounterRepository;
        this.sensitivityClassifier = sensitivityClassifier;
    }

    @Override
    @Transactional(readOnly = true)
    public RecordAccessDecision decide(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        return cachedDecision(actorUserId, patientId, actingHospitalId);
    }

    /**
     * The cached decision, reachable without going back through the proxy.
     * {@link #readableHospitalIds} needs the same answer, and calling
     * {@code decide} from it would be a {@code @Transactional} self-invocation
     * (Sonar S2229): the inner annotation never applies, because Spring's proxy
     * is invocation-time.
     */
    private RecordAccessDecision cachedDecision(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        String key = CACHE_PREFIX + actorUserId + ":" + patientId + ":" + actingHospitalId;
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            Object cached = attrs.getAttribute(key, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof RecordAccessDecision d) {
                return d;
            }
        }
        RecordAccessDecision decision = evaluate(actorUserId, patientId, actingHospitalId);
        if (attrs != null) {
            attrs.setAttribute(key, decision, RequestAttributes.SCOPE_REQUEST);
        }
        return decision;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> readableHospitalIds(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        return readableFor(actorUserId, patientId, actingHospitalId);
    }

    /** {@link #readableHospitalIds}, reachable without going back through the proxy (see {@link #cachedDecision}). */
    private Set<UUID> readableFor(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        Set<UUID> readable = new LinkedHashSet<>();
        // A provider facility reads no chart rows at all, not even its own
        // id's (provider plan section 3.3, AC-9): the same PROVIDER_FACILITY
        // gate as decide, so the readable set is empty.
        if (actingHospitalId != null && actsAtProvider(actorUserId, actingHospitalId)) {
            return readable;
        }
        if (actingHospitalId != null) {
            // The acting hospital is always readable — that does not depend
            // on the posture or a treatment relationship. E9 #58 removed the
            // feature flag that used to stop here: the widening is the model
            // now (decision D1), not an experiment.
            readable.add(actingHospitalId);
        }
        if (patientId == null || actingHospitalId == null) {
            return readable;
        }
        if (!cachedDecision(actorUserId, patientId, actingHospitalId).permitted()) {
            return readable;
        }
        for (PatientHospitalRegistration registration : registrationRepository.findByPatientId(patientId)) {
            Hospital source = registration.getHospital();
            if (disclosesOnTreatmentPresumption(source)) {
                readable.add(source.getId());
            }
        }
        return readable;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> readableHospitalIdsByPatient(UUID actorUserId, Map<UUID, Set<UUID>> registeredAt,
                                                             UUID actingHospitalId) {
        Map<UUID, Set<UUID>> readable = new LinkedHashMap<>();
        if (registeredAt.isEmpty()) {
            return readable;
        }
        // The gates that do not depend on the patient, asked once. With one of them shut every patient gets
        // the answer readableHospitalIds gives them: nothing at a provider facility or with no hospital,
        // the acting hospital alone otherwise.
        if (actingHospitalId == null || actsAtProvider(actorUserId, actingHospitalId)) {
            registeredAt.keySet().forEach(patientId -> readable.put(patientId, new LinkedHashSet<>()));
            return readable;
        }
        if (!presumesTreatment(actingHospitalId) || !isActiveStaffAt(actorUserId, actingHospitalId)) {
            registeredAt.keySet().forEach(patientId -> readable.put(patientId, actingAlone(actingHospitalId)));
            return readable;
        }
        // The patients the short path does not decide: an opt-out and a restricted chart each turn on a
        // break-the-glass session of the actor, patient by patient.
        Set<UUID> decidedAlone = new HashSet<>(optOutRepository.findOptedOutPatientIdsRegisteredAt(actingHospitalId));
        decidedAlone.addAll(registrationRepository.findChartRestrictedPatientIdsRegisteredAt(actingHospitalId));
        Set<UUID> disclosing = new HashSet<>();
        for (Hospital source : registrationRepository.findHospitalsOfPatientsRegisteredAt(actingHospitalId)) {
            if (disclosesOnTreatmentPresumption(source)) {
                disclosing.add(source.getId());
            }
        }
        registeredAt.forEach((patientId, hospitalIds) -> {
            if (!hospitalIds.contains(actingHospitalId) || decidedAlone.contains(patientId)) {
                readable.put(patientId, readableFor(actorUserId, patientId, actingHospitalId));
                return;
            }
            // Registered here, no opt-out, no restriction, the actor on this hospital's staff: the
            // registration is the treatment relationship, as evaluate has it.
            Set<UUID> ofPatient = actingAlone(actingHospitalId);
            hospitalIds.stream().filter(disclosing::contains).forEach(ofPatient::add);
            readable.put(patientId, ofPatient);
        });
        return readable;
    }

    private static Set<UUID> actingAlone(UUID actingHospitalId) {
        Set<UUID> alone = new LinkedHashSet<>();
        alone.add(actingHospitalId);
        return alone;
    }

    /** The hospital-level gates of {@link #evaluate}: a hospital that reads across on the treatment presumption. */
    private boolean presumesTreatment(UUID hospitalId) {
        return hospitalRepository.findById(hospitalId)
            .filter(h -> !h.isProvider() && h.getIsolationMode() != TenantIsolationMode.SCHEMA)
            .map(h -> h.getRecordAccessPosture() == null
                || h.getRecordAccessPosture() == RecordAccessPosture.TREATMENT_PRESUMED)
            .orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean foreignRowsWithheld(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        if (patientId == null || actingHospitalId == null
            || !optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patientId)) {
            return false;
        }
        return !cachedDecision(actorUserId, patientId, actingHospitalId).permitted();
    }

    /** The cache holder of {@link #withheldVisits}, so an empty answer is cached as firmly as a full one. */
    private record WithheldVisits(List<Encounter> visits) {
    }

    @Override
    @Transactional(readOnly = true)
    public List<Encounter> withheldVisits(UUID actorUserId, UUID patientId, UUID actingHospitalId) {
        if (patientId == null || actingHospitalId == null) {
            return List.of();
        }
        String key = CACHE_PREFIX + "withheldVisits:" + actorUserId + ":" + patientId + ":" + actingHospitalId;
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null
                && attrs.getAttribute(key, RequestAttributes.SCOPE_REQUEST) instanceof WithheldVisits(List<Encounter> cached)) {
            return cached;
        }
        boolean unlocked = breakGlassGate.isUnlocked(actorUserId, patientId, actingHospitalId);
        // The rule itself stays where it is written: the classifier names the
        // category, CrossHospitalRows says whether a row of it may surface.
        List<Encounter> withheld = unlocked ? List.of()
            : encounterRepository.findRecordedElsewhere(patientId, actingHospitalId).stream()
                .filter(visit -> !CrossHospitalRows.maySurface(visit.getHospital(), actingHospitalId,
                    sensitivityClassifier.effectiveCategory(visit), false))
                .toList();
        if (attrs != null) {
            attrs.setAttribute(key, new WithheldVisits(withheld), RequestAttributes.SCOPE_REQUEST);
        }
        return withheld;
    }

    /**
     * The acting facility passed in is a pharmacy or a laboratory. The
     * facility decides, never the ambient confinement: a provider user who is
     * also a patient, reading at a clinical acting hospital, is not acting at
     * a provider. The type is read from the actor's own live context when it
     * carries that facility (no query); any other facility (a context built by
     * hand, another actor's context, a super-admin or an unconfined caller
     * naming another facility, no request context) is looked up.
     */
    private boolean actsAtProvider(UUID actorUserId, UUID actingHospitalId) {
        FacilityType known = HospitalContextHolder.getContext()
            .filter(context -> actorUserId != null && actorUserId.equals(context.getPrincipalUserId()))
            .map(context -> context.getHospitalFacilityTypes().get(actingHospitalId))
            .orElse(null);
        if (known != null) {
            return known.isProvider();
        }
        return hospitalRepository.findById(actingHospitalId).map(Hospital::isProvider).orElse(false);
    }

    /**
     * Whether this hospital lets its own records be read on the treatment
     * presumption. A {@code SCHEMA}-isolated tenant never does, by
     * construction; {@code EXPLICIT_CONSENT} keeps its records behind consent
     * even when the reader's hospital presumes treatment.
     */
    private static boolean disclosesOnTreatmentPresumption(Hospital source) {
        if (source == null || source.getId() == null || source.isProvider()
            || source.getIsolationMode() == TenantIsolationMode.SCHEMA) {
            // A provider facility keeps no chart (AC-9): a registration there
            // (legacy, or planted) adds nothing to the readable set.
            return false;
        }
        RecordAccessPosture posture = source.getRecordAccessPosture();
        return posture == null || posture == RecordAccessPosture.TREATMENT_PRESUMED;
    }

    private RecordAccessDecision evaluate(UUID actorUserId, UUID patientId, UUID hospitalId) {
        if (hospitalId == null || patientId == null) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.HOSPITAL_UNKNOWN, null);
        }
        Optional<Hospital> hospital = hospitalRepository.findById(hospitalId);
        if (hospital.isEmpty()) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.HOSPITAL_UNKNOWN, null);
        }
        Hospital h = hospital.get();
        // A provider facility (pharmacy, laboratory) never reads a chart here:
        // first, before the posture, the opt-out, the staff row, a
        // registration (even one planted by SQL), the carriers and
        // break-the-glass (provider plan §3.3, AC-9). Its work reaches
        // patient data only through the order-bound grant (P2).
        if (h.isProvider()) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.PROVIDER_FACILITY, null);
        }
        RecordAccessPosture posture = h.getRecordAccessPosture() != null
            ? h.getRecordAccessPosture() : RecordAccessPosture.TREATMENT_PRESUMED;

        // A SCHEMA tenant's clinical tables live in their own schema: there is
        // nothing to read across, and the decision record says there must not be.
        if (h.getIsolationMode() == TenantIsolationMode.SCHEMA) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.SCHEMA_ISOLATED_TENANT, posture);
        }
        if (posture != RecordAccessPosture.TREATMENT_PRESUMED) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.HOSPITAL_REQUIRES_CONSENT, posture);
        }
        // Opt-out is checked before the relationship on purpose: a patient who
        // has withdrawn from sharing gets the same answer whether or not they
        // are on this hospital's schedule, so the refusal itself discloses
        // nothing about their movements.
        boolean optedOut = optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patientId);
        if (optedOut && !isActiveStaffAt(actorUserId, hospitalId)) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.PATIENT_OPTED_OUT, posture);
        }
        if (optedOut) {
            // QA D410: the patient portal promises that after an opt-out "an
            // emergency access stays possible, recorded, and shown to you". A
            // live break-the-glass session the actor declared for this patient
            // here is that emergency access: it overrides the opt-out, every
            // read under it is a BREAK_GLASS disclosure, and the declaration
            // notified the patient (BreakGlassPatientNotifier). Without one the
            // opt-out answer is unchanged.
            return breakGlassGate.liveSession(actorUserId, patientId, hospitalId)
                .map(s -> new TreatmentRelationship(TreatmentRelationshipKind.BREAK_GLASS, s.getId(),
                    hospitalId, patientId, s.getStartedAt(), s.getExpiresAt(), true))
                .map(rel -> RecordAccessDecision.permitted(patientId, hospitalId, actorUserId, rel, posture))
                .orElseGet(() -> RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                    RecordAccessDenialReason.PATIENT_OPTED_OUT, posture));
        }
        boolean staffHere = isActiveStaffAt(actorUserId, hospitalId);
        if (!staffHere) {
            return RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.NOT_STAFF_AT_HOSPITAL, posture);
        }
        // E9 #58 (D1) — registration at the acting hospital IS the treatment
        // relationship. Reception creates it on arrival, every write already
        // requires it, and it is a deliberate act by a person at a desk. The
        // resolver's carriers (admission, encounter, appointment window, panel,
        // open order) remain the second signal for a patient who is scheduled
        // or admitted here but not yet linked by the desk.
        Optional<PatientHospitalRegistration> registered =
            registrationRepository.findByPatientIdAndHospitalId(patientId, hospitalId);
        if (registered.isPresent()) {
            PatientHospitalRegistration r = registered.get();
            TreatmentRelationship byRegistration = new TreatmentRelationship(
                TreatmentRelationshipKind.REGISTRATION, r.getId(), hospitalId, patientId,
                r.getRegistrationDate() != null ? r.getRegistrationDate().atStartOfDay() : null,
                null, false);
            return unlessRestricted(actorUserId, patientId, hospitalId, byRegistration, posture);
        }
        Optional<TreatmentRelationship> carried = resolver.resolve(patientId, hospitalId, actorUserId);
        if (carried.isPresent()) {
            return unlessRestricted(actorUserId, patientId, hospitalId, carried.get(), posture);
        }
        // E9 #62 (decision D2, Tier B) — no registration and no carrier: a live
        // break-the-glass session the actor declared for this patient at this
        // hospital stands in for the relationship. Opt-out and the staff gate
        // above still hold; the session is time-boxed, audited on declaration,
        // and every disclosure row it enables carries its id.
        return breakGlassGate.liveSession(actorUserId, patientId, hospitalId)
            .map(s -> new TreatmentRelationship(TreatmentRelationshipKind.BREAK_GLASS, s.getId(),
                hospitalId, patientId, s.getStartedAt(), s.getExpiresAt(), true))
            .map(rel -> RecordAccessDecision.permitted(patientId, hospitalId, actorUserId, rel, posture))
            .orElseGet(() -> RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.NO_TREATMENT_RELATIONSHIP, posture));
    }

    private boolean isActiveStaffAt(UUID actorUserId, UUID hospitalId) {
        return actorUserId != null
            && staffRepository.findByUserIdAndHospitalId(actorUserId, hospitalId)
                .map(s -> s.isActive())
                .orElse(false);
    }

    /**
     * E8 #54 — a restricted chart needs a live break-the-glass session even
     * from staff who hold a treatment relationship. The flag is read only once
     * a relationship exists, so the refusal discloses nothing to a stranger;
     * under a session the relationship becomes BREAK_GLASS and the read is
     * audited as such.
     */
    private RecordAccessDecision unlessRestricted(UUID actorUserId, UUID patientId, UUID hospitalId,
                                                  TreatmentRelationship relationship, RecordAccessPosture posture) {
        boolean restricted = patientRepository.findByIdUnscoped(patientId)
            .map(Patient::isChartRestricted)
            .orElse(false);
        if (!restricted) {
            return RecordAccessDecision.permitted(patientId, hospitalId, actorUserId, relationship, posture);
        }
        return breakGlassGate.liveSession(actorUserId, patientId, hospitalId)
            .map(s -> new TreatmentRelationship(TreatmentRelationshipKind.BREAK_GLASS, s.getId(),
                hospitalId, patientId, s.getStartedAt(), s.getExpiresAt(), true))
            .map(rel -> RecordAccessDecision.permitted(patientId, hospitalId, actorUserId, rel, posture))
            .orElseGet(() -> RecordAccessDecision.refused(patientId, hospitalId, actorUserId,
                RecordAccessDenialReason.CHART_RESTRICTED, posture));
    }
}
