package com.example.hms.service.impl;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.utility.ElapsedTime;
import com.example.hms.enums.DeliveryMode;
import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.enums.LaborOutcome;
import com.example.hms.enums.LaborStatus;
import com.example.hms.enums.LiquorColour;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LaborMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.MaternalHistory;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.payload.dto.clinical.labor.DeliveryRecordRequestDTO;
import com.example.hms.payload.dto.clinical.labor.DeliveryRecordResponseDTO;
import com.example.hms.payload.dto.clinical.labor.LaborEpisodeRequestDTO;
import com.example.hms.payload.dto.clinical.labor.LaborEpisodeResponseDTO;
import com.example.hms.payload.dto.clinical.labor.PartographEntryRequestDTO;
import com.example.hms.payload.dto.clinical.labor.PartographEntryResponseDTO;
import com.example.hms.repository.DeliveryRecordRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LaborEpisodeRepository;
import com.example.hms.repository.LaborPartographEntryRepository;
import com.example.hms.repository.MaternalHistoryRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.LaborService;
import com.example.hms.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.security.context.HospitalContextHolder;
import org.springframework.context.MessageSource;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.GestationalDating;
import com.example.hms.utility.ObstetricEligibility;

/**
 * Labor & Delivery (P1 #6, roadmap row 41). Follows the OB house pattern of
 * {@code PostpartumCareServiceImpl}: explicit resolvers, threshold constants,
 * alerts computed by small evaluators onto the entity's embedded alert list,
 * URGENT alerts dispatched best-effort so a notification failure never rolls
 * back the clinical write.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
@ProvisionalRule(ClinicalRuleSetKey.LABOUR_TRANSFER)
public class LaborServiceImpl implements LaborService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_HOSPITAL_ID = "hospitalId";


    /** QA D714: tolerated clock skew between the charting device and the server. */
    static final long PARTOGRAPH_FUTURE_SKEW_MINUTES = 10;

    /** Null-check message for the required patient identifier. */
    private static final String PATIENT_ID_REQUIRED = "patientId is required";

    /* ── Clinical thresholds ─────────────────────────────────────────── */

    static final int FHR_BRADYCARDIA_BPM = com.example.hms.service.maternity.LaborAlertArgs.FHR_BRADYCARDIA_BPM;
    private static final String CERVICAL_DILATION_FIELD = "cervicalDilationCm";
    private static final String FETAL_HEART_RATE_FIELD = "fetalHeartRateBpm";
    /** What a blood-pressure alert was triggered by (a stored value: the reader maps it to the two pressures). */
    private static final String BLOOD_PRESSURE_FIELD = "bloodPressure";
    static final int FHR_TACHYCARDIA_BPM = com.example.hms.service.maternity.LaborAlertArgs.FHR_TACHYCARDIA_BPM;
    static final int ACTIVE_PHASE_DILATION_CM = com.example.hms.service.maternity.LaborAlertArgs.ACTIVE_PHASE_DILATION_CM;
    static final double ACTION_LINE_LAG_HOURS = 4.0;
    /** The obstetric severe range is the shared rule's (r54): one place holds it. */
    static final int SEVERE_HTN_SYSTOLIC = com.example.hms.service.vitals.SevereHypertension.OBSTETRIC_SYSTOLIC;
    static final int SEVERE_HTN_DIASTOLIC = com.example.hms.service.vitals.SevereHypertension.OBSTETRIC_DIASTOLIC;
    static final int PPH_BLOOD_LOSS_ML = 500;
    static final int APGAR_LOW = 7;
    static final int APGAR_CRITICAL = 4;
    static final int TERM_WEEKS = 40;
    static final int PRETERM_WEEKS = 37;
    /**
     * QA D516: a birth reaches billing as a draft charge. The charge is
     * posted after the delivery commits, in its own transaction, so a failure
     * to post it (logged, ids only) can never mark the delivery's transaction
     * rollback-only and undo the clinical record.
     */
    private void chargeDelivery(DeliveryRecord saved, UUID recorderUserId) {
        if (deliveryChargeService == null) {
            return;
        }
        // QA R97-38: the episode's stay is read here, inside the delivery's transaction; the charge is
        // posted after the commit, where the episode can no longer be loaded.
        UUID stayAdmissionId = saved.getEpisode() != null ? saved.getEpisode().getAdmissionId() : null;
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        postDeliveryCharge(saved, recorderUserId, stayAdmissionId);
                    }
                });
        } else {
            postDeliveryCharge(saved, recorderUserId, stayAdmissionId);
        }
    }

    private void postDeliveryCharge(DeliveryRecord saved, UUID recorderUserId, UUID stayAdmissionId) {
        try {
            deliveryChargeService.chargeDelivery(saved, recorderUserId, stayAdmissionId);
        } catch (RuntimeException ex) {
            log.warn("Delivery charge not posted for delivery {}: {}", saved.getId(), ex.getClass().getSimpleName());
        }
    }

    static final int VERY_PRETERM_WEEKS = 32;
    /** QA D796: the gestational age an unbooked labour may be opened at (the delivery record's own bounds). */
    static final int MIN_LABOUR_GESTATIONAL_WEEKS = 20;
    static final int MAX_LABOUR_GESTATIONAL_WEEKS = 45;

    /**
     * QA D797: approximate median birth weight in grams for each completed
     * week of gestation from {@value #FIRST_WEIGHT_WEEK} to 42 weeks (index 0 =
     * {@value #FIRST_WEIGHT_WEEK} weeks), rounded, from the usual preterm and
     * term growth curves. It only feeds a plausibility check with deliberately
     * wide bounds ({@link #IMPLAUSIBLY_LIGHT_FACTOR} to
     * {@link #IMPLAUSIBLY_HEAVY_FACTOR} times the median): a weight outside
     * them is far more likely a charting error (the weight, or the dating) than
     * a real baby, so the record is kept and a CAUTION asks to check it. It is
     * not a growth classification (small or large for gestational age).
     */
    private static final int[] MEDIAN_BIRTH_WEIGHT_GRAMS = {
        500, 580, 650, 760, 880, 1000, 1150, 1300, 1450, 1650, 1850,
        2100, 2350, 2600, 2850, 3050, 3250, 3400, 3500, 3600, 3650};
    static final int FIRST_WEIGHT_WEEK = 22;
    static final double IMPLAUSIBLY_HEAVY_FACTOR = 1.6;
    static final double IMPLAUSIBLY_LIGHT_FACTOR = 0.45;
    /**
     * QA D214: a new labour this soon after a recorded birth cannot be a new
     * pregnancy reaching labour (20 weeks is the floor of a birth). It is a
     * charting error unless the clinician states why (e.g. a retained twin).
     */
    static final int MIN_DAYS_BETWEEN_DELIVERIES =
        com.example.hms.validation.RecentDeliveryOverrideGivenValidator.MIN_DAYS_BETWEEN_DELIVERIES;

    private final LaborEpisodeRepository episodeRepository;
    private final LaborPartographEntryRepository entryRepository;
    private final DeliveryRecordRepository deliveryRecordRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final HospitalRepository hospitalRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final MaternalHistoryRepository maternalHistoryRepository;
    private final StaffRepository staffRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final LaborMapper laborMapper;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final MessageSource messageSource;
    private final com.example.hms.repository.PostpartumCarePlanRepository postpartumCarePlanRepository;
    private final com.example.hms.service.DeliveryChargeService deliveryChargeService;
    /** QA D605: URGENT alerts reach the on-call team and escalate until acknowledged. */
    private final com.example.hms.service.maternity.ObstetricAlertEscalationService obstetricAlertEscalation;
    private final com.example.hms.mapper.MaternalHistoryMapper maternalHistoryMapper;
    /** QA D1631: a start refused because she is in labour at another hospital is audited. */
    private final com.example.hms.service.AuditEventLogService auditEventLogService;
    /** Labour transfer (2026-11-12): only those who may admit a labour at a hospital move one there or from there. */
    private final com.example.hms.utility.RoleValidator roleValidator;
    private final jakarta.persistence.EntityManager entityManager;
    /** QA D1592: every live-born baby of a recorded delivery is registered as its own patient. */
    private final com.example.hms.service.maternity.NewbornRegistrationService newbornRegistration;
    /** QA D1714: every stillborn baby of a recorded delivery creates a fetal-death event (no patient account). */
    private final com.example.hms.service.maternity.FetalDeathEventService fetalDeathEvents;
    /** Provisional (2026-11-14): no Apgar or preterm alert is raised or chased for a confirmed stillborn baby. */
    private final com.example.hms.service.maternity.StillbornNeonatalAlerts stillbornNeonatalAlerts;
    /** QA D2580 (r65): the readings recorded here are charted where the chart reads. */
    private final com.example.hms.service.vitals.MaternityVitalCharting maternityVitalCharting;

    /* ═══════════════════════ Episodes ═══════════════════════ */

    @Override
    public LaborEpisodeResponseDTO startEpisode(UUID patientId, UUID recorderUserId, LaborEpisodeRequestDTO request) {
        Objects.requireNonNull(patientId, PATIENT_ID_REQUIRED);
        if (request == null) {
            throw new BusinessException("maternity.labor.payloadRequired");
        }
        // QA D295: an episode with no onset time has no partograph clock.
        if (request.getLaborOnsetAt() == null) {
            throw new com.example.hms.exception.FieldBusinessException("laborOnsetAt", "maternity.labor.onset.required");
        }
        if (request.getLaborOnsetAt().isAfter(LocalDateTime.now(java.time.ZoneId.systemDefault()).plusMinutes(5))) {
            throw new com.example.hms.exception.FieldBusinessException("laborOnsetAt", "maternity.labor.onset.future");
        }
        // QA D809: the typed counts are checked before an unbooked labour
        // opens a pregnancy record from them.
        com.example.hms.utility.ObstetricCounts.requireConsistent(request.getGravida(), request.getPara(), null, "");
        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
        ObstetricEligibility.requireObstetricEligible(patient);
        PatientHospitalRegistration registration = resolveRegistration(request.getRegistrationId());
        Hospital hospital = resolveHospital(registration, request.getHospitalId());
        // QA D401: the record is written at the caller's acting hospital (the
        // body's hospital id is a claim), for a patient registered there.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, "hospital.notFound", hospital.getId());
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());

        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // Serialize starts across all hospitals, including when no episode exists yet.
        // Access was checked above; retain the patient lock until this transaction commits.
        lockPatientForLabour(patientId);
        if (episodeRepository.existsByPatient_IdAndHospital_IdAndStatus(patientId, hospital.getId(), LaborStatus.ACTIVE)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.labor.alreadyActive");
        }
        refuseWhenActiveElsewhere(patientId, hospital.getId(), recorderUserId);

        String riskNotes = resolveRecentDeliveryOverride(patientId, request);

        Staff admittedBy = resolveStaffOrCaller(request.getAdmittedByStaffId(), hospital, recorderUserId);
        User documentedBy = resolveUser(recorderUserId);
        java.util.Optional<MaternalHistory> latest = latestReadablePregnancy(patientId, hospital.getId(), recorderUserId);
        MaternalHistory history = currentPregnancy(patientId, latest, request)
            .orElseGet(() -> openPregnancyForUnbookedLabour(patient, hospital, admittedBy, request, latest.orElse(null)));
        // The previous record was read (linked, or carried into the new one):
        // when another hospital owns it, that is a cross-hospital reach.
        latest.ifPresent(source -> reachRecorder.recordReach(patientId, hospital.getId(), recorderUserId, null,
            CrossHospitalReachRecorder.reachOf(
                java.util.Collections.singletonList(CrossHospitalReachRecorder.hospitalIdOf(source.getHospital())),
                hospital.getId()),
            "Cross-hospital maternal history read on the treatment relationship to open a labour episode"));

        Integer gravida = request.getGravida();
        if (gravida == null && history != null) {
            gravida = history.getGravida();
        }
        Integer para = request.getPara();
        if (para == null && history != null) {
            para = history.getPara();
        }
        // QA D809: the admission's own counts may not describe an impossible
        // history (G1 P3), whether both were typed or one completes the
        // other from her record. Counts snapshotted unchanged from an earlier
        // record do not block the admission of a woman in labour.
        if (request.getGravida() != null || request.getPara() != null) {
            com.example.hms.utility.ObstetricCounts.requireConsistent(gravida, para, null, "");
        }

        LaborEpisode episode = LaborEpisode.builder()
            .patient(patient)
            .hospital(hospital)
            .registration(registration)
            .maternalHistory(history)
            .admittedByStaff(admittedBy)
            .documentedBy(documentedBy)
            .laborOnsetAt(request.getLaborOnsetAt())
            .admittedAt(request.getAdmittedAt() != null ? request.getAdmittedAt() : LocalDateTime.now())
            .membraneStatus(request.getMembraneStatus())
            .membraneRuptureAt(request.getMembraneRuptureAt())
            .gestationalAgeWeeks(resolveGestationalAgeWeeks(request.getGestationalAgeWeeks(), history))
            .gravida(gravida)
            .para(para)
            .riskNotes(riskNotes)
            .build();

        // QA R97-38: the stay she is in now, when it is her one open labour admission here.
        if (labourStayLink != null) {
            labourStayLink.openLabourStayOf(patient.getId(), hospital.getId()).ifPresent(episode::setAdmissionId);
        }
        LaborEpisode saved = episodeRepository.save(episode);
        screenMinorLabour(saved, recorderUserId);
        return withSafeguardingMark(laborMapper.toEpisodeResponse(saved, 0, false), saved);
    }

    /**
     * QA D1631: one woman, one labour. A second ACTIVE episode was opened at
     * hospital A while her labour at B was still active, and each hospital
     * then charted a labour the other could not close. The start is refused,
     * naming the hospital where she is in labour, and the refusal is audited
     * (its own transaction: the refusal rolls this one back).
     *
     * <p>Conservative and provisional: A can still admit her for other care,
     * and taking over B's labour (a transfer) is a decision for the clinical
     * owners, not built here.
     */
    private void refuseWhenActiveElsewhere(UUID patientId, UUID actingHospitalId, UUID recorderUserId) {
        java.util.Optional<LaborEpisode> elsewhere =
            episodeRepository.findFirstByPatient_IdAndStatusOrderByAdmittedAtDesc(patientId, LaborStatus.ACTIVE);
        if (elsewhere.isEmpty() || elsewhere.get().getHospital() == null
            || actingHospitalId.equals(elsewhere.get().getHospital().getId())) {
            return;
        }
        Hospital other = elsewhere.get().getHospital();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(recorderUserId, patientId, actingHospitalId);
        boolean mayDiscloseSource = readable != null && readable.contains(other.getId());
        try {
            auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                .eventType(com.example.hms.enums.AuditEventType.LABOR_EPISODE_START_REFUSED)
                .status(com.example.hms.enums.AuditStatus.FAILURE)
                .entityType("LABOR")
                .resourceId(mayDiscloseSource ? elsewhere.get().getId().toString() : null)
                .patientId(patientId)
                .userId(recorderUserId)
                .hospitalId(actingHospitalId)
                .eventDescription(mayDiscloseSource
                    ? "Labour episode start refused: an active labour episode is open at another hospital"
                    : "Labour episode start refused: care coordination required")
                .details(mayDiscloseSource
                    ? java.util.Map.of("activeEpisodeHospitalId", other.getId().toString()) : java.util.Map.of())
                .build());
        } catch (RuntimeException auditFailure) {
            log.warn("[LABOR] Could not audit a refused labour start: {}", auditFailure.getMessage());
        }
        if (!mayDiscloseSource) {
            // The global safety invariant still applies after opt-out or source
            // isolation, but its refusal must not disclose the protected source.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID,
                "maternity.labor.coordinationRequired");
        }
        reachRecorder.recordReach(patientId, actingHospitalId, recorderUserId, null,
            CrossHospitalReachRecorder.reachOf(java.util.List.of(other.getId()), actingHospitalId),
            "Cross-hospital active labour disclosed when refusing a second labour episode");
        // Labour transfer (2026-11-12): whoever may admit a labour here is
        // offered the no-handover path; anyone else gets the plain refusal.
        String refusal = mayAdmitLabourAt(recorderUserId, actingHospitalId)
            ? "maternity.labor.alreadyActiveElsewhereArrivalOffered" : "maternity.labor.alreadyActiveElsewhere";
        throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID,
            refusal, other.getName() != null ? other.getName() : "—");
    }

    /* ═══════════════════════ Transfer between hospitals ═══════════════════════ */

    /** The reach a hospital's read of the episode handed over to it records. */
    private static final String HANDOVER_READ = "Labour episode handed over by transfer read at the receiving hospital";

    /**
     * B's transfer with a handover (TRANSFERRED_OUT) to this hospital, which
     * holds the episode that continues it. An arrival without handover
     * (LEFT_WITHOUT_HANDOVER) is not a handover: it follows the sharing rule.
     */
    private boolean isHandedOverTo(LaborEpisode source, UUID hospitalId) {
        return source != null && source.getId() != null && hospitalId != null
            && source.getStatus() == LaborStatus.TRANSFERRED_OUT
            && source.getTransferHospital() != null && hospitalId.equals(source.getTransferHospital().getId())
            && episodeRepository.existsByTransferredFrom_IdAndHospital_Id(source.getId(), hospitalId);
    }

    /** Source of the urgent notices a labour transfer raises (no clinical value behind them to re-measure). */
    static final String NOTICE_SOURCE_TRANSFER =
        com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_TRANSFER;
    private static final String FIELD_REASON = "reason";
    private static final String FIELD_DESTINATION = "destinationHospitalId";
    private static final String ENTITY_LABOR = "LABOR";

    /**
     * The serialization point of every labour transition (start, transfer,
     * arrival without handover, delivery) and of every partograph entry: the
     * patient row lock, held until the transaction commits. Each of them
     * refreshes the episode and reads the state it decides on after this call.
     * LaborTransitionLockGuardTest holds every transition to it.
     */
    private void lockPatientForLabour(UUID patientId) {
        patientRepository.lockByIdUnscoped(patientId);
    }

    /** The episode's committed status, read after {@link #lockPatientForLabour}. */
    private LaborStatus committedStatus(LaborEpisode episode) {
        return episodeRepository.findStatusById(episode.getId())
            .orElseThrow(() -> new ResourceNotFoundException("labor.episode.notFound", episode.getId()));
    }

    /**
     * Who may move a labour into or out of a hospital: those who may already
     * admit one there. A doctor, physician or surgeon, or a midwife (#1102's
     * maternity admission), with an active assignment AT that hospital; a role
     * held at another hospital counts for nothing, and a nurse or a
     * super-admin holds no such role.
     */
    private boolean mayAdmitLabourAt(UUID userId, UUID hospitalId) {
        if (userId == null || hospitalId == null || roleValidator == null) {
            return false;
        }
        return roleValidator.isDoctor(userId, hospitalId)
            || roleValidator.isPhysician(userId, hospitalId)
            || roleValidator.isSurgeon(userId, hospitalId)
            || roleValidator.isMidwife(userId, hospitalId);
    }

    /** Refused on the hospital the caller acts at: she holds no role there that may admit a labour. */
    private void requireMayAdmitLabourAt(UUID userId, UUID hospitalId) {
        if (!mayAdmitLabourAt(userId, hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.labor.transfer.notPermitted");
        }
    }

    /** The acting hospital, which the controller sets from the caller's scope. */
    private static UUID requireActingHospital(UUID hospitalId) {
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.labor.hospitalRequiredToRecord");
        }
        return hospitalId;
    }

    private static String requireReason(Object request, String typed) {
        if (request == null) {
            throw new BusinessException("maternity.labor.payloadRequired");
        }
        String reason = typed == null ? "" : typed.trim();
        if (reason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_REASON, "maternity.labor.transfer.reasonRequired");
        }
        return reason;
    }

    /**
     * Labour transfer with a handover (provisional rule, 2026-11-12, pending
     * clinical approval). The episode's own hospital (B) hands an active
     * labour to another hospital (A): B's episode closes as TRANSFERRED_OUT
     * (when, why, where to), A gets a new ACTIVE episode linked to it, which
     * carries B's admission facts and WHO active-phase anchor (so A's alert and
     * action lines keep the original clock). A reads B's partograph through
     * the readable-hospitals rule and records its own entries on its episode.
     *
     * <p>Refused unless the caller may admit a labour at B, A is a clinical
     * hospital where she is registered, and A and B are one organisation or
     * the shared-patient rule lets the caller at B read A for her.
     */
    @Override
    public LaborEpisodeResponseDTO transferEpisode(UUID patientId, UUID episodeId, UUID callerUserId,
                                                   com.example.hms.payload.dto.clinical.labor.LaborTransferRequestDTO request) {
        String reason = requireReason(request, request == null ? null : request.getReason());
        UUID sourceHospitalId = requireActingHospital(request.getHospitalId());
        LaborEpisode source = loadEpisode(patientId, episodeId, sourceHospitalId);
        // QA D401: a write at the acting hospital is for a patient registered there.
        patientRegistrationGuard.requireRegisteredAt(patientId, sourceHospitalId);
        requireMayAdmitLabourAt(callerUserId, sourceHospitalId);
        if (request.getDestinationHospitalId() == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_DESTINATION, "maternity.labor.transfer.destinationRequired");
        }
        if (request.getDestinationHospitalId().equals(sourceHospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_DESTINATION, "maternity.labor.transfer.sameHospital");
        }
        Hospital destination = hospitalRepository.findClinicalById(request.getDestinationHospitalId())
            .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(FIELD_DESTINATION,
                "maternity.labor.transfer.destinationNotFound"));
        // Rex on #1134: the sharing rule is decided BEFORE her registration at the
        // destination is looked at. Another organisation the rule does not open
        // gets one refusal whether she is registered there or not, so the
        // refusal never tells the caller where else she is a patient.
        if (!sameOrganisation(source.getHospital(), destination)) {
            Set<UUID> readable = recordAccessPolicy.readableHospitalIds(callerUserId, patientId, sourceHospitalId);
            if (readable == null || !readable.contains(destination.getId())) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_DESTINATION,
                    "maternity.labor.transfer.notShared");
            }
        }
        PatientHospitalRegistration destinationRegistration = registrationRepository
            .findByPatientIdAndHospitalIdAndActiveTrue(patientId, destination.getId())
            .orElseThrow(() -> new com.example.hms.exception.FieldBusinessException(FIELD_DESTINATION,
                "maternity.labor.transfer.notRegisteredAtDestination"));
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(source.getPatient());

        lockPatientForLabour(patientId);
        entityManager.refresh(source);
        requireStillActiveAndAlone(source);

        User caller = resolveUser(callerUserId);
        LocalDateTime now = LocalDateTime.now();
        close(source, LaborStatus.TRANSFERRED_OUT, now, reason, destination, caller);
        LaborEpisode continued = episodeRepository.save(continuation(source, destination, destinationRegistration,
            null, caller, now));
        screenMinorLabour(continued, callerUserId);

        auditTransfer(com.example.hms.enums.AuditEventType.LABOR_EPISODE_TRANSFERRED_OUT, source, sourceHospitalId,
            callerUserId, "Labour episode transferred to another hospital with a handover", destination.getId());
        auditTransfer(com.example.hms.enums.AuditEventType.LABOR_EPISODE_TRANSFERRED_IN, continued, destination.getId(),
            callerUserId, "Labour episode received from another hospital with a handover", sourceHospitalId);
        raiseTransferNotice(continued, destination.getId(), callerUserId,
            com.example.hms.service.maternity.ObstetricAlertCurrency.TRANSFER_IN,
            messageSource.getMessage("labor.alert.type.TRANSFER_IN", null, NotificationLocales.STAFF),
            "labor.transfer.notice.in", hospitalName(source.getHospital()));
        return withSafeguardingMark(laborMapper.toEpisodeResponse(continued, 0, false), continued);
    }

    /**
     * She arrived at the acting hospital (A) in labour, without a handover
     * from the hospital (B) where an episode is still active (provisional
     * rule, 2026-11-12, pending clinical approval). A's clinician records it
     * with a reason: B's episode closes as LEFT_WITHOUT_HANDOVER, A opens its
     * own episode linked to it, and B's maternity team gets an urgent notice.
     *
     * <p>Refused unless the caller may admit a labour at A, she is registered
     * at A, and B's episode is one the caller may read at A (the shared-patient
     * rule that shows it on A's labour tab; never across organisations
     * otherwise).
     */
    @Override
    public LaborEpisodeResponseDTO recordArrivalWithoutHandover(UUID patientId, UUID sourceEpisodeId, UUID callerUserId,
                                                                com.example.hms.payload.dto.clinical.labor.LaborArrivalRequestDTO request) {
        String reason = requireReason(request, request == null ? null : request.getReason());
        UUID actingHospitalId = requireActingHospital(request.getHospitalId());
        requireMayAdmitLabourAt(callerUserId, actingHospitalId);
        Hospital acting = hospitalRepository.findClinicalById(actingHospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", actingHospitalId));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(acting, "hospital.notFound", actingHospitalId);
        patientRegistrationGuard.requireRegisteredAt(patientId, actingHospitalId);
        LaborEpisode source = loadEpisodeForRead(patientId, sourceEpisodeId, actingHospitalId);
        if (source.getHospital() == null || actingHospitalId.equals(source.getHospital().getId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.labor.arrival.ownEpisode");
        }
        PatientHospitalRegistration registration = registrationRepository
            .findByPatientIdAndHospitalIdAndActiveTrue(patientId, actingHospitalId).orElse(null);
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(source.getPatient());

        lockPatientForLabour(patientId);
        entityManager.refresh(source);
        requireStillActiveAndAlone(source);

        User caller = resolveUser(callerUserId);
        LocalDateTime now = LocalDateTime.now();
        UUID sourceHospitalId = source.getHospital().getId();
        close(source, LaborStatus.LEFT_WITHOUT_HANDOVER, now, reason, acting, caller);
        LaborEpisode continued = episodeRepository.save(continuation(source, acting, registration,
            callerStaffAt(acting, callerUserId), caller, now));
        screenMinorLabour(continued, callerUserId);

        auditTransfer(com.example.hms.enums.AuditEventType.LABOR_EPISODE_LEFT_WITHOUT_HANDOVER, source, sourceHospitalId,
            callerUserId, "Labour episode closed: she arrived at another hospital without a handover", actingHospitalId);
        auditTransfer(com.example.hms.enums.AuditEventType.LABOR_EPISODE_TRANSFERRED_IN, continued, actingHospitalId,
            callerUserId, "Labour episode opened on arrival from another hospital without a handover", sourceHospitalId);
        raiseTransferNotice(source, sourceHospitalId, callerUserId, "LEFT_WITHOUT_HANDOVER",
            messageSource.getMessage("labor.alert.type.LEFT_WITHOUT_HANDOVER", null, NotificationLocales.STAFF),
            "labor.transfer.notice.leftWithoutHandover", hospitalName(acting));
        return withSafeguardingMark(laborMapper.toEpisodeResponse(continued, 0, false), continued);
    }

    /**
     * After the patient lock: the source is still active (a transfer, an
     * arrival or a delivery that committed first wins, and this one is
     * refused), and no other active episode exists for her anywhere, so
     * closing it and opening one leaves exactly one.
     */
    private void requireStillActiveAndAlone(LaborEpisode source) {
        if (committedStatus(source) != LaborStatus.ACTIVE) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.labor.transfer.notActive");
        }
        if (episodeRepository.existsByPatient_IdAndStatusAndIdNot(source.getPatient().getId(), LaborStatus.ACTIVE, source.getId())) {
            // QA D1713 (round 46): the other active episode may be at either hospital, or at one the caller may
            // not see, so the refusal names no hospital ("in this hospital" was wrong for the sending one).
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID,
                "maternity.labor.transfer.otherActive");
        }
    }

    /**
     * Closes the source and writes it at once: Hibernate inserts before it
     * updates, and the database's one-active-labour index (V290) must see the
     * source closed before the continuation is inserted.
     */
    private void close(LaborEpisode source, LaborStatus status, LocalDateTime at, String reason,
                       Hospital takenOverBy, User by) {
        source.setStatus(status);
        source.setTransferredAt(at);
        source.setTransferReason(reason);
        source.setTransferHospital(takenOverBy);
        source.setTransferredBy(by);
        episodeRepository.saveAndFlush(source);
    }

    /** r53: the safeguarding screen of a labour admission (setter-injected: never part of the constructor). */
    private com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding;

    @org.springframework.beans.factory.annotation.Autowired
    void setMinorLabourSafeguarding(com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding) {
        this.minorLabourSafeguarding = minorLabourSafeguarding;
    }

    /**
     * QA R97-38: she is admitted in labour while her active episode at that hospital names no stay: it now
     * names this one. Under the patient lock, like every write of an episode; a link is never replaced.
     */
    @Override
    public void linkActiveEpisodeToStay(UUID patientId, UUID hospitalId, UUID admissionId) {
        if (patientId == null || hospitalId == null || admissionId == null) {
            return;
        }
        lockPatientForLabour(patientId);
        episodeRepository.findFirstByPatient_IdAndHospital_IdAndStatusOrderByAdmittedAtDesc(
                patientId, hospitalId, LaborStatus.ACTIVE)
            .filter(episode -> episode.getAdmissionId() == null)
            .ifPresent(episode -> {
                episode.setAdmissionId(admissionId);
                episodeRepository.save(episode);
            });
    }

    /** QA R97-38: the stay an episode belongs to (setter-injected, like the safeguarding screen). */
    private com.example.hms.service.maternity.LabourStayLink labourStayLink;

    @org.springframework.beans.factory.annotation.Autowired
    void setLabourStayLink(com.example.hms.service.maternity.LabourStayLink labourStayLink) {
        this.labourStayLink = labourStayLink;
    }

    /**
     * r53 (provisional, pending approval): a labour episode opened at a hospital, new or continued there, is a labour
     * admission at that hospital. A minor's opens that hospital's own safeguarding review after the commit; another
     * hospital's review is never carried over or shown. Never blocks the episode.
     */
    private void screenMinorLabour(LaborEpisode episode, UUID actorUserId) {
        if (minorLabourSafeguarding == null || episode == null || episode.getHospital() == null) {
            return;
        }
        minorLabourSafeguarding.onLabourAdmission(episode.getPatient(), episode.getHospital().getId(),
            episode.getAdmittedAt(), com.example.hms.model.safeguarding.SafeguardingReview.SOURCE_LABOR_EPISODE,
            episode.getId(), actorUserId);
    }

    /** QA r81 D4113: a minor in labour carries the vigilance mark on her labour card. */
    private LaborEpisodeResponseDTO withSafeguardingMark(LaborEpisodeResponseDTO dto, LaborEpisode episode) {
        if (dto != null && minorLabourSafeguarding != null && episode != null) {
            dto.setMinorSafeguardingUnderYears(
                minorLabourSafeguarding.coveredThresholdYears(episode.getPatient(), episode.getAdmittedAt()));
        }
        return dto;
    }

    /** The receiving hospital's episode: the source's admission facts, active, linked to it. */
    private static LaborEpisode continuation(LaborEpisode source, Hospital hospital, PatientHospitalRegistration registration,
                                             Staff admittedBy, User documentedBy, LocalDateTime admittedAt) {
        return LaborEpisode.builder()
            .patient(source.getPatient())
            .hospital(hospital)
            .registration(registration)
            .maternalHistory(source.getMaternalHistory())
            .admittedByStaff(admittedBy)
            .documentedBy(documentedBy)
            .laborOnsetAt(source.getLaborOnsetAt())
            .admittedAt(admittedAt)
            .riskNotes(source.getRiskNotes())
            .membraneStatus(source.getMembraneStatus())
            .membraneRuptureAt(source.getMembraneRuptureAt())
            .gestationalAgeWeeks(source.getGestationalAgeWeeks())
            .gravida(source.getGravida())
            .para(source.getPara())
            .activePhaseStartAt(source.getActivePhaseStartAt())
            .status(LaborStatus.ACTIVE)
            .transferredFrom(source)
            .build();
    }

    private static boolean sameOrganisation(Hospital a, Hospital b) {
        if (a == null || b == null || a.getOrganization() == null || b.getOrganization() == null) {
            return false;
        }
        UUID first = a.getOrganization().getId();
        return first != null && first.equals(b.getOrganization().getId());
    }

    private static String hospitalName(Hospital hospital) {
        return hospital != null && hospital.getName() != null ? hospital.getName() : "—";
    }

    /**
     * Both sides of a transfer are audited once it commits (ids and plain
     * values only: the callback runs with no persistence context), so a
     * transfer that rolled back leaves no SUCCESS row behind.
     */
    private void auditTransfer(com.example.hms.enums.AuditEventType type, LaborEpisode episode, UUID hospitalId,
                               UUID userId, String description, UUID counterpartHospitalId) {
        com.example.hms.payload.dto.AuditEventRequestDTO event = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(type)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .entityType(ENTITY_LABOR)
            .resourceId(episode.getId() == null ? null : episode.getId().toString())
            .patientId(episode.getPatient() == null ? null : episode.getPatient().getId())
            .userId(userId)
            .hospitalId(hospitalId)
            .eventDescription(description)
            .details(java.util.Map.of("counterpartHospitalId", String.valueOf(counterpartHospitalId)))
            .build();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(event);
            } catch (RuntimeException auditFailure) {
                log.warn("[LABOR] Could not audit a labour transfer: {}", auditFailure.getClass().getSimpleName());
            }
        });
    }

    /**
     * The urgent notice of a transfer: the receiving hospital's maternity
     * team (with a handover), or the hospital she left (without one). It rides
     * the obstetric escalation chain (on call first, else every doctor and
     * midwife there, re-notified until acknowledged), after the commit.
     */
    private void raiseTransferNotice(LaborEpisode episode, UUID hospitalId, UUID callerUserId, String noticeType,
                                     String typeLabel, String messageKey, String otherHospitalName) {
        if (obstetricAlertEscalation == null || episode.getPatient() == null) {
            return;
        }
        // The worker renders each reader's notice from the type (labor.alert.type.<noticeType>)
        // and the message key; the staff-locale copies title the in-basket item.
        java.util.Locale locale = NotificationLocales.STAFF;
        String patientName = episode.getPatient().getFullName();
        String text = messageSource.getMessage(messageKey, new Object[]{otherHospitalName}, locale);
        String notification = messageSource.getMessage("labor.alert.notification",
            new Object[]{typeLabel, patientName, text}, locale);
        obstetricAlertEscalation.raiseAfterCommit(new com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert(
            hospitalId, episode.getPatient().getId(), patientName, NOTICE_SOURCE_TRANSFER, episode.getId(),
            noticeType, typeLabel, text, callerUserId, notification, messageKey, List.of(otherHospitalName)));
    }

    /**
     * Review of #954: her latest pregnancy record among the hospitals the
     * caller may read for her (the acting hospital, plus the treatment
     * relationship's hospitals when cross-hospital reads are on), never every
     * hospital. Its content is linked to the episode or carried into a new
     * record owned by the acting hospital, so an unscoped read would copy
     * another hospital's history past the record-access policy.
     */
    private java.util.Optional<MaternalHistory> latestReadablePregnancy(UUID patientId, UUID actingHospitalId,
                                                                        UUID requesterUserId) {
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, actingHospitalId);
        if (readable == null || readable.isEmpty()) {
            return java.util.Optional.empty();
        }
        return maternalHistoryRepository
            .findFirstByPatient_IdAndHospital_IdInOrderByVersionNumberDescRecordedDateDesc(patientId, readable);
    }

    /**
     * QA D796: the pregnancy this labour belongs to. The latest pregnancy
     * record, unless a birth has been recorded since it was written (that
     * pregnancy is over, and linking a new labour to it would date it from the
     * old due date), except when the clinician states that this labour
     * continues a recent birth (the D214 override, e.g. a retained twin).
     */
    private java.util.Optional<MaternalHistory> currentPregnancy(UUID patientId,
                                                                 java.util.Optional<MaternalHistory> latest,
                                                                 LaborEpisodeRequestDTO request) {
        String override = request.getRecentDeliveryOverrideReason();
        if (latest.isEmpty() || latest.get().getRecordedDate() == null || (override != null && !override.isBlank())) {
            return latest;
        }
        boolean deliveredSince = deliveryRecordRepository.existsByPatient_IdAndBirthDateTimeGreaterThanEqual(
            patientId, latest.get().getRecordedDate());
        return deliveredSince ? java.util.Optional.empty() : latest;
    }

    /**
     * QA D796: a labour episode opened for a woman with no pregnancy on record
     * (gestational age null), and a 14-week antenatal calendar could then be
     * planned next to it. A woman who arrives in labour with no antenatal
     * booking must still be admitted, so the episode is not refused outright:
     * it needs the clinician's estimated gestational age, and that estimate
     * opens the pregnancy record the episode is linked to (its due date
     * derived from the estimate), so the chart has one pregnancy, dated, and
     * the antenatal calendar refuses a pregnancy that is in labour.
     *
     * <p>When she has an earlier history the caller may read (a delivered pregnancy), the new
     * record is its next version and becomes her current history, so it
     * carries her past history forward (previous caesarean sections, PPH,
     * allergies...) and only the pregnancy's own dating starts afresh.
     * Gravida and para are the clinician's figures for this admission: the
     * birth since the previous record and this pregnancy changed both, so
     * the previous record's counts are not carried as if they were current.
     */
    private MaternalHistory openPregnancyForUnbookedLabour(Patient patient, Hospital hospital, Staff admittedBy,
                                                           LaborEpisodeRequestDTO request, MaternalHistory previous) {
        Integer weeks = request.getGestationalAgeWeeks();
        if (weeks == null) {
            throw new com.example.hms.exception.FieldBusinessException("gestationalAgeWeeks", "maternity.labor.pregnancyRequired");
        }
        if (weeks < MIN_LABOUR_GESTATIONAL_WEEKS || weeks > MAX_LABOUR_GESTATIONAL_WEEKS) {
            throw new com.example.hms.exception.FieldBusinessException("gestationalAgeWeeks", "maternity.labor.gestationalAgeRange",
                MIN_LABOUR_GESTATIONAL_WEEKS, MAX_LABOUR_GESTATIONAL_WEEKS);
        }
        LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());
        MaternalHistory pregnancy = new MaternalHistory();
        maternalHistoryMapper.carryForwardHistory(previous, pregnancy);
        pregnancy.setPatient(patient);
        pregnancy.setHospital(hospital);
        pregnancy.setRecordedBy(admittedBy);
        // A new pregnancy after a delivered one is the next version of her record.
        Integer latestVersion = maternalHistoryRepository.findMaxVersionByPatientId(patient.getId());
        pregnancy.setVersionNumber(latestVersion == null ? 1 : latestVersion + 1);
        pregnancy.setRecordedDate(LocalDateTime.now(java.time.ZoneId.systemDefault()));
        pregnancy.setEstimatedDueDate(today.plusWeeks((long) TERM_WEEKS - weeks));
        pregnancy.setGravida(request.getGravida());
        pregnancy.setPara(request.getPara());
        // Review of #958: her abortions are past history and were carried
        // forward with it, while G and P are the typed counts. The record
        // saved here must still describe one possible history (P + A <= G),
        // or a G1 P0 typed over a carried A2 would become a current version
        // that no later edit could save.
        com.example.hms.utility.ObstetricCounts.requireConsistent(
            pregnancy.getGravida(), pregnancy.getPara(), pregnancy.getAbortions(), "");
        pregnancy.setUpdateReason(messageSource.getMessage("maternity.labor.unbookedPregnancyNote",
            new Object[]{weeks}, NotificationLocales.STAFF));
        return maternalHistoryRepository.save(pregnancy);
    }

    /**
     * QA D214: a birth was recorded for this mother less than
     * {@value #MIN_DAYS_BETWEEN_DELIVERIES} days ago. Refuse, unless the
     * clinician gives an explicit override reason, which is kept on the
     * episode's risk notes so the chart shows why it was accepted.
     */
    private String resolveRecentDeliveryOverride(UUID patientId, LaborEpisodeRequestDTO request) {
        // Even without a recent delivery, a supplied reason selects the prior pregnancy.
        // Validate it before that selection so a short reason cannot bypass the rule.
        String suppliedReason = request.getRecentDeliveryOverrideReason();
        if (suppliedReason != null && !suppliedReason.isBlank()
                && !com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(suppliedReason)) {
            throw new com.example.hms.exception.FieldBusinessException("recentDeliveryOverrideReason", "clinical.override.reasonMin");
        }
        LocalDateTime since = LocalDateTime.now().minusDays(MIN_DAYS_BETWEEN_DELIVERIES);
        if (!deliveryRecordRepository.existsByPatient_IdAndBirthDateTimeGreaterThanEqual(patientId, since)) {
            return request.getRiskNotes();
        }
        String reason = request.getRecentDeliveryOverrideReason();
        if (reason == null || reason.isBlank()) {
            // QA D1339 (round 29): marked on the override field the form shows.
            throw new com.example.hms.exception.FieldBusinessException("recentDeliveryOverrideReason", "labor.episode.recentDelivery");
        }
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(reason)) {
            throw new com.example.hms.exception.FieldBusinessException("recentDeliveryOverrideReason", "clinical.override.reasonMin");
        }
        String note = messageSource.getMessage("labor.episode.recentDeliveryOverrideNote",
            new Object[]{com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(reason)}, NotificationLocales.STAFF);
        String existing = request.getRiskNotes();
        return existing == null || existing.isBlank() ? note : note + "\n" + existing;
    }

    @Override
    @Transactional(readOnly = true)
    public List<LaborEpisodeResponseDTO> getEpisodes(UUID patientId, UUID hospitalId, int limit) {
        Objects.requireNonNull(patientId, PATIENT_ID_REQUIRED);
        if (hospitalId == null) {
            throw new BusinessException("maternity.labor.hospitalRequiredToList");
        }
        int effectiveLimit = Math.clamp(limit <= 0 ? 10 : limit, 1, 50);
        // E9 #59d — labour episodes follow the patient across the readable
        // hospitals (a transfer in labour is the case this exists for); every
        // foreign episode surfaced is accounted.
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        List<LaborEpisode> episodes = new java.util.ArrayList<>(episodeRepository
            .findByPatient_IdAndHospital_IdInOrderByAdmittedAtDesc(patientId, readable, PageRequest.of(0, effectiveLimit)));
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(episodes.stream().map(e -> CrossHospitalReachRecorder.hospitalIdOf(e.getHospital())).toList(), hospitalId),
            "Cross-hospital labour episode read on the treatment relationship");
        // Labour transfer (user decision, 2026-11-12): a labour B handed over is
        // B's handover of care. The receiving hospital sees that one episode
        // whatever the sharing rule says, and nothing else of B's.
        List<LaborEpisode> handedOver = episodes.stream()
            .filter(e -> e.getHospital() != null && hospitalId.equals(e.getHospital().getId()))
            .map(LaborEpisode::getTransferredFrom)
            .filter(source -> isHandedOverTo(source, hospitalId))
            .filter(source -> episodes.stream().noneMatch(e -> e.getId().equals(source.getId())))
            .distinct()
            .toList();
        if (!handedOver.isEmpty()) {
            reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(handedOver.stream()
                    .map(e -> CrossHospitalReachRecorder.hospitalIdOf(e.getHospital())).toList(), hospitalId),
                HANDOVER_READ);
            episodes.addAll(handedOver);
            episodes.sort(java.util.Comparator.comparing(LaborEpisode::getAdmittedAt,
                java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
        }
        // Rex on #1134: the handed-over rows never take the list past its limit.
        return episodes.stream().limit(effectiveLimit).toList()
            .stream()
            .map(episode -> withSafeguardingMark(laborMapper.toEpisodeResponse(
                episode,
                entryRepository.countByEpisode_Id(episode.getId()),
                deliveryRecordRepository.existsByEpisode_Id(episode.getId())), episode))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LaborEpisodeResponseDTO> getActiveEpisodesAt(UUID hospitalId) {
        // QA D3868: the hospital's own labour ward. Never a cross-hospital list: a woman in labour elsewhere is
        // reached through her own record (getEpisodes), with its sharing rule and its accounting.
        if (hospitalId == null) {
            throw new BusinessException("maternity.labor.hospitalRequiredToList");
        }
        // Not paged: one hospital's active labours are its labour ward.
        List<LaborEpisode> episodes = episodeRepository
            .findByHospital_IdAndStatusOrderByAdmittedAtDesc(hospitalId, LaborStatus.ACTIVE);
        java.util.Map<UUID, LocalDateTime> latest = new java.util.HashMap<>();
        if (!episodes.isEmpty()) {
            for (Object[] row : entryRepository.latestObservations(episodes.stream().map(LaborEpisode::getId).toList())) {
                latest.put((UUID) row[0], (LocalDateTime) row[1]);
            }
        }
        return episodes.stream()
            // QA D4908 (r82): the « Femmes en travail » entry of a minor carries her vigilance mark, as her card does.
            .map(episode -> {
                LaborEpisodeResponseDTO dto = withSafeguardingMark(laborMapper.toEpisodeResponse(
                    episode, entryRepository.countByEpisode_Id(episode.getId()),
                    deliveryRecordRepository.existsByEpisode_Id(episode.getId())), episode);
                dto.setLatestObservationAt(latest.get(episode.getId()));
                return dto;
            })
            .toList();
    }

    /* ═══════════════════════ Partograph entries ═══════════════════════ */

    @Override
    public PartographEntryResponseDTO addEntry(UUID patientId, UUID episodeId, UUID recorderUserId,
                                               PartographEntryRequestDTO request) {
        if (request == null) {
            throw new BusinessException("maternity.partograph.payloadRequired");
        }
        LaborEpisode episode = loadEpisode(patientId, episodeId, request.getHospitalId());
        // An observation may set the active-phase anchor and write the episode.
        // Serialize it with transfers/delivery and discard the pre-lock snapshot.
        lockPatientForLabour(patientId);
        entityManager.refresh(episode);
        if (committedStatus(episode) != LaborStatus.ACTIVE || episode.getStatus() != LaborStatus.ACTIVE) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.partograph.laborNotActive");
        }

        com.example.hms.service.support.DeceasedPatientGuard.refuseCareAfterDeath(episode.getPatient(), request.getObservationTime(), "observationTime");
        // QA D714: an observation cannot be charted in the future. A small
        // allowance covers device clock skew; anything beyond it is rejected
        // before it can raise an alert or be drawn on the partograph.
        if (request.getObservationTime() != null
                && request.getObservationTime().isAfter(LocalDateTime.now(java.time.ZoneId.systemDefault()).plusMinutes(PARTOGRAPH_FUTURE_SKEW_MINUTES))) {
            throw new com.example.hms.exception.FieldBusinessException("observationTime", "maternity.partograph.futureTime");
        }
        // QA D745: nor before the labour it charts began.
        if (request.getObservationTime() != null && episode.getLaborOnsetAt() != null
                && request.getObservationTime().isBefore(episode.getLaborOnsetAt())) {
            throw new com.example.hms.exception.FieldBusinessException("observationTime", "maternity.partograph.beforeOnset");
        }
        requireAfterTakeOver(episode, request.getObservationTime(), "observationTime", "maternity.partograph.beforeTransfer");
        // QA D1151 class (round 21): a partograph entry charts an observation.
        com.example.hms.service.support.ClinicalContent.requireAny(FETAL_HEART_RATE_FIELD, "maternity.partograph.findingsRequired",
            request.getFetalHeartRateBpm(), request.getLiquorColour(), request.getMouldingDegree(),
            request.getCervicalDilationCm(), request.getDescentFifths(), request.getContractionsPerTenMinutes(),
            request.getContractionDurationSeconds(), request.getOxytocinDropsPerMinute(), request.getDrugsGiven(),
            request.getIvFluids(), request.getPulseBpm(), request.getSystolicBpMmHg(), request.getDiastolicBpMmHg(),
            request.getTemperatureCelsius(), request.getUrineOutputMl(), request.getUrineProtein(),
            request.getUrineAcetone(), request.getNotes());

        Staff recordedBy = resolveStaff(request.getRecordedByStaffId(), episode.getHospital());
        if (recordedBy != null) {
            // QA D503 class: the recorder is the caller, not a colleague named in the body.
            recordedBy = com.example.hms.security.CallerIdentity.confirmActor(staffRepository, recordedBy,
                com.example.hms.security.CallerIdentity.hospitalIdOf(episode.getHospital()));
        }
        if (recordedBy == null) {
            // QA D629: no recorder named in the body means the caller recorded it.
            recordedBy = callerStaffAt(episode.getHospital(), recorderUserId);
        }
        User documentedBy = resolveUser(recorderUserId);

        LaborPartographEntry entry = LaborPartographEntry.builder()
            .episode(episode)
            .patient(episode.getPatient())
            .hospital(episode.getHospital())
            .recordedByStaff(recordedBy)
            .documentedBy(documentedBy)
            .observationTime(request.getObservationTime() != null ? request.getObservationTime() : LocalDateTime.now())
            .documentedAt(LocalDateTime.now())
            .lateEntry(Boolean.TRUE.equals(request.getLateEntry()))
            .fetalHeartRateBpm(request.getFetalHeartRateBpm())
            .liquorColour(request.getLiquorColour())
            .mouldingDegree(request.getMouldingDegree())
            .cervicalDilationCm(request.getCervicalDilationCm())
            .descentFifths(request.getDescentFifths())
            .contractionsPerTenMinutes(request.getContractionsPerTenMinutes())
            .contractionDurationSeconds(request.getContractionDurationSeconds())
            .oxytocinDropsPerMinute(request.getOxytocinDropsPerMinute())
            .drugsGiven(request.getDrugsGiven())
            .ivFluids(request.getIvFluids())
            .pulseBpm(request.getPulseBpm())
            .systolicBpMmHg(request.getSystolicBpMmHg())
            .diastolicBpMmHg(request.getDiastolicBpMmHg())
            .temperatureCelsius(request.getTemperatureCelsius())
            .urineOutputMl(request.getUrineOutputMl())
            .urineProtein(request.getUrineProtein())
            .urineAcetone(request.getUrineAcetone())
            .notes(request.getNotes())
            .build();

        anchorActivePhase(episode, entry);
        evaluateFetalCondition(entry);
        evaluateLaborProgress(episode, entry);
        LocalDateTime chartedFullDilationAt = chartedFullDilationAt(episode);
        LocalDateTime fullDilationAt = fullDilationAt(chartedFullDilationAt, entry);
        if (chartedFullDilationAt != null && entry.getObservationTime().isAfter(chartedFullDilationAt)
            && entry.getCervicalDilationCm() != null
            && entry.getCervicalDilationCm() < com.example.hms.service.maternity.LaborAlertArgs.FULL_DILATION_CM) {
            entry.addAlert(LaborAlertType.LABOR_PROGRESS, LaborAlertSeverity.CAUTION,
                "labor-check-dilation", alertText("labor-check-dilation", entry.getCervicalDilationCm()),
                CERVICAL_DILATION_FIELD, new Object[]{entry.getCervicalDilationCm()});
        }
        evaluateSecondStage(episode, entry, fullDilationAt);
        evaluateMaternalCondition(entry);

        LaborPartographEntry saved = entryRepository.save(entry);
        maternityVitalCharting.chartLaborPartographEntry(saved);
        publishUrgentAlerts(saved.getAlerts(), episode, documentedBy,
            com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_PARTOGRAPH, saved.getId());
        if (fullDilationAt != null && !fullDilationAt.equals(chartedFullDilationAt)) {
            reassessSecondStageAfterEarlierStart(episode, saved, fullDilationAt, documentedBy);
        }
        return laborMapper.toEntryResponse(saved, episode.getActivePhaseStartAt(), fullDilationAt);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PartographEntryResponseDTO> getEntries(UUID patientId, UUID episodeId, UUID hospitalId) {
        LaborEpisode episode = loadEpisodeForRead(patientId, episodeId, hospitalId);
        List<LaborPartographEntry> entries = entryRepository.findByEpisode_IdOrderByObservationTimeAsc(episode.getId());
        // QA R101-03: the second stage starts at the first observation of full dilatation, in this episode or
        // in the episode this one continues (a labour handed over at 10 cm keeps its clock).
        LocalDateTime ownFullDilationAt = entries.stream()
            .filter(entry -> entry.getCervicalDilationCm() != null && entry.getObservationTime() != null
                && entry.getCervicalDilationCm() >= com.example.hms.service.maternity.LaborAlertArgs.FULL_DILATION_CM)
            .map(LaborPartographEntry::getObservationTime).min(java.util.Comparator.naturalOrder()).orElse(null);
        LocalDateTime fullDilationAt = episode.getTransferredFrom() == null
            ? ownFullDilationAt : earlier(ownFullDilationAt, chartedFullDilationAt(episode));
        return entries.stream()
            .map(entry -> laborMapper.toEntryResponse(entry, episode.getActivePhaseStartAt(), fullDilationAt))
            .toList();
    }

    /* ═══════════════════════ Delivery ═══════════════════════ */

    @Override
    public DeliveryRecordResponseDTO recordDelivery(UUID patientId, UUID episodeId, UUID recorderUserId,
                                                    DeliveryRecordRequestDTO request) {
        if (request == null) {
            throw new BusinessException("maternity.delivery.payloadRequired");
        }
        LaborEpisode episode = loadEpisode(patientId, episodeId, request.getHospitalId());
        if (episode.getStatus() != LaborStatus.ACTIVE) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.delivery.laborNotActive");
        }
        // Labour transfer (2026-11-12): a delivery is a transition too. Under the
        // patient lock, a transfer or an arrival elsewhere that committed first
        // closed this episode, and the birth belongs on the episode that took over.
        lockPatientForLabour(patientId);
        entityManager.refresh(episode);
        if (committedStatus(episode) != LaborStatus.ACTIVE) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.delivery.laborNotActive");
        }
        if (deliveryRecordRepository.existsByEpisode_Id(episode.getId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_HOSPITAL_ID, "maternity.delivery.alreadyRecorded");
        }

        java.util.SortedMap<Integer, com.example.hms.enums.BabyOutcome> outcomes = resolveBabyOutcomes(request);
        boolean anyLive = outcomes.containsValue(com.example.hms.enums.BabyOutcome.LIVE);

        LocalDateTime birthAt = request.getBirthDateTime() != null ? request.getBirthDateTime() : LocalDateTime.now();
        boolean bornBeforeArrival = requireDeliveryTimesInOrder(episode, birthAt, request.getPlacentaDeliveredAt(),
            request);
        String notes = resolveRecentDeliveryOverride(episode, birthAt, request);
        Staff deliveredBy = resolveStaffOrCaller(request.getDeliveredByStaffId(), episode.getHospital(), recorderUserId);
        User documentedBy = resolveUser(recorderUserId);

        DeliveryRecord record = DeliveryRecord.builder()
            .episode(episode)
            .patient(episode.getPatient())
            .hospital(episode.getHospital())
            .deliveredByStaff(deliveredBy)
            .documentedBy(documentedBy)
            .birthDateTime(birthAt)
            .birthTimeStated(request.getBirthDateTime() != null)
            .deliveryMode(request.getDeliveryMode())
            .liveBirth(anyLive)
            .numberOfInfants(outcomes.size())
            .infantSex(request.getInfantSex())
            .birthWeightGrams(request.getBirthWeightGrams())
            .gestationalAgeWeeksAtBirth(request.getGestationalAgeWeeksAtBirth() != null
                ? request.getGestationalAgeWeeksAtBirth() : episode.getGestationalAgeWeeks())
            .apgarOneMinute(request.getApgarOneMinute())
            .apgarFiveMinute(request.getApgarFiveMinute())
            .placentaDeliveredAt(request.getPlacentaDeliveredAt())
            .placentaComplete(request.getPlacentaComplete())
            .uterotonicGiven(request.getUterotonicGiven())
            .estimatedBloodLossMl(request.getEstimatedBloodLossMl())
            .perinealTear(request.getPerinealTear())
            .notes(notes)
            .bornBeforeArrival(bornBeforeArrival)
            .bornBeforeArrivalReason(bornBeforeArrival ? request.getBornBeforeArrivalReason().trim() : null)
            // QA D1592: set until the babies are registered (after commit).
            .newbornRegistrationPending(anyLive)
            .build();
        outcomes.forEach(record::putBabyOutcome);

        evaluateDelivery(record);

        episode.setStatus(LaborStatus.DELIVERED);
        episode.setOutcome(deriveOutcome(record));
        episodeRepository.save(episode);

        DeliveryRecord saved = deliveryRecordRepository.save(record);
        // QA D1714: each stillborn baby creates its fetal-death event, in this transaction.
        fetalDeathEvents.recordOutcomes(saved, recorderUserId);
        if (bornBeforeArrival) {
            auditBornBeforeArrival(saved, episode, recorderUserId);
        }
        chargeDelivery(saved, recorderUserId);
        closeEarlierPostpartumPlans(episode, birthAt);
        publishUrgentAlerts(saved.getAlerts(), episode, documentedBy,
            com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_DELIVERY, saved.getId());
        DeliveryRecordResponseDTO response = laborMapper.toDeliveryResponse(saved);
        response.setBabies(babiesOf(saved));
        response.setFetalDeathEvents(fetalDeathEvents.eventDtosOf(saved));
        response.setNewborns(new java.util.ArrayList<>());
        registerNewbornsAfterCommit(saved, recorderUserId, response);
        return response;
    }

    /**
     * QA D1714 (user decision 2026-11-13): one outcome per baby, in birth order. The per-baby list is the form;
     * without it the single flag answers for one baby, or for several babies only when they were all live: a
     * "not live" flag over several babies cannot say which, so the outcomes are asked for rather than guessed.
     */
    static java.util.SortedMap<Integer, com.example.hms.enums.BabyOutcome> resolveBabyOutcomes(
            DeliveryRecordRequestDTO request) {
        java.util.SortedMap<Integer, com.example.hms.enums.BabyOutcome> outcomes = new java.util.TreeMap<>();
        java.util.List<com.example.hms.payload.dto.clinical.labor.DeliveryBabyDTO> babies = request.getBabies();
        if (babies == null || babies.isEmpty()) {
            int count = request.getNumberOfInfants() != null ? request.getNumberOfInfants() : 1;
            boolean live = request.getLiveBirth() == null || request.getLiveBirth();
            if (!live && count > 1) {
                throw new com.example.hms.exception.FieldBusinessException("babies",
                    "labor.delivery.babyOutcomesRequired");
            }
            for (int order = 1; order <= count; order++) {
                outcomes.put(order, live ? com.example.hms.enums.BabyOutcome.LIVE
                    : com.example.hms.enums.BabyOutcome.STILLBORN);
            }
            return outcomes;
        }
        for (int i = 0; i < babies.size(); i++) {
            com.example.hms.payload.dto.clinical.labor.DeliveryBabyDTO baby = babies.get(i);
            if (baby == null || baby.getOutcome() == null) {
                throw new com.example.hms.exception.FieldBusinessException("babies",
                    "labor.delivery.babyOutcomeRequired");
            }
            int order = baby.getBirthOrder() != null ? baby.getBirthOrder() : i + 1;
            if (order < 1 || order > babies.size() || outcomes.putIfAbsent(order, baby.getOutcome()) != null) {
                throw new com.example.hms.exception.FieldBusinessException("babies",
                    "labor.delivery.babyOrderRange", babies.size());
            }
        }
        if (request.getNumberOfInfants() != null && request.getNumberOfInfants() != babies.size()) {
            throw new com.example.hms.exception.FieldBusinessException("numberOfInfants",
                "labor.delivery.babiesCountMismatch", babies.size());
        }
        if (request.getLiveBirth() != null
            && request.getLiveBirth() != outcomes.containsValue(com.example.hms.enums.BabyOutcome.LIVE)) {
            throw new com.example.hms.exception.FieldBusinessException("liveBirth",
                "labor.delivery.liveBirthDisagreesWithBabies");
        }
        return outcomes;
    }

    /** QA D1714: each baby's outcome, with the live fetal-death event of a stillborn one. */
    private java.util.List<com.example.hms.payload.dto.clinical.labor.DeliveryBabyDTO> babiesOf(DeliveryRecord record) {
        java.util.Map<Integer, UUID> liveEvents = new java.util.HashMap<>();
        for (com.example.hms.model.labor.FetalDeathEvent event : fetalDeathEvents.eventsOf(record)) {
            if (!event.isSuperseded()) {
                liveEvents.put(event.getBirthOrder(), event.getId());
            }
        }
        java.util.List<com.example.hms.payload.dto.clinical.labor.DeliveryBabyDTO> out = new java.util.ArrayList<>();
        for (int order = 1; order <= Math.max(record.getNumberOfInfants(), 1); order++) {
            out.add(com.example.hms.payload.dto.clinical.labor.DeliveryBabyDTO.builder()
                .birthOrder(order)
                .outcome(record.outcomeOf(order))
                .fetalDeathEventId(liveEvents.get(order))
                .build());
        }
        return out;
    }

    /**
     * QA D1714: correct one baby's recorded outcome, at the episode's hospital. Nothing is deleted: the fetal-death
     * event is superseded (stillborn to live) or created (live to stillborn) with the reason, and audited. The
     * newborn registration then runs again: a baby now live is registered, one now stillborn is flagged for review
     * (its patient record is never removed).
     */
    @Override
    public DeliveryRecordResponseDTO correctBabyOutcome(UUID patientId, UUID episodeId, UUID userId,
            com.example.hms.payload.dto.clinical.labor.BabyOutcomeCorrectionRequestDTO request) {
        if (request == null) {
            throw new BusinessException("maternity.delivery.payloadRequired");
        }
        LaborEpisode episode = loadEpisode(patientId, episodeId, request.getHospitalId());
        lockPatientForLabour(patientId);
        if (committedStatus(episode) != LaborStatus.DELIVERED) {
            throw new ResourceNotFoundException("labor.deliveryRecord.notFoundForEpisode", episodeId);
        }
        DeliveryRecord record = deliveryRecordRepository.findByEpisode_Id(episode.getId())
            .orElseThrow(() -> new ResourceNotFoundException("labor.deliveryRecord.notFoundForEpisode", episodeId));
        com.example.hms.service.maternity.FetalDeathEventService.Correction correction =
            fetalDeathEvents.correctOutcome(record, request.getBirthOrder() == null ? 0 : request.getBirthOrder(),
                request.getOutcome(), request.getReason(), userId);
        if (!correction.changed()) {
            DeliveryRecordResponseDTO unchanged = laborMapper.toDeliveryResponse(record);
            unchanged.setBabies(babiesOf(record));
            unchanged.setFetalDeathEvents(fetalDeathEvents.eventDtosOf(record));
            unchanged.setNewborns(newbornRegistration.newbornsOf(record));
            return unchanged;
        }
        record.setNewbornRegistrationPending(record.isLiveBirth());
        // Rex on #1144: the alerts follow the corrected outcome. No stillborn baby left: the stillbirth alert goes
        // (its escalation closes, ObstetricAlertCurrency). A first stillborn baby: the alert is raised and escalated
        // like one raised at the delivery.
        List<com.example.hms.model.labor.LaborAlert> before = record.getAlerts();
        if (record.stillbornOrders().length == 0) {
            record.setAlerts(before.stream().filter(alert -> !com.example.hms.service.maternity.ObstetricAlertCurrency.STILLBIRTH_ALERT.equals(alert.getCode())).toList());
        } else {
            addStillbirthAlertOnce(record);
        }
        reassessNeonatalAlerts(record);
        List<com.example.hms.model.labor.LaborAlert> raised = record.getAlerts().stream()
            .filter(alert -> before.stream().noneMatch(old -> old.getCode() != null && old.getCode().equals(alert.getCode())))
            // Provisional (2026-11-14): a neonatal-care alert that applies again after a correction is not replayed.
            .filter(alert -> alert.getCode() == null
                || !com.example.hms.service.maternity.StillbornNeonatalAlerts.NEONATAL_CARE_CODES.contains(alert.getCode())
                || !stillbornNeonatalAlerts.alreadyNotified(record.getId(), alert.getCode()))
            .toList();
        DeliveryRecord saved = deliveryRecordRepository.save(record);
        episode.setOutcome(deriveOutcome(saved));
        episodeRepository.save(episode);
        publishUrgentAlerts(raised, episode, record.getDocumentedBy(),
            com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_DELIVERY, saved.getId());
        DeliveryRecordResponseDTO response = laborMapper.toDeliveryResponse(saved);
        response.setBabies(babiesOf(saved));
        response.setFetalDeathEvents(fetalDeathEvents.eventDtosOf(saved));
        response.setNewborns(newbornRegistration.newbornsOf(saved));
        response.setContradictedDeathCertificates(correction.contradictedCertificates());
        registerNewbornsAfterCommit(saved, userId, response);
        return response;
    }

    /**
     * QA D1592: the live-born babies are registered as patients once the
     * delivery has committed, in their own transaction. A midwife can always
     * record a birth: a registration that fails never undoes it. The delivery
     * keeps {@code newbornRegistrationPending} for reception, and the failure
     * is logged (ids only) and audited.
     */
    private void registerNewbornsAfterCommit(DeliveryRecord saved, UUID recorderUserId,
                                             DeliveryRecordResponseDTO response) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        registerNewborns(saved, recorderUserId, response);
                    }
                });
        } else {
            registerNewborns(saved, recorderUserId, response);
        }
    }

    private void registerNewborns(DeliveryRecord saved, UUID recorderUserId, DeliveryRecordResponseDTO response) {
        try {
            response.setNewborns(newbornRegistration.registerLiveBorn(saved, recorderUserId));
            response.setNewbornRegistrationPending(false);
        } catch (RuntimeException ex) {
            log.warn("Newborns of delivery {} not registered, left pending for reception: {}",
                saved.getId(), ex.getClass().getSimpleName());
            newbornRegistration.recordRegistrationFailure(saved, recorderUserId, ex);
            response.setNewbornRegistrationPending(saved.isLiveBirth());
        }
    }

    /**
     * The times of a delivery must follow the labour they end. QA D104: not
     * before the recorded onset. QA D806: not before an observation already
     * charted on the episode's partograph (the partograph charts the labour
     * up to the birth), and the placenta is delivered after the birth, never
     * before it. Each refusal names its field.
     */
    /**
     * The episodes one labour was charted on: this one, then each episode it
     * continues by a transfer (TRANSFERRED_OUT) or an arrival without handover
     * (LEFT_WITHOUT_HANDOVER), oldest last. Bounded, and a link seen twice ends it.
     */
    private static List<UUID> labourChain(LaborEpisode episode) {
        List<UUID> chain = new java.util.ArrayList<>();
        java.util.Set<UUID> seen = new java.util.HashSet<>();
        LaborEpisode current = episode;
        while (current != null && current.getId() != null && seen.add(current.getId()) && chain.size() < MAX_TRANSFER_CHAIN) {
            chain.add(current.getId());
            LaborEpisode previous = current.getTransferredFrom();
            current = previous != null && (previous.getStatus() == LaborStatus.TRANSFERRED_OUT
                || previous.getStatus() == LaborStatus.LEFT_WITHOUT_HANDOVER) ? previous : null;
        }
        return chain;
    }

    /** More hand-overs than this in one labour is a data error; the chain read stops there. */
    private static final int MAX_TRANSFER_CHAIN = 20;

    /**
     * QA D1712 (round 46, provisional rule pending the clinical owners): an episode that continues a labour from
     * another hospital ({@code transferredFrom}) holds what happened from her arrival ({@code admittedAt}, the
     * transfer time) on. Before it she was in the other hospital's custody, so an entry timed earlier would sit
     * among that hospital's entries, out of order. Every write that times something on the episode is refused
     * before her arrival, on the field it came in.
     */
    static void requireAfterTakeOver(LaborEpisode episode, LocalDateTime at, String field, String messageKey) {
        if (!beforeTakeOver(episode, at)) {
            return;
        }
        throw new com.example.hms.exception.FieldBusinessException(field, messageKey,
            com.example.hms.utility.DisplayDates.dateTime(
                com.example.hms.utility.HospitalTime.at(episode.getAdmittedAt(), episode.getHospital())));
    }

    /** {@code at} precedes the start of an episode that continues a labour from another hospital. */
    private static boolean beforeTakeOver(LaborEpisode episode, LocalDateTime at) {
        return at != null && episode.getTransferredFrom() != null && episode.getAdmittedAt() != null
            && at.isBefore(episode.getAdmittedAt());
    }

    /**
     * QA r46 (D1712 follow-up, provisional rule pending clinical sign-off): a birth before the receiving episode's
     * start is a birth in transit. With an arrival without handover, that start is when her arrival was recorded
     * and the episode she left is closed, so refusing it left the baby with no episode to be recorded on. It is
     * accepted only when the delivery says so, with a reason, and never before the episode she came from began
     * (its last partograph entry is the chain bound in {@link #requireDeliveryTimesInOrder}).
     *
     * <p>Rex on #1140: after a FORMAL handover the receiving episode starts at the handover, before the journey,
     * and no arrival time is recorded on either path. A birth after that start may still have happened on the
     * way, and is then declared the same way (mark, reason, audit). Without an arrival time the server cannot
     * tell such a birth from one after she arrived, so the declaration is required only where the time proves it
     * (before the episode's start) and offered, never imposed, after it: requiring it would block every birth on
     * a handed-over episode. The declaration is kept only on an episode that continues another.
     *
     * @return true when the birth is recorded as before her arrival
     */
    private static boolean requireBornBeforeArrivalStated(LaborEpisode episode, LocalDateTime birthAt,
                                                          DeliveryRecordRequestDTO request) {
        if (episode.getTransferredFrom() == null) {
            return false;
        }
        boolean declared = Boolean.TRUE.equals(request.getBornBeforeArrival());
        if (!declared && !beforeTakeOver(episode, birthAt)) {
            return false;
        }
        if (!declared) {
            throw new com.example.hms.exception.FieldBusinessException("birthDateTime", "labor.delivery.beforeTransfer",
                com.example.hms.utility.DisplayDates.dateTime(
                com.example.hms.utility.HospitalTime.at(episode.getAdmittedAt(), episode.getHospital())));
        }
        if (request.getBornBeforeArrivalReason() == null || request.getBornBeforeArrivalReason().isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("bornBeforeArrivalReason",
                "labor.delivery.bornBeforeArrivalReasonRequired");
        }
        LaborEpisode previous = episode.getTransferredFrom();
        if (previous.getAdmittedAt() != null && birthAt.isBefore(previous.getAdmittedAt())) {
            throw new com.example.hms.exception.FieldBusinessException("birthDateTime",
                "labor.delivery.beforePreviousEpisode");
        }
        return true;
    }

    /** Rex on #1140: a birth declared before her arrival precedes the receiving episode's first observation. */
    private void requireBirthBeforeFirstObservationHere(LaborEpisode episode, LocalDateTime birthAt) {
        LocalDateTime first = entryRepository.findFirstByEpisode_IdOrderByObservationTimeAsc(episode.getId())
            .map(LaborPartographEntry::getObservationTime)
            .orElse(null);
        if (first != null && !birthAt.isBefore(first)) {
            throw new com.example.hms.exception.FieldBusinessException("bornBeforeArrival",
                "labor.delivery.bornBeforeArrivalAfterObservation",
                com.example.hms.utility.DisplayDates.dateTime(
                    com.example.hms.utility.HospitalTime.at(first, episode.getHospital())));
        }
    }

    /** QA r46: a birth recorded before her arrival is audited once the delivery commits (ids only). */
    private void auditBornBeforeArrival(DeliveryRecord saved, LaborEpisode episode, UUID userId) {
        UUID hospitalId = episode.getHospital() == null ? null : episode.getHospital().getId();
        com.example.hms.payload.dto.AuditEventRequestDTO event = com.example.hms.payload.dto.AuditEventRequestDTO.builder()
            .eventType(com.example.hms.enums.AuditEventType.LABOR_DELIVERY_BORN_BEFORE_ARRIVAL)
            .status(com.example.hms.enums.AuditStatus.SUCCESS)
            .entityType(ENTITY_LABOR)
            .resourceId(saved.getId() == null ? null : saved.getId().toString())
            .patientId(episode.getPatient() == null ? null : episode.getPatient().getId())
            .userId(userId)
            .hospitalId(hospitalId)
            .eventDescription("Birth recorded as before her arrival from another hospital")
            .details(java.util.Map.of("episodeId", String.valueOf(episode.getId())))
            .build();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(event);
            } catch (RuntimeException auditFailure) {
                log.warn("[LABOR] Could not audit a birth before arrival: {}", auditFailure.getClass().getSimpleName());
            }
        });
    }

    private boolean requireDeliveryTimesInOrder(LaborEpisode episode, LocalDateTime birthAt,
                                                LocalDateTime placentaDeliveredAt, DeliveryRecordRequestDTO request) {
        if (episode.getLaborOnsetAt() != null && birthAt.isBefore(episode.getLaborOnsetAt())) {
            throw new com.example.hms.exception.FieldBusinessException("birthDateTime", "labor.delivery.beforeOnset");
        }
        boolean bornBeforeArrival = requireBornBeforeArrivalStated(episode, birthAt, request);
        // Rex on #1134: after a transfer the labour's partograph spans every
        // episode it continues, so the birth follows the last entry of the chain.
        LocalDateTime lastObservation = null;
        for (UUID chartedEpisodeId : labourChain(episode)) {
            // Rex on #1140: a birth declared before her arrival is bounded by the episodes she came from. What
            // the receiving hospital charted once she was there (an admission observation) comes after it; an
            // observation here BEFORE the birth means she was already here in labour, so the declaration is
            // refused (provisional rule, tasklist.md).
            if (bornBeforeArrival && chartedEpisodeId.equals(episode.getId())) {
                requireBirthBeforeFirstObservationHere(episode, birthAt);
                continue;
            }
            LocalDateTime last = entryRepository.findFirstByEpisode_IdOrderByObservationTimeDesc(chartedEpisodeId)
                .map(LaborPartographEntry::getObservationTime)
                .orElse(null);
            if (last != null && (lastObservation == null || last.isAfter(lastObservation))) {
                lastObservation = last;
            }
        }
        if (lastObservation != null && birthAt.isBefore(lastObservation)) {
            throw new com.example.hms.exception.FieldBusinessException("birthDateTime",
                "labor.delivery.beforeLastPartograph");
        }
        if (placentaDeliveredAt != null && placentaDeliveredAt.isBefore(birthAt)) {
            throw new com.example.hms.exception.FieldBusinessException("placentaDeliveredAt",
                "labor.delivery.placentaBeforeBirth");
        }
        return bornBeforeArrival;
    }

    /**
     * QA D214 (#896 review): the episode guard alone is not enough — an
     * episode opened at another hospital before the first birth can still
     * file a second delivery hours later. Any other birth for this mother
     * within {@value #MIN_DAYS_BETWEEN_DELIVERIES} days either side of this
     * one is refused unless an explicit override reason is given, which is
     * kept on the record notes.
     */
    private String resolveRecentDeliveryOverride(LaborEpisode episode, LocalDateTime birthAt,
                                                 DeliveryRecordRequestDTO request) {
        boolean conflict = deliveryRecordRepository.existsByPatient_IdAndEpisode_IdNotAndBirthDateTimeBetween(
            episode.getPatient().getId(), episode.getId(),
            birthAt.minusDays(MIN_DAYS_BETWEEN_DELIVERIES), birthAt.plusDays(MIN_DAYS_BETWEEN_DELIVERIES));
        if (!conflict) {
            return request.getNotes();
        }
        String reason = request.getRecentDeliveryOverrideReason();
        if (reason == null || reason.isBlank()) {
            // QA D1339 (round 29): marked on the override field the form shows.
            throw new com.example.hms.exception.FieldBusinessException("recentDeliveryOverrideReason", "labor.delivery.recentDelivery");
        }
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(reason)) {
            throw new com.example.hms.exception.FieldBusinessException("recentDeliveryOverrideReason", "clinical.override.reasonMin");
        }
        String note = messageSource.getMessage("labor.episode.recentDeliveryOverrideNote",
            new Object[]{com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(reason)}, NotificationLocales.STAFF);
        String existing = request.getNotes();
        return existing == null || existing.isBlank() ? note : note + "\n" + existing;
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryRecordResponseDTO getDelivery(UUID patientId, UUID episodeId, UUID hospitalId) {
        LaborEpisode episode = loadEpisodeForRead(patientId, episodeId, hospitalId);
        DeliveryRecord record = deliveryRecordRepository.findByEpisode_Id(episode.getId())
            .orElseThrow(() -> new ResourceNotFoundException("labor.deliveryRecord.notFoundForEpisode", episodeId));
        DeliveryRecordResponseDTO response = laborMapper.toDeliveryResponse(record);
        response.setBabies(babiesOf(record));
        response.setFetalDeathEvents(fetalDeathEvents.eventDtosOf(record));
        response.setNewborns(newbornRegistration.newbornsOf(record));
        return response;
    }

    /* ═══════════════════════ Alert evaluators ═══════════════════════ */

    /** Set the WHO active-phase anchor when dilation first reaches 4 cm. */
    private void anchorActivePhase(LaborEpisode episode, LaborPartographEntry entry) {
        if (episode.getActivePhaseStartAt() == null
            && entry.getCervicalDilationCm() != null
            && entry.getCervicalDilationCm() >= ACTIVE_PHASE_DILATION_CM) {
            episode.setActivePhaseStartAt(entry.getObservationTime());
            episodeRepository.save(episode);
        }
    }

    private void evaluateFetalCondition(LaborPartographEntry entry) {
        Integer fhr = entry.getFetalHeartRateBpm();
        if (fhr != null && fhr < FHR_BRADYCARDIA_BPM) {
            entry.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT,
                "labor-fetal-bradycardia",
                alertText("labor-fetal-bradycardia", fhr, FHR_BRADYCARDIA_BPM),
                FETAL_HEART_RATE_FIELD, new Object[]{fhr, FHR_BRADYCARDIA_BPM});
        } else if (fhr != null && fhr > FHR_TACHYCARDIA_BPM) {
            entry.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT,
                "labor-fetal-tachycardia",
                alertText("labor-fetal-tachycardia", fhr, FHR_TACHYCARDIA_BPM),
                FETAL_HEART_RATE_FIELD, new Object[]{fhr, FHR_TACHYCARDIA_BPM});
        }
        if (entry.getLiquorColour() == LiquorColour.MECONIUM_STAINED
            || entry.getLiquorColour() == LiquorColour.BLOOD_STAINED) {
            entry.addAlert(LaborAlertType.LIQUOR, LaborAlertSeverity.CAUTION,
                "labor-liquor",
                alertText("labor-liquor", messageSource.getMessage(
                    "labor.liquor." + entry.getLiquorColour().name(), null, NotificationLocales.STAFF)),
                "liquorColour");
        }
    }

    /**
     * WHO alert line: from the active-phase anchor, expected dilation
     * advances 1 cm/h starting at 4 cm. The action line sits 4 h to its
     * right. The lag is the time elapsed since the alert line passed the
     * recorded dilation (QA R97-33: in hours, with no ceiling at 10 cm, so
     * an arrest at 7 to 9 cm crosses the action line like any other).
     */
    private void evaluateLaborProgress(LaborEpisode episode, LaborPartographEntry entry) {
        LocalDateTime anchor = episode.getActivePhaseStartAt();
        Integer dilation = entry.getCervicalDilationCm();
        if (anchor == null || dilation == null || entry.getObservationTime() == null
            || entry.getObservationTime().isBefore(anchor)) {
            return;
        }
        double lagHours = com.example.hms.service.maternity.LaborAlertArgs.lagHours(anchor, entry.getObservationTime(), dilation);
        if (lagHours >= ACTION_LINE_LAG_HOURS) {
            entry.addAlert(LaborAlertType.LABOR_PROGRESS, LaborAlertSeverity.URGENT,
                "labor-action-line",
                alertText("labor-action-line", dilation, lagHours),
                CERVICAL_DILATION_FIELD, new Object[]{dilation, lagHours});
        } else if (lagHours > 0) {
            entry.addAlert(LaborAlertType.LABOR_PROGRESS, LaborAlertSeverity.CAUTION,
                "labor-alert-line",
                alertText("labor-alert-line", dilation, lagHours),
                CERVICAL_DILATION_FIELD, new Object[]{dilation, lagHours});
        }
    }

    /**
     * QA R101-03: when full dilatation was first charted in this labour: on this episode or on any episode it
     * continues (a transfer, an arrival without handover). The receiving team's clock is the labour's, not
     * the one that would start again at her arrival. Null while 10 cm was never recorded.
     */
    private LocalDateTime chartedFullDilationAt(LaborEpisode episode) {
        List<UUID> chain = labourChain(episode);
        return chain.isEmpty() ? null : entryRepository.fullDilationFirstObservedAtIn(chain);
    }

    /** The start of the second stage once this entry is charted: the earlier of what was charted and this entry. */
    private static LocalDateTime fullDilationAt(LocalDateTime charted, LaborPartographEntry entry) {
        Integer dilation = entry.getCervicalDilationCm();
        boolean full = dilation != null && entry.getObservationTime() != null
            && dilation >= com.example.hms.service.maternity.LaborAlertArgs.FULL_DILATION_CM;
        return full ? earlier(charted, entry.getObservationTime()) : charted;
    }

    private static LocalDateTime earlier(LocalDateTime first, LocalDateTime second) {
        if (first == null) {
            return second;
        }
        return second == null || first.isBefore(second) ? first : second;
    }

    /**
     * QA R101-03: an observation of 10 cm charted late moves the start of the second stage earlier, after the
     * observations that followed it were judged against a later start, or against none. The latest observation
     * of the episode is judged again with the new start, and raises the alert it would have raised; one that
     * already carries it is left alone, so the team is called once.
     */
    private void reassessSecondStageAfterEarlierStart(LaborEpisode episode, LaborPartographEntry charted,
                                                      LocalDateTime fullDilationAt, User documentedBy) {
        if (episode.getId() == null || charted.getObservationTime() == null) {
            return;
        }
        LaborPartographEntry latest = entryRepository.findFirstByEpisode_IdOrderByObservationTimeDesc(episode.getId())
            .orElse(null);
        if (latest == null || latest.getObservationTime() == null
            || java.util.Objects.equals(latest.getId(), charted.getId())
            || !latest.getObservationTime().isAfter(charted.getObservationTime())
            || carriesSecondStageAlert(latest)) {
            return;
        }
        evaluateSecondStage(episode, latest, fullDilationAt);
        List<com.example.hms.model.labor.LaborAlert> raised = latest.getAlerts() == null ? List.of()
            : latest.getAlerts().stream().filter(LaborServiceImpl::isSecondStageAlert).toList();
        if (raised.isEmpty()) {
            return;
        }
        // The row is managed in this transaction: its alerts (an element collection) are written at the commit.
        publishUrgentAlerts(raised, episode, documentedBy,
            com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_PARTOGRAPH, latest.getId());
    }

    private static boolean carriesSecondStageAlert(LaborPartographEntry entry) {
        return entry.getAlerts() != null && entry.getAlerts().stream().anyMatch(LaborServiceImpl::isSecondStageAlert);
    }

    private static boolean isSecondStageAlert(com.example.hms.model.labor.LaborAlert alert) {
        return alert != null && alert.getCode() != null
            && alert.getCode().startsWith(com.example.hms.service.maternity.LaborAlertArgs.SECOND_STAGE_CODE_PREFIX);
    }

    /**
     * QA R101-03: the duration of the second stage. A woman stayed at 10 cm for about 18 h with no alert: the
     * alert line stops judging at full dilatation (the first stage is over) and nothing took over. WHO Labour
     * Care Guide, user's manual (2020), second stage: alert when the second stage lasts 3 h or more in a
     * nulliparous woman, 2 h or more in a multiparous woman; parity not recorded, the stricter 2 h. URGENT, in
     * the pipeline of the action-line alert (same type, same escalation). Every observation charted from the
     * limit on raises it, whatever it records, until the birth closes the labour.
     */
    private void evaluateSecondStage(LaborEpisode episode, LaborPartographEntry entry, LocalDateTime fullDilationAt) {
        String code = com.example.hms.service.maternity.LaborAlertArgs.prolongedSecondStage(
            episode.getPara(), fullDilationAt, entry.getObservationTime()).orElse(null);
        if (code == null) {
            return;
        }
        double hours = com.example.hms.service.maternity.LaborAlertArgs.secondStageHours(fullDilationAt, entry.getObservationTime());
        double limit = com.example.hms.service.maternity.LaborAlertArgs.secondStageLimitHours(code);
        // One literal call per code: the message-key guard reads the codes from these calls.
        String sentence = switch (code) {
            case com.example.hms.service.maternity.LaborAlertArgs.SECOND_STAGE_NULLIPARA ->
                alertText("labor-second-stage-nullipara", hours, limit);
            case com.example.hms.service.maternity.LaborAlertArgs.SECOND_STAGE_MULTIPARA ->
                alertText("labor-second-stage-multipara", hours, limit);
            default -> alertText("labor-second-stage-parity-unknown", hours, limit);
        };
        entry.addAlert(LaborAlertType.LABOR_PROGRESS, LaborAlertSeverity.URGENT, code, sentence,
            CERVICAL_DILATION_FIELD, new Object[]{hours, limit});
    }

    /** Policy 2026-11-20: the one maternal rule set (setter-injected; absent, its published defaults). */
    private com.example.hms.service.vitals.MaternalEarlyWarningRules maternalRules =
        new com.example.hms.service.vitals.MaternalEarlyWarningRules();

    @org.springframework.beans.factory.annotation.Autowired
    void setMaternalRules(com.example.hms.service.vitals.MaternalEarlyWarningRules maternalRules) {
        this.maternalRules = maternalRules;
    }

    /**
     * Policy 2026-11-20 (PROVISIONAL, pending a named obstetric clinician's sign-off): the woman's alerts
     * during labour are the WHO Labour Care Guide alert values (pulse, systolic and diastolic pressure,
     * temperature), each a CAUTION that asks the midwife to assess, plus the CRADLE add-on: a severe
     * pressure (the shared rule) and a severe shock index are URGENT and page the team, a shock index in
     * the yellow range is a CAUTION. The numbers live in MaternalEarlyWarningRules, never here. Before
     * this a labouring woman's low pressure, slow pulse or low temperature raised nothing.
     */
    private void evaluateMaternalCondition(LaborPartographEntry entry) {
        Integer pulse = entry.getPulseBpm();
        Integer sys = entry.getSystolicBpMmHg();
        Integer dia = entry.getDiastolicBpMmHg();
        List<com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert> who =
            com.example.hms.service.vitals.MaternalEarlyWarning.labourAlerts(maternalRules, pulse, sys, dia,
                entry.getTemperatureCelsius());
        if (who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.TEMPERATURE_HIGH)) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-fever",
                alertText("labor-maternal-fever", entry.getTemperatureCelsius()),
                "temperatureCelsius");
        }
        if (who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.TEMPERATURE_LOW)) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-hypothermia",
                alertText("labor-maternal-hypothermia", entry.getTemperatureCelsius()),
                "temperatureCelsius");
        }
        if (who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.PULSE_HIGH)) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-tachycardia",
                alertText("labor-maternal-tachycardia", pulse),
                "pulseBpm");
        }
        if (who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.PULSE_LOW)) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-bradycardia",
                alertText("labor-maternal-bradycardia", pulse),
                "pulseBpm");
        }
        if (who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.SYSTOLIC_LOW)) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-hypotension",
                alertText("labor-maternal-hypotension", sys),
                BLOOD_PRESSURE_FIELD);
        }
        com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert shock =
            com.example.hms.service.vitals.MaternalEarlyWarning.shockAlert(maternalRules, pulse, sys);
        if (shock == com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.SEVERE_SHOCK) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.URGENT,
                "labor-maternal-severe-shock",
                alertText("labor-maternal-severe-shock", pulse, sys),
                BLOOD_PRESSURE_FIELD, new Object[]{pulse, sys});
        } else if (shock == com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.SHOCK) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-maternal-shock",
                alertText("labor-maternal-shock", pulse, sys),
                BLOOD_PRESSURE_FIELD, new Object[]{pulse, sys});
        }
        boolean severe = com.example.hms.service.vitals.SevereHypertension.isObstetricSevere(sys, dia);
        boolean mild = who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.SYSTOLIC_HIGH)
            || who.contains(com.example.hms.service.vitals.MaternalEarlyWarning.LabourAlert.DIASTOLIC_HIGH);
        if (severe) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.URGENT,
                "labor-severe-hypertension",
                alertText("labor-severe-hypertension", com.example.hms.service.maternity.LaborAlertArgs.bloodPressure(sys, dia)),
                BLOOD_PRESSURE_FIELD, com.example.hms.service.maternity.LaborAlertArgs.bloodPressure(sys, dia));
        } else if (mild) {
            entry.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION,
                "labor-hypertension",
                alertText("labor-hypertension", com.example.hms.service.maternity.LaborAlertArgs.bloodPressure(sys, dia)),
                BLOOD_PRESSURE_FIELD, com.example.hms.service.maternity.LaborAlertArgs.bloodPressure(sys, dia));
        }
    }

    /**
     * QA D215 (D162): a new birth starts a new postpartum course. Any active
     * plan from an earlier delivery at this hospital is closed, so the next
     * observation opens a fresh plan in immediate recovery instead of
     * inheriting the old one's phase, cadence and overdue state.
     */
    private void closeEarlierPostpartumPlans(LaborEpisode episode, LocalDateTime birthAt) {
        if (episode.getPatient() == null || episode.getHospital() == null) {
            return;
        }
        postpartumCarePlanRepository
            .findByPatient_IdAndHospital_IdAndActiveTrue(episode.getPatient().getId(), episode.getHospital().getId())
            .stream()
            .filter(plan -> plan.getDeliveryOccurredAt() == null || plan.getDeliveryOccurredAt().isBefore(birthAt))
            .forEach(plan -> {
                plan.markClosed(birthAt);
                postpartumCarePlanRepository.save(plan);
            });
    }

    private void evaluateDelivery(DeliveryRecord record) {
        com.example.hms.service.maternity.StillbornNeonatalAlerts.Assessment neonatal =
            stillbornNeonatalAlerts.assess(record);
        if (!neonatal.suppress()) {
            addPretermAlert(record);
        }
        evaluateBirthWeightPlausibility(record);
        Integer ebl = record.getEstimatedBloodLossMl();
        if (ebl != null && ebl >= PPH_BLOOD_LOSS_ML) {
            record.addAlert(LaborAlertType.HEMORRHAGE, LaborAlertSeverity.URGENT,
                "labor-pph",
                alertText("labor-pph", ebl),
                "estimatedBloodLossMl", new Object[]{ebl});
        }
        if (Boolean.FALSE.equals(record.getPlacentaComplete())) {
            record.addAlert(LaborAlertType.HEMORRHAGE, LaborAlertSeverity.URGENT,
                "labor-retained-placenta",
                alertText("labor-retained-placenta"),
                "placentaComplete", new Object[]{});
        }
        if (!neonatal.suppress()) {
            addApgarAlert(record);
        }
        addStillbirthAlertOnce(record);
        if (neonatal.conflict()) {
            addOutcomeConflictAlert(record);
        }
    }

    /** QA D214: a preterm birth is flagged, not silently recorded. */
    private void addPretermAlert(DeliveryRecord record) {
        Integer ga = record.getGestationalAgeWeeksAtBirth();
        if (ga != null && ga < PRETERM_WEEKS) {
            record.addAlert(LaborAlertType.GENERAL,
                ga < VERY_PRETERM_WEEKS ? LaborAlertSeverity.URGENT : LaborAlertSeverity.CAUTION,
                com.example.hms.service.maternity.StillbornNeonatalAlerts.PRETERM,
                alertText(com.example.hms.service.maternity.StillbornNeonatalAlerts.PRETERM, ga),
                "gestationalAgeWeeksAtBirth", new Object[]{ga});
        }
    }

    private void addApgarAlert(DeliveryRecord record) {
        Integer apgar5 = record.getApgarFiveMinute();
        if (apgar5 != null && apgar5 < APGAR_CRITICAL) {
            record.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.URGENT,
                com.example.hms.service.maternity.StillbornNeonatalAlerts.APGAR_CRITICAL,
                alertText(com.example.hms.service.maternity.StillbornNeonatalAlerts.APGAR_CRITICAL, apgar5),
                "apgarFiveMinute", new Object[]{apgar5});
        } else if (apgar5 != null && apgar5 < APGAR_LOW) {
            record.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.CAUTION,
                com.example.hms.service.maternity.StillbornNeonatalAlerts.APGAR_LOW,
                alertText(com.example.hms.service.maternity.StillbornNeonatalAlerts.APGAR_LOW, apgar5),
                "apgarFiveMinute", new Object[]{apgar5});
        }
    }

    /**
     * Provisional (2026-11-14): an unknown baby outcome, or a stillborn one against a recorded sign of life, is not
     * silenced: the neonatal alerts stand and the maternity team is asked to assess the outcome.
     */
    private void addOutcomeConflictAlert(DeliveryRecord record) {
        record.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.URGENT,
            com.example.hms.service.maternity.StillbornNeonatalAlerts.OUTCOME_CONFLICT_ALERT,
            alertText(com.example.hms.service.maternity.StillbornNeonatalAlerts.OUTCOME_CONFLICT_ALERT),
            "babies", new Object[]{});
    }

    /**
     * Provisional (2026-11-14): after a corrected baby outcome, the neonatal-care alerts and the outcome conflict are
     * evaluated again from the record. An alert that still applies keeps its original entry; one that no longer
     * applies leaves the record (its escalation then closes and keeps its history, ObstetricAlertCurrency); one that
     * applies again is back on the record, and is never re-notified once it was escalated (no stale replay).
     */
    private void reassessNeonatalAlerts(DeliveryRecord record) {
        java.util.Set<String> governed = new java.util.HashSet<>(com.example.hms.service.maternity.StillbornNeonatalAlerts.NEONATAL_CARE_CODES);
        governed.add(com.example.hms.service.maternity.StillbornNeonatalAlerts.OUTCOME_CONFLICT_ALERT);
        List<com.example.hms.model.labor.LaborAlert> before = record.getAlerts();
        record.setAlerts(new java.util.ArrayList<>(before.stream()
            .filter(alert -> alert.getCode() == null || !governed.contains(alert.getCode())).toList()));
        com.example.hms.service.maternity.StillbornNeonatalAlerts.Assessment neonatal = stillbornNeonatalAlerts.assess(record);
        if (!neonatal.suppress()) {
            addPretermAlert(record);
            addApgarAlert(record);
        }
        if (neonatal.conflict()) {
            addOutcomeConflictAlert(record);
        }
        List<com.example.hms.model.labor.LaborAlert> after = new java.util.ArrayList<>();
        for (com.example.hms.model.labor.LaborAlert alert : record.getAlerts()) {
            String code = alert.getCode();
            after.add(code != null && governed.contains(code)
                ? before.stream().filter(old -> code.equals(old.getCode())).findFirst().orElse(alert)
                : alert);
        }
        record.setAlerts(after);
    }

    /** QA D1714: any stillborn baby raises the stillbirth alert, mixed twins included; once per delivery. */
    private void addStillbirthAlertOnce(DeliveryRecord record) {
        if (record.stillbornOrders().length == 0
            || record.getAlerts().stream().anyMatch(alert -> com.example.hms.service.maternity.ObstetricAlertCurrency.STILLBIRTH_ALERT.equals(alert.getCode()))) {
            return;
        }
        record.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.URGENT,
            com.example.hms.service.maternity.ObstetricAlertCurrency.STILLBIRTH_ALERT,
            alertText(com.example.hms.service.maternity.ObstetricAlertCurrency.STILLBIRTH_ALERT),
            "liveBirth", new Object[]{});
    }

    /**
     * QA D797: 3,200 g at 24 weeks was recorded with only the preterm alert.
     * A weight far outside what the gestational age allows is flagged
     * (CAUTION, never a refusal: the clinician may know better, and a birth is
     * always recorded); it names both values so either can be corrected.
     */
    private void evaluateBirthWeightPlausibility(DeliveryRecord delivery) {
        Integer grams = delivery.getBirthWeightGrams();
        Integer weeks = delivery.getGestationalAgeWeeksAtBirth();
        if (grams == null || weeks == null || !isImplausibleBirthWeight(grams, weeks)) {
            return;
        }
        delivery.addAlert(LaborAlertType.GENERAL, LaborAlertSeverity.CAUTION,
            "labor-weight-implausible",
            alertText("labor-weight-implausible", grams, weeks),
            "birthWeightGrams", new Object[]{grams, weeks});
    }

    /** True when {@code grams} is outside the wide plausible band for {@code weeks} (QA D797). */
    static boolean isImplausibleBirthWeight(int grams, int weeks) {
        int index = Math.clamp((long) weeks - FIRST_WEIGHT_WEEK, 0, MEDIAN_BIRTH_WEIGHT_GRAMS.length - 1);
        int median = MEDIAN_BIRTH_WEIGHT_GRAMS[index];
        return grams > median * IMPLAUSIBLY_HEAVY_FACTOR || grams < median * IMPLAUSIBLY_LIGHT_FACTOR;
    }

    private LaborOutcome deriveOutcome(DeliveryRecord record) {
        if (!record.isLiveBirth()) {
            return LaborOutcome.STILLBIRTH;
        }
        DeliveryMode mode = record.getDeliveryMode();
        if (mode == null) {
            return LaborOutcome.UNDETERMINED;
        }
        return switch (mode) {
            case SPONTANEOUS_VAGINAL -> LaborOutcome.VAGINAL_DELIVERY;
            case VACUUM_EXTRACTION, FORCEPS, ASSISTED_BREECH -> LaborOutcome.ASSISTED_VAGINAL_DELIVERY;
            case CAESAREAN_ELECTIVE, CAESAREAN_EMERGENCY -> LaborOutcome.CAESAREAN_SECTION;
        };
    }

    /* ═══════════════════════ Resolvers (house pattern) ═══════════════════════ */

    /**
     * QA D1631: the reads of one episode follow the same rule as the list
     * ({@link #getEpisodes}): an episode of a hospital the caller may read for
     * this patient (RecordAccessPolicy) is readable, and the foreign read is
     * accounted. The list showed hospital B's episode at A, and its partograph
     * and delivery then answered 404. Writes stay on {@link #loadEpisode}: the
     * acting hospital's own episodes only.
     */
    private LaborEpisode loadEpisodeForRead(UUID patientId, UUID episodeId, UUID hospitalId) {
        if (hospitalId == null) {
            return loadEpisode(patientId, episodeId, null);
        }
        java.util.Optional<LaborEpisode> own = episodeRepository.findByIdAndHospital_Id(episodeId, hospitalId);
        if (own.isPresent()) {
            return loadEpisode(patientId, episodeId, hospitalId);
        }
        Objects.requireNonNull(patientId, PATIENT_ID_REQUIRED);
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        LaborEpisode found = episodeRepository.findById(episodeId)
            .filter(e -> e.getPatient() != null && patientId.equals(e.getPatient().getId()))
            .orElseThrow(() -> new ResourceNotFoundException("labor.episode.notFound", episodeId));
        if (found.getHospital() == null || readable == null || !readable.contains(found.getHospital().getId())) {
            // Labour transfer (user decision, 2026-11-12): the episode B handed to
            // this hospital, and only that one, stays readable here.
            if (!isHandedOverTo(found, hospitalId)) {
                throw new ResourceNotFoundException("labor.episode.notFound", episodeId);
            }
            reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(
                    java.util.Collections.singletonList(CrossHospitalReachRecorder.hospitalIdOf(found.getHospital())),
                    hospitalId),
                HANDOVER_READ);
            return found;
        }
        LaborEpisode episode = found;
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(
                java.util.Collections.singletonList(CrossHospitalReachRecorder.hospitalIdOf(episode.getHospital())),
                hospitalId),
            "Cross-hospital labour episode read on the treatment relationship");
        return episode;
    }

    private LaborEpisode loadEpisode(UUID patientId, UUID episodeId, UUID hospitalId) {
        Objects.requireNonNull(patientId, PATIENT_ID_REQUIRED);
        Objects.requireNonNull(episodeId, "episodeId is required");
        // ── Tenant isolation: scoped callers go through id + hospital; a
        // cross-tenant episode reads as not-found. Null scope = super-admin. ──
        LaborEpisode episode = (hospitalId != null
            ? episodeRepository.findByIdAndHospital_Id(episodeId, hospitalId)
            : episodeRepository.findById(episodeId))
            .orElseThrow(() -> new ResourceNotFoundException("labor.episode.notFound", episodeId));
        if (episode.getPatient() == null || !patientId.equals(episode.getPatient().getId())) {
            throw new ResourceNotFoundException("labor.episode.notFound", episodeId);
        }
        return episode;
    }

    private PatientHospitalRegistration resolveRegistration(UUID registrationId) {
        if (registrationId == null) {
            return null;
        }
        PatientHospitalRegistration registration = registrationRepository.findById(registrationId)
            .orElseThrow(() -> new ResourceNotFoundException("registration.notFound", registrationId));
        // QA r5 tenancy sweep: another hospital's row answers as unknown.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(registration.getHospital(), "registration.notFound", registrationId);
        return registration;
    }

    private Hospital resolveHospital(PatientHospitalRegistration registration, UUID requestedHospitalId) {
        if (requestedHospitalId != null) {
            return hospitalRepository.findClinicalById(requestedHospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", requestedHospitalId));
        }
        if (registration != null && registration.getHospital() != null) {
            return registration.getHospital();
        }
        throw new BusinessException("maternity.labor.hospitalRequiredToRecord");
    }

    /**
     * QA D629: the maternity screen sends no admitting or delivering staff id,
     * so admittedByStaffName and deliveredByStaffName were always null. With
     * none named, the clinician recording it is the one who admitted or
     * delivered: the caller's staff record at the record's hospital.
     */
    private Staff resolveStaffOrCaller(UUID staffId, Hospital hospital, UUID recorderUserId) {
        if (staffId != null) {
            return resolveStaff(staffId, hospital);
        }
        return callerStaffAt(hospital, recorderUserId);
    }

    private Staff callerStaffAt(Hospital hospital, UUID recorderUserId) {
        if (recorderUserId == null || hospital == null || hospital.getId() == null) {
            return null;
        }
        return staffRepository.findByUserIdAndHospitalId(recorderUserId, hospital.getId()).orElse(null);
    }

    private Staff resolveStaff(UUID staffId, Hospital hospital) {
        if (staffId == null) {
            return null;
        }
        Staff staff = staffRepository.findById(staffId)
            .orElseThrow(() -> new ResourceNotFoundException("staff.notFound", staffId));
        if (hospital != null && staff.getHospital() != null
            && !hospital.getId().equals(staff.getHospital().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("recordedByStaffId", "maternity.recorder.hospitalMismatch");
        }
        return staff;
    }

    private User resolveUser(UUID userId) {
        if (userId == null) {
            return null;
        }
        return userRepository.findById(userId).orElse(null);
    }

    /**
     * Gestational age at admission: explicit value wins; otherwise derived
     * from the current maternal history's EDD (40 weeks minus time to EDD),
     * or, when only the LMP was recorded (QA D162), from the LMP's due date.
     */
    private Integer resolveGestationalAgeWeeks(Integer requested, MaternalHistory history) {
        if (requested != null) {
            return requested;
        }
        if (history == null) {
            return null;
        }
        LocalDate edd = history.getEstimatedDueDate();
        if (edd == null && GestationalDating.isPlausibleCurrentLmp(history.getLastMenstrualPeriod(), LocalDate.now())) {
            edd = GestationalDating.dueDateFromLmp(history.getLastMenstrualPeriod(),
                history.getMenstrualCycleLengthDays());
        }
        if (edd == null) {
            return null;
        }
        long daysToEdd = ChronoUnit.DAYS.between(LocalDate.now(), edd);
        long weeks = TERM_WEEKS - Math.round(daysToEdd / 7.0);
        if (weeks < 20 || weeks > 45) {
            return null; // implausible — leave blank rather than mislead
        }
        return (int) weeks;
    }

    /**
     * QA D172 (D61/D121): alert text is rendered from the message bundle in the
     * staff locale, not composed in English in code. It is what the notices and
     * the in-basket title store. QA D1427: a reader of the alert never reads this
     * copy; LaborMapper renders the sentence in the reader's language.
     */
    private String alertText(String code, Object... args) {
        return messageSource.getMessage("labor.alert.msg." + code, args, NotificationLocales.STAFF);
    }

    /**
     * URGENT alerts notify the documenting clinician (best-effort, house
     * policy) and, QA D605, the hospital's on-call team, with escalation until
     * someone else acknowledges. The team is notified even when the
     * documenter is unknown.
     */
    private void publishUrgentAlerts(List<com.example.hms.model.labor.LaborAlert> alerts,
                                     LaborEpisode episode, User documentedBy, String sourceType, UUID sourceId) {
        if (alerts == null || alerts.isEmpty()) {
            return;
        }
        boolean notifyDocumenter = documentedBy != null && documentedBy.getUsername() != null;
        // The documenter reads the notice in her language (QA D665); the escalation
        // row stores the staff-locale text, so the arg keeps the fallback as a key.
        Object patientArg = episode.getPatient() != null
            ? episode.getPatient().getFullName()
            : NotificationLocalizer.key("patient.fallback.generic");
        alerts.stream()
            .filter(alert -> alert.getSeverity() == LaborAlertSeverity.URGENT)
            .forEach(alert -> publishUrgentAlert(alert, episode, documentedBy, sourceType, sourceId,
                patientArg, notifyDocumenter));
    }

    /** The documenting clinician's own notice, in her language (QA D665). Never throws. */
    private void notifyDocumenter(com.example.hms.model.labor.LaborAlert alert, User documentedBy, Object patientArg, String messageKey, List<Object> messageArgs) {
        // QA D172 (D61/D121): the type is a translated label, never the raw enum.
        Object typeKey = alert.getType() == null ? ""
            : NotificationLocalizer.key("labor.alert.type." + alert.getType().name());
        try {
            notificationService.createNotification("labor.alert.notification",
                new Object[]{typeKey, patientArg,
                    com.example.hms.service.maternity.ObstetricAlertEscalationWorker.alertMessageArg(
                        messageKey, messageArgs, alert.getMessage())}, documentedBy.getUsername(), "MATERNITY_ALERT");
        } catch (RuntimeException ex) {
            log.warn("Failed to create labor alert notification: {}", ex.getMessage());
        }
    }

    private void publishUrgentAlert(com.example.hms.model.labor.LaborAlert alert, LaborEpisode episode,
                                    User documentedBy, String sourceType, UUID sourceId,
                                    Object patientArg, boolean notifyDocumenter) {
        // QA D665: the alert sentence travels as its key and arguments (no key when
        // the arguments are not in memory: the stored sentence is used instead).
        String messageKey = alert.getCode() == null || alert.getMessageArgs() == null
            ? null : "labor.alert.msg." + alert.getCode();
        List<Object> messageArgs = messageKey == null ? null : NotificationLocalizer.storable(alert.getMessageArgs());
        if (notifyDocumenter) {
            notifyDocumenter(alert, documentedBy, patientArg, messageKey, messageArgs);
        }
        if (obstetricAlertEscalation != null && episode.getHospital() != null && episode.getPatient() != null) {
            // Stored on the escalation row: staff-locale text (the worker re-keys its notifications).
            java.util.Locale locale = NotificationLocales.STAFF;
            String patientName = episode.getPatient().getFullName();
            String typeLabel = alert.getType() == null ? ""
                : messageSource.getMessage("labor.alert.type." + alert.getType().name(), null, locale);
            String message = messageSource.getMessage("labor.alert.notification",
                new Object[]{typeLabel, patientName, alert.getMessage()}, locale);
            obstetricAlertEscalation.raiseAfterCommit(
                new com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert(
                    episode.getHospital().getId(), episode.getPatient().getId(), patientName,
                    sourceType, sourceId, alert.getType() == null ? null : alert.getType().name(),
                    typeLabel, alert.getMessage(),
                    documentedBy == null ? null : documentedBy.getId(), message, messageKey, messageArgs));
        }
    }
}
