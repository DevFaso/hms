package com.example.hms.service.impl;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.FiveRightsCheck;
import com.example.hms.enums.FiveRightsStatus;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Announcement;
import com.example.hms.model.Admission;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.LabOrder;
import com.example.hms.model.MedicationAdministrationRecord;
import com.example.hms.model.Notification;
import com.example.hms.model.NurseHandoff;
import com.example.hms.model.NursingNote;
import com.example.hms.model.NursingNoteTemplate;
import com.example.hms.model.NursingTask;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientAllergy;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.User;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.nurse.MarVerificationRequestDTO;
import com.example.hms.payload.dto.nurse.MarVerificationResponseDTO;
import com.example.hms.payload.dto.nurse.NurseAdmissionSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseAnnouncementDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseCareNoteResponseDTO;
import com.example.hms.payload.dto.nurse.NurseDashboardSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseFlowBoardDTO;
import com.example.hms.payload.dto.nurse.NurseFlowPatientCardDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseHandoffSummaryDTO;
import com.example.hms.payload.dto.nurse.NurseInboxItemDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationAdministrationRequestDTO;
import com.example.hms.payload.dto.nurse.MarDoseHistoryDTO;
import com.example.hms.payload.dto.nurse.NurseMedicationTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseOrderTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCompleteRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskCreateRequestDTO;
import com.example.hms.payload.dto.nurse.NurseTaskItemDTO;
import com.example.hms.payload.dto.nurse.NurseVitalCaptureRequestDTO;
import com.example.hms.payload.dto.nurse.NurseVitalTaskResponseDTO;
import com.example.hms.payload.dto.nurse.NurseWorkboardPatientDTO;
import com.example.hms.persistence.JpaProxyUtils;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.utility.NewsScoreCalculator;
import com.example.hms.repository.AnnouncementRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.NurseHandoffRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.MedicationAdministrationRecordRepository;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.NursingNoteRepository;
import com.example.hms.repository.NursingTaskRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.NurseDashboardService;
import com.example.hms.service.NurseTaskService;
import com.example.hms.service.emar.FiveRightsVerificationResult;
import com.example.hms.service.emar.FiveRightsVerificationService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import jakarta.persistence.EntityNotFoundException;

/**
 * Implementation of NurseTaskService.
 * <p>
 * Every queue is backed by real data: vitals, MAR, and announcements query
 * their own tables; the order queue is derived from pending lab/imaging/
 * procedure orders; handoffs are persisted {@link NurseHandoff} SBAR records
 * (P0 #1 — the previous synthetic order/handoff generators are gone).
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
@ProvisionalRule(ClinicalRuleSetKey.ROUTINE_VITALS_INTERVAL)
public class NurseTaskServiceImpl implements NurseTaskService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_RECIPIENT_USER_ID = "recipientUserId";

    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String PATIENT_NOT_FOUND_KEY = "patient.notFound";
    /** QA D1225: how many closed doses a MAR row carries back to the nurse. */
    private static final int DOSE_HISTORY_LIMIT = 5;
    /** QA D1295: the inbox's read history, newest first (the id breaks a tie). */
    public static final org.springframework.data.domain.Sort INBOX_NEWEST_FIRST =
        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "createdAt", "id");


    /* ── Constants ────────────────────────────────────────────────────── */

    /**
     * User decision (round 33): routine vitals for a stable inpatient are due
     * every 2 hours, whatever look-ahead a reader asks for. A NEWS2 band shortens
     * the interval (News2EscalationService.observationInterval).
     */
    private static final Duration ROUTINE_VITALS_INTERVAL = Duration.ofHours(2);
    private static final int DEFAULT_LIMIT = 6;
    private static final int MAX_LIMIT = 20;
    /** QA D1255: the MAR list's order, soonest due first, a finished course last. */
    private static final Comparator<NurseMedicationTaskResponseDTO> BY_DUE_TIME = Comparator.comparing(
        NurseMedicationTaskResponseDTO::getDueTime, Comparator.nullsLast(Comparator.naturalOrder()));

    // The vitals-round type (vitalTaskType on the portal), not an order priority:
    // PRIORITY_ROUTINE below holds the same wire value for a different vocabulary.
    private static final String VITALS_ROUND_ROUTINE = "ROUTINE";
    private static final String VITALS_ROUND_FULL_SET = "FULL_SET";
    private static final String VITALS_ROUND_NEWS2_HIGH = "NEWS2_HIGH";
    private static final String VITALS_ROUND_NEWS2_MEDIUM = "NEWS2_MEDIUM";
    /** Policy 2026-11-20 (provisional): the rounds the maternal early warning shortens. */
    private static final String VITALS_ROUND_MEWS_HIGH = "MEWS_HIGH";
    private static final String VITALS_ROUND_MEWS_MEDIUM = "MEWS_MEDIUM";
    private static final String VITALS_ROUND_MEWS_LOW_MEDIUM = "MEWS_LOW_MEDIUM";
    private static final String ORDER_TYPE_LAB = "LAB";
    private static final String ORDER_TYPE_IMAGING = "IMAGING";
    private static final String ORDER_TYPE_PROCEDURE = "PROCEDURE";
    /**
     * QA D235: the handoff types the nurse station offers: one list, the
     * request's (QA D1371: refused at the edge with the other fields).
     */
    static final Set<String> HANDOFF_DIRECTIONS = NurseHandoffCreateRequestDTO.DIRECTIONS;
    private static final String STATUS_OVERDUE = "OVERDUE";
    private static final String STATUS_DUE = "DUE";
    /**
     * QA D949: the next dose exists but its slot is more than the early
     * window away (tomorrow's dose of a daily order). Not due, not counted.
     */
    private static final String STATUS_UPCOMING = "UPCOMING";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_PENDING = "PENDING";
    /** Never a row status: how {@link #countedMarStatus} tells a tile an as-needed order apart (QA D1402). */
    private static final String STATUS_AS_NEEDED = "AS_NEEDED";
    /** How far before now a new task may be dated (a shift's worth of back-entry). */
    static final java.time.Duration TASK_DUE_BACKDATE_LIMIT = java.time.Duration.ofHours(12);
    private static final String MSG_PATIENT_NOT_FOUND = "Patient not found: ";
    private static final String MSG_HOSPITAL_NOT_FOUND = "Hospital not found: ";
    private static final String DEFAULT_PATIENT_NAME = "Patient";
    private static final String DEFAULT_ADMINISTRATION_STATUS = "GIVEN";
    private static final String ADMISSION_OWNER = "Admission";
    private static final String ASSOCIATION_PATIENT = "patient";
    private static final String ASSOCIATION_DEPARTMENT = "department";
    private static final String PRIORITY_ROUTINE = "ROUTINE";

    /** How many pending handoff rows to scan when filtering by assignee. */
    private static final int HANDOFF_SCAN_PAGE = 100;

    /** Lab orders where the specimen has not been collected yet — nursing action. */
    private static final Set<LabOrderStatus> NURSE_ACTION_LAB_STATUSES =
        Set.of(LabOrderStatus.ORDERED, LabOrderStatus.PENDING);
    /** Imaging orders still in the prep phase (NPO, consent, transport). */
    private static final List<ImagingOrderStatus> NURSE_ACTION_IMAGING_STATUSES =
        List.of(ImagingOrderStatus.ORDERED, ImagingOrderStatus.PENDING_AUTHORIZATION, ImagingOrderStatus.SCHEDULED);
    /** Procedure orders not yet under way — consent, site marking, pre-op prep. */
    private static final Set<ProcedureOrderStatus> NURSE_ACTION_PROCEDURE_STATUSES =
        Set.of(ProcedureOrderStatus.ORDERED, ProcedureOrderStatus.SCHEDULED,
            ProcedureOrderStatus.PRE_OP_CLEARANCE_PENDING);

    /** Statuses accepted on the administer endpoint. */
    private static final Set<String> SUPPORTED_ADMINISTRATION_STATUSES = Set.of(
        DEFAULT_ADMINISTRATION_STATUS, "HELD", "REFUSED", "MISSED"
    );

    private static final String MEDICATION_TASK_FIELD = "medicationTaskId";
    private static final String GIVEN_BEFORE_HOLD_FIELD = "givenBeforeHoldAt";
    /**
     * The statuses an order can be on the MAR in: every order that stands, the
     * pharmacy's supply statuses included (QA D3941: supplying an order is not
     * giving it). Never a status list of its own ({@code MarSupplyGuardTest}).
     */
    private static final Set<PrescriptionStatus> ACTIVE_RX_STATUSES = com.example.hms.service.emar.MarWardReader.ON_MAR_STATUSES;

    /* ── Dependencies ─────────────────────────────────────────────────── */

    /**
     * QA D3901: the laboratory's confirmed group beside the typed one. Optional for the hand-built services of the
     * unit tests (they get the declared group alone); in the application the bean always exists.
     */
    private com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBloodGroupStatus(com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus) {
        this.bloodGroupStatus = bloodGroupStatus;
    }

    /** CR-03: the documented paracetamol exposure at a dose; absent in unit tests built by hand. */
    private com.example.hms.service.emar.ParacetamolExposureCheck exposureCheck;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExposureCheck(com.example.hms.service.emar.ParacetamolExposureCheck exposureCheck) {
        this.exposureCheck = exposureCheck;
    }

    /** QA D1563: the allergy check at the dose. Always wired in the application (a required setter). */
    private com.example.hms.service.allergy.CurrentAllergyRecheck allergyCheck;

    @org.springframework.beans.factory.annotation.Autowired
    public void setAllergyCheck(com.example.hms.service.allergy.CurrentAllergyRecheck allergyCheck) {
        this.allergyCheck = allergyCheck;
    }

    /** Owner decision 2026-12-24: the strength conflict at the bedside; absent only in a service built by hand. */
    private com.example.hms.service.emar.StrengthConflictAtBedside strengthConflict;

    @org.springframework.beans.factory.annotation.Autowired
    public void setStrengthConflict(com.example.hms.service.emar.StrengthConflictAtBedside strengthConflict) {
        this.strengthConflict = strengthConflict;
    }

    /**
     * The allergy check; a service built by hand (unit tests) still checks, on the allergies alone,
     * without the catalogue or the audit. Never no check.
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck allergyCheck() {
        if (allergyCheck == null) {
            allergyCheck = new com.example.hms.service.allergy.CurrentAllergyRecheck(patientAllergyRepository, null, null);
        }
        return allergyCheck;
    }

    private final NurseDashboardService nurseDashboardService;
    private final PrescriptionRepository prescriptionRepository;
    private final MedicationAdministrationRecordRepository marRepository;
    private final PatientVitalSignRepository vitalSignRepository;
    private final AnnouncementRepository announcementRepository;
    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final AdmissionRepository admissionRepository;
    private final EncounterRepository encounterRepository;
    private final PatientRepository patientRepository;
    private final NursingTaskRepository nursingTaskRepository;
    private final NursingNoteRepository nursingNoteRepository;
    private final com.example.hms.service.pharmacy.PharmacistVerificationService
        pharmacistVerificationService;
    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final NurseHandoffRepository nurseHandoffRepository;
    private final LabOrderRepository labOrderRepository;
    private final ImagingOrderRepository imagingOrderRepository;
    private final ProcedureOrderRepository procedureOrderRepository;
    private final FiveRightsVerificationService fiveRightsVerificationService;
    private final ObjectMapper objectMapper;
    /** QA D1564: the one judgement of a vital set, newborns included. */
    private final com.example.hms.service.vitals.VitalSignJudgement vitalSignJudgement;
    private final com.example.hms.service.support.DischargedPatientGuard dischargedPatientGuard;
    private final com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    /** QA D799: the eMAR row and the bedside verify carry the cross-reactivity advisory. */
    private final com.example.hms.repository.PatientAllergyRepository patientAllergyRepository;
    /** QA D922 (decision 2026-10-28): the second clinician who witnesses a controlled dose. */
    private final com.example.hms.service.emar.ControlledAdministrationWitness controlledAdministrationWitness;
    /** QA D1286: an inbox item is read in the nurse's language, rendered from its stored key. */
    private final com.example.hms.service.i18n.NotificationLocalizer notificationLocalizer;
    /** QA D1314: the ward's lists read the ward at once. */
    private final com.example.hms.service.emar.MarWardReader marWardReader;

    /** QA D776: the roles a patient can be handed over to. */
    static final Set<String> HANDOFF_RECIPIENT_ROLE_CODES = Set.of("ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_DOCTOR");
    /** QA R117: the notice of a handoff to the colleague who takes the patient; its reference is the handoff. */
    public static final String HANDOFF_REFERENCE_TYPE = "NURSE_HANDOFF";
    static final String HANDOFF_TITLE_KEY = "nurse.handoff.notice.inBasketTitle";
    static final String HANDOFF_BODY_KEY = "nurse.handoff.notice.inBasketBody";

    /** After the commit, in the In-Basket and the bell; null in a hand-built unit test. */
    private com.example.hms.service.support.StaffNoticeDelivery staffNotices;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStaffNotices(com.example.hms.service.support.StaffNoticeDelivery staffNotices) {
        this.staffNotices = staffNotices;
    }

    /** Who hands over which patient, to whoever takes them: nothing of what the handoff says. */
    private void tellRecipient(NurseHandoff handoff) {
        if (staffNotices == null || handoff.getId() == null) {
            return;
        }
        userRepository.findById(handoff.getRecipientUserId()).map(com.example.hms.service.support.StaffNoticeDelivery.Reader::of).ifPresent(recipient -> {
            String patientName = Objects.requireNonNullElse(handoff.getPatient().getFullName(), "");
            var notice = new com.example.hms.service.support.StaffNoticeDelivery.Notice(handoff.getHospital().getId(),
                HANDOFF_REFERENCE_TYPE, handoff.getId(), com.example.hms.enums.InBasketItemType.TASK,
                com.example.hms.enums.InBasketPriority.NORMAL, HANDOFF_TITLE_KEY, HANDOFF_BODY_KEY,
                List.of(patientName, Objects.requireNonNullElse(handoff.getCreatedByName(), "")),
                new com.example.hms.service.support.StaffNoticeDelivery.About(handoff.getPatient().getId(), patientName, null));
            staffNotices.afterCommit(notice, List.of(recipient));
        });
    }

    /* ── Inner record ─────────────────────────────────────────────────── */

    private record PatientContext(UUID patientId, String displayName) {
    }

    /* ═══════════════════════════════════════════════════════════════════
       Vitals — queries real PatientVitalSign to find patients needing checks
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseVitalTaskResponseDTO> getDueVitals(UUID nurseUserId, UUID hospitalId, Duration window) {
        List<NurseVitalTaskResponseDTO> tasks = dueVitalRounds(
            resolvePatientContexts(nurseUserId, hospitalId), hospitalId, normalizeWindow(window), LocalDateTime.now());

        // QA D1255 class: every admitted patient's round, soonest first; the
        // list was cut at 20 rows for the whole hospital.
        tasks.sort(Comparator.comparing(NurseVitalTaskResponseDTO::getDueTime));
        return tasks;
    }

    /**
     * QA D1402: the one rule of "vitals due", read by the list and by the
     * tile of the same name. The tile had its own (no set in the last four
     * hours), so a patient on a NEWS2-shortened interval was overdue in the
     * list and absent from the tile: 30 against 34 at the same moment.
     */
    private List<NurseVitalTaskResponseDTO> dueVitalRounds(List<PatientContext> patients, UUID hospitalId,
                                                           Duration effectiveWindow, LocalDateTime now) {
        // QA D220: vitals rounds are for patients in a bed here — not for a
        // discharged stay or an outpatient the nurse's list also carries.
        java.util.Map<UUID, Admission> stays = activeStaysByPatient(hospitalId);
        List<PatientContext> inBed = patients.stream()
            .filter(ctx -> ctx.patientId() != null && stays.containsKey(ctx.patientId()))
            .toList();
        // QA D1181 class: the most recent observation set here (a weight alone
        // is not a vitals round and does not restart its clock). QA D1314: read for the ward at once.
        java.util.Map<UUID, PatientVitalSign> latest = marWardReader.latestObservationSets(hospitalId,
            inBed.stream().map(PatientContext::patientId).toList());
        ObstetricWard obstetric = obstetricPatientIds(hospitalId, inBed.stream().map(PatientContext::patientId).toList(), now);
        List<NurseVitalTaskResponseDTO> tasks = new ArrayList<>();
        for (PatientContext ctx : inBed) {
            Admission stay = stays.get(ctx.patientId());
            NurseVitalTaskResponseDTO task = vitalTaskFor(ctx, hospitalId, now, effectiveWindow,
                Optional.ofNullable(latest.get(ctx.patientId())), obstetric,
                stay == null ? null : stay.getAdmissionDateTime());
            if (task != null) {
                tasks.add(task);
            }
        }
        return tasks;
    }

    /**
     * Review of #1237 (High), batched for the ward reads (D1314): the patients of this read in labour here or
     * delivered here within the postpartum window, in one query. NEWS2 is not validated for them.
     */
    private ObstetricWard obstetricPatientIds(UUID hospitalId, List<UUID> patientIds, LocalDateTime now) {
        if (hospitalId == null || patientIds.isEmpty() || laborEpisodeRepository == null) {
            return ObstetricWard.NONE;
        }
        Set<UUID> ids = new java.util.HashSet<>(laborEpisodeRepository.obstetricPatientIdsAt(patientIds, hospitalId,
            com.example.hms.enums.LaborStatus.ACTIVE,
            now.toLocalDate().minusDays(com.example.hms.service.vitals.SevereHypertension.POSTPARTUM_DAYS).atStartOfDay()));
        // Policy 2026-11-20 (provisional): with the maternal early warning on, the women a maternal history
        // dates as pregnant now are under it too, and a postpartum woman's birth sets her pulse table. Two
        // more queries for the whole ward (MaternalWardScope), never one per patient.
        java.util.Map<UUID, LocalDateTime> births = maternalEarlyWarning != null && maternalEarlyWarning.enabled()
            && maternalWardScope != null ? maternalWardScope.extend(ids, hospitalId, patientIds, now) : java.util.Map.of();
        return new ObstetricWard(ids, births == null ? java.util.Map.of() : births);
    }

    /** The patients of a ward read under the maternal rules, and the birth of each one still postpartum. */
    private record ObstetricWard(Set<UUID> ids, java.util.Map<UUID, LocalDateTime> births) {
        static final ObstetricWard NONE = new ObstetricWard(Set.of(), java.util.Map.of());

        boolean contains(UUID patientId) {
            return ids.contains(patientId);
        }
    }

    /** Policy 2026-11-20: the maternal early warning and its ward batch (setter-injected; absent, as before). */
    private com.example.hms.service.vitals.MaternalEarlyWarningService maternalEarlyWarning;
    private com.example.hms.service.vitals.MaternalWardScope maternalWardScope;

    @org.springframework.beans.factory.annotation.Autowired
    void setMaternalEarlyWarning(com.example.hms.service.vitals.MaternalEarlyWarningService maternalEarlyWarning,
                                 com.example.hms.service.vitals.MaternalWardScope maternalWardScope) {
        this.maternalEarlyWarning = maternalEarlyWarning;
        this.maternalWardScope = maternalWardScope;
    }

    /** Review of #1237: the ward reads the labour episodes for the NEWS2 applicability (setter-injected). */
    private com.example.hms.repository.LaborEpisodeRepository laborEpisodeRepository;

    @org.springframework.beans.factory.annotation.Autowired
    void setLaborEpisodeRepository(com.example.hms.repository.LaborEpisodeRepository laborEpisodeRepository) {
        this.laborEpisodeRepository = laborEpisodeRepository;
    }

    /**
     * The vitals round of one admitted patient, or {@code null} when none falls in the window.
     * {@code admittedAt} is the start of the current stay (null when unknown).
     */
    private NurseVitalTaskResponseDTO vitalTaskFor(PatientContext ctx, UUID hospitalId, LocalDateTime now,
                                                   Duration effectiveWindow, Optional<PatientVitalSign> last,
                                                   ObstetricWard obstetric, LocalDateTime admittedAt) {
        if (last.isEmpty() || last.get().getRecordedAt() == null) {
            // No vitals ever recorded: the first set was due on admission (QA D6008). The fixed "30 min ago"
            // sorted a patient never measured in eleven days after every round a few hours late.
            return vitalTask(ctx, hospitalId, firstSetDue(admittedAt, now), new RoundWindow(now, effectiveWindow),
                null, true, null);
        }
        if (underMaternalWarning(ctx.patientId(), obstetric)) {
            return maternalVitalTask(ctx, hospitalId, now, effectiveWindow, last.get(), obstetric);
        }
        // QA D207: the NEWS2 band of the last set shortens the interval.
        // QA D518: the adult score does not set a child's interval.
        NewsScoreCalculator.NewsScoreResult news =
            NewsScoreCalculator.applies(last.get()) ? NewsScoreCalculator.score(last.get()) : null;
        // observationInterval never returns more than the routine interval: a score only shortens a round.
        LocalDateTime dueTime = last.get().getRecordedAt().plus(
            com.example.hms.service.vitals.News2EscalationService.observationInterval(news, ROUTINE_VITALS_INTERVAL));
        // Review of #1237 (High): NEWS2 is not validated in labour, after a birth or for a newborn. It may
        // still shorten the round (a safety net) but its number is never shown as reassurance.
        com.example.hms.model.Patient patient = last.get().getPatient();
        boolean scoreShown = !obstetric.contains(ctx.patientId()) && (patient == null
            || !com.example.hms.service.vitals.VitalSignJudgement.isNewborn(patient.getDateOfBirth(),
                last.get().getRecordedAt()));
        return vitalTask(ctx, hospitalId, dueTime, new RoundWindow(now, effectiveWindow), news, scoreShown, null);
    }

    /** When a round is read, and how far ahead the list looks. */
    private record RoundWindow(LocalDateTime now, Duration lookAhead) {
    }

    /** The maternal early warning sets this patient's round: she is under the obstetric scope, and it is on. */
    private boolean underMaternalWarning(UUID patientId, ObstetricWard obstetric) {
        return obstetric.contains(patientId) && maternalEarlyWarning != null && maternalEarlyWarning.enabled();
    }

    /**
     * Policy 2026-11-20 (provisional): a pregnant or postpartum woman's round follows the level of concern
     * of her maternal early warning (30 min with a concern or at low-medium, 15 min above); NEWS2 is not
     * validated for her and neither sets her round nor is shown.
     */
    private NurseVitalTaskResponseDTO maternalVitalTask(PatientContext ctx, UUID hospitalId, LocalDateTime now,
                                                        Duration effectiveWindow, PatientVitalSign last,
                                                        ObstetricWard obstetric) {
        com.example.hms.service.vitals.MaternalEarlyWarningRules rules = maternalEarlyWarning.rules();
        com.example.hms.service.vitals.MaternalEarlyWarning.Score mews =
            com.example.hms.service.vitals.MaternalEarlyWarning.score(rules, last,
                com.example.hms.service.vitals.MaternalEarlyWarning.postBirthPulse(rules,
                    obstetric.births().get(ctx.patientId()), last.getRecordedAt()));
        LocalDateTime dueTime = last.getRecordedAt().plus(com.example.hms.service.vitals.MaternalEarlyWarning
            .observationInterval(rules, mews, ROUTINE_VITALS_INTERVAL));
        return vitalTask(ctx, hospitalId, dueTime, new RoundWindow(now, effectiveWindow), null, false, mews);
    }

    /**
     * The round as the list reads it, or {@code null} when it is neither overdue nor inside the look-ahead
     * (the look-ahead was also the routine interval, so nearly every admitted patient was due). With a
     * maternal score the round is named after it; a set with nothing to score (a weight alone) carries none.
     */
    private static NurseVitalTaskResponseDTO vitalTask(PatientContext ctx, UUID hospitalId, LocalDateTime dueTime,
                                                       RoundWindow window,
                                                       NewsScoreCalculator.NewsScoreResult news, boolean scoreShown,
                                                       com.example.hms.service.vitals.MaternalEarlyWarning.Score mews) {
        boolean overdue = dueTime.isBefore(window.now());
        if (!overdue && !dueTime.isBefore(window.now().plus(window.lookAhead()))) {
            return null;
        }
        boolean maternalScored = mews != null && !mews.empty();
        return NurseVitalTaskResponseDTO.builder()
            .id(UUID.nameUUIDFromBytes((ctx.patientId() + ":VITAL:" + hospitalId).getBytes()))
            .patientId(ctx.patientId())
            .patientName(ctx.displayName())
            .type(mews != null ? maternalRoundType(mews, overdue) : vitalsRoundType(news, overdue))
            .dueTime(dueTime)
            .overdue(overdue)
            .news2Score(news != null && scoreShown ? news.total() : null)
            .mewsScore(maternalScored ? mews.total() : null)
            .mewsTier(maternalScored ? mews.responseTier().name() : null)
            .build();
    }

    /* ═══════════════════════════════════════════════════════════════════
       Medication Administration Record (MAR) — backed by Prescription table
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseMedicationTaskResponseDTO> getMedicationTasks(UUID nurseUserId, UUID hospitalId, String statusFilter) {
        List<PatientContext> patients = resolvePatientContexts(nurseUserId, hospitalId);
        LocalDateTime now = LocalDateTime.now();

        // QA D514: the eMAR is the ward's dose list. It listed the take-home
        // prescriptions of outpatients nobody admitted as due doses.
        java.util.Map<UUID, Admission> admitted = activeStaysByPatient(hospitalId);
        WardOrders ward = readWardOrders(patientIdsOf(patients), hospitalId, admitted);
        List<NurseMedicationTaskResponseDTO> tasks = new ArrayList<>();
        for (PatientContext ctx : patients) {
            tasks.addAll(buildMedicationTasksForPatient(ctx, statusFilter, now, ward));
        }
        withAllergyAdvisories(tasks, ward, hospitalId);
        withStrengthConflicts(tasks, ward);
        List<MedicationAdministrationRecord> listedRows = new ArrayList<>();
        ward.doseRows().values().forEach(listedRows::addAll);
        withStrengthAcknowledgements(tasks, listedRows, hospitalId, null);

        // QA D1255: every active order of the scope, soonest due first (a
        // finished course, with no due time, last). The list was cut at 20 rows
        // for the whole hospital, before any sort, so active orders vanished.
        tasks.sort(BY_DUE_TIME);
        return tasks;
    }

    /**
     * QA D1314: everything the MAR's rows read for a whole ward, in one go:
     * the orders, their discharged stays, their dose rows and which of them are
     * controlled. {@code stays} is the active stay of each patient in a bed.
     */
    private record WardOrders(java.util.Map<UUID, Admission> stays,
                              java.util.Map<UUID, List<Prescription>> orders,
                              java.util.Map<UUID, List<Admission>> closedStays,
                              java.util.Map<UUID, List<MedicationAdministrationRecord>> doseRows,
                              Set<UUID> controlled,
                              Set<UUID> heldForReview,
                              java.util.Map<UUID, java.math.BigDecimal> supplied) {

        List<Prescription> ordersOf(UUID patientId) {
            return orders.getOrDefault(patientId, List.of());
        }

        List<Admission> closedStaysOf(UUID patientId) {
            return closedStays.getOrDefault(patientId, List.of());
        }

        List<MedicationAdministrationRecord> rowsOf(Prescription rx) {
            return doseRows.getOrDefault(rx.getId(), List.of());
        }

        boolean onWard(Prescription rx, UUID patientId) {
            return onWardMar(rx, closedStaysOf(patientId), stays.get(patientId));
        }

        Admission stayOf(UUID patientId) {
            return stays.get(patientId);
        }

        /** QA D3941: what the pharmacy handed over on the order; information on the row, never a filter. */
        java.math.BigDecimal suppliedOn(Prescription rx) {
            return supplied.get(rx.getId());
        }
    }

    private static List<UUID> patientIdsOf(List<PatientContext> patients) {
        return patients.stream().map(PatientContext::patientId).filter(Objects::nonNull).toList();
    }

    private WardOrders readWardOrders(java.util.Collection<UUID> patientIds, UUID hospitalId,
                                      java.util.Map<UUID, Admission> stays) {
        java.util.Map<UUID, List<Prescription>> orders = marWardReader.ordersByPatient(hospitalId, patientIds);
        java.util.Map<UUID, List<Admission>> closedStays = orders.isEmpty()
            ? java.util.Map.of() : marWardReader.closedStaysByPatient(hospitalId, orders.keySet());
        // The rows and the catalogue are read only for the orders still running.
        List<Prescription> running = new ArrayList<>();
        orders.forEach((patientId, rows) -> rows.stream()
            .filter(rx -> ACTIVE_RX_STATUSES.contains(rx.getStatus()) && !rx.isTakeHome()
                && !endedWithAStay(rx, closedStays.getOrDefault(patientId, List.of())))
            .forEach(running::add));
        List<UUID> runningIds = running.stream().map(Prescription::getId).filter(Objects::nonNull).toList();
        java.util.Map<UUID, java.math.BigDecimal> supplied = runningIds.isEmpty()
            ? java.util.Map.of() : marWardReader.suppliedByPrescription(runningIds);
        return new WardOrders(stays, orders, closedStays,
            marWardReader.doseRowsByPrescription(runningIds),
            marWardReader.controlledOrders(running),
            com.example.hms.service.support.OrderReviewHoldGuard.heldAmong(com.example.hms.enums.OrderReviewType.PRESCRIPTION, hospitalId,
                runningIds),
            supplied == null ? java.util.Map.of() : supplied);
    }

    /** Build medication tasks for a single patient from their real prescriptions. */
    private List<NurseMedicationTaskResponseDTO> buildMedicationTasksForPatient(
        PatientContext ctx, String statusFilter, LocalDateTime now, WardOrders ward
    ) {
        if (ctx.patientId() == null) return List.of();

        List<NurseMedicationTaskResponseDTO> result = new ArrayList<>();
        for (Prescription rx : ward.ordersOf(ctx.patientId())) {
            if (!ward.onWard(rx, ctx.patientId())) continue;

            // Review of #975: the closed-dose history is read once per row and
            // answers the due time, the status and the last outcome.
            List<MedicationAdministrationRecord> rows = ward.rowsOf(rx);
            List<MedicationAdministrationRecord> closed = closedDoses(rows);
            MarNextDose.Due due = MarNextDose.of(rx, now, rows, EARLY_ADMINISTRATION_WINDOW);
            LocalDateTime dueTime = due.dueTime();
            String marStatus = resolveMarStatus(due, now);
            if (!isFilteredOut(statusFilter, marStatus)) {
                result.add(withDoseHistory(withOrderReading(NurseMedicationTaskResponseDTO.builder()
                    .heldForReview(ward.heldForReview().contains(rx.getId()))
                    .id(rx.getId())
                    .patientId(ctx.patientId())
                    .patientName(ctx.displayName())
                    .medication(rx.getMedicationName())
                    .dose(buildDoseDisplay(rx))
                    .route(rx.getRoute())
                    .routeCode(com.example.hms.service.emar.MedicationRoutes.canonical(rx.getRoute()))
                    .dueTime(dueTime)
                    .status(marStatus)
                    .build(), rx, due, now, ward.controlled().contains(rx.getId()), ward.suppliedOn(rx)), closed));
            }
        }
        return result;
    }

    /**
     * QA D799 / D1563: the allergy cards of every listed dose, against the patients' CURRENT
     * allergies ({@link com.example.hms.service.allergy.CurrentAllergyRecheck}): the stop on a direct or class
     * match, or on a name the check cannot resolve, then the cross-reactivity advisory. The
     * allergies are read once per patient, the catalogue once, and only when someone has an allergy.
     */
    private void withAllergyAdvisories(List<NurseMedicationTaskResponseDTO> tasks, WardOrders ward, UUID hospitalId) {
        java.util.Map<UUID, List<PatientAllergy>> allergies = marWardReader.allergiesByPatient(
            tasks.stream().map(NurseMedicationTaskResponseDTO::getPatientId).collect(Collectors.toSet()));
        if (allergies == null || allergies.values().stream().allMatch(List::isEmpty)) {
            tasks.forEach(task -> task.setCdsAdvisories(List.of()));
            return;
        }
        java.util.Map<UUID, Prescription> orders = new java.util.HashMap<>();
        ward.orders().values().forEach(rows -> rows.forEach(rx -> orders.put(rx.getId(), rx)));
        List<com.example.hms.model.medication.MedicationCatalogItem> catalogue = allergyCheck().catalogueForOrders(hospitalId, orders.values());
        for (NurseMedicationTaskResponseDTO task : tasks) {
            Prescription rx = orders.get(task.getId());
            if (rx == null) {
                task.setCdsAdvisories(List.of());
                continue;
            }
            // QA D1584: the cards with the stop's review state (CONTINUE with its plan, STOP), as the gate reads it.
            com.example.hms.service.allergy.CurrentAllergyRecheck.read(rx, task.getMedication(),
                com.example.hms.service.allergy.CurrentAllergyRecheck.itemsFor(task.getMedication(),
                    rx.getMedicationCatalogItemId(), catalogue),
                allergies.getOrDefault(task.getPatientId(), List.of()),
                com.example.hms.service.allergy.CurrentAllergyRecheck.mayReadReviewPlan(rx, hospitalId)).applyTo(task);
        }
    }

    /**
     * Owner decision 2026-12-24: the orders of the list whose name and catalogue item state two strengths, read
     * for the whole list at once (two catalogue statements per hospital at most, never one per row).
     */
    private void withStrengthConflicts(List<NurseMedicationTaskResponseDTO> tasks, WardOrders ward) {
        if (strengthConflict == null || tasks.isEmpty()) {
            return;
        }
        java.util.Map<UUID, Prescription> listed = new java.util.HashMap<>();
        Set<UUID> shown = tasks.stream().map(NurseMedicationTaskResponseDTO::getId).collect(Collectors.toSet());
        ward.orders().values().forEach(rows -> rows.stream()
            .filter(rx -> shown.contains(rx.getId())).forEach(rx -> listed.put(rx.getId(), rx)));
        java.util.Map<UUID, com.example.hms.service.pharmacy.ProductStrength.Disagreement> conflicts =
            strengthConflict.conflictsOf(listed.values());
        for (NurseMedicationTaskResponseDTO task : tasks) {
            com.example.hms.service.pharmacy.ProductStrength.Disagreement conflict = conflicts.get(task.getId());
            if (conflict != null) {
                task.setStrengthConflict(true);
                task.setStrengthInName(conflict.named());
                task.setStrengthOfCatalogItem(conflict.ofItem());
                task.setStrengthInNameToken(conflict.namedPlain());
                task.setStrengthOfCatalogItemToken(conflict.ofItemPlain());
            }
        }
    }

    /**
     * The doses of the history that were given on a strength acknowledgement, each with the line it left on the
     * dose. Which doses is asked of the audit, once for all the rows shown, never read from a note's text: an
     * ordinary note may start with the same words, and the line may be in another language than the reader's.
     * The audit decides the marker only: every note is in the history already ({@code toDoseHistory}), so a dose
     * whose audit row is missing still shows what the nurse wrote.
     *
     * @param justAcknowledged the dose this request has just recorded on an acknowledgement, whose audit row is
     *                         written after commit; null otherwise
     */
    private void withStrengthAcknowledgements(List<NurseMedicationTaskResponseDTO> tasks,
                                              java.util.Collection<MedicationAdministrationRecord> rows, UUID hospitalId,
                                              UUID justAcknowledged) {
        if (strengthConflict == null || tasks.isEmpty()) {
            return;
        }
        Set<UUID> shown = new java.util.HashSet<>();
        for (NurseMedicationTaskResponseDTO task : tasks) {
            if (task.getDoseHistory() != null) {
                task.getDoseHistory().forEach(dose -> shown.add(dose.getId()));
            }
        }
        java.util.Map<UUID, MedicationAdministrationRecord> noted = new java.util.HashMap<>();
        // Asked at the hospital of each dose (one for a ward's list): the audit is written with it.
        java.util.Map<UUID, Set<UUID>> askedByHospital = new java.util.HashMap<>();
        for (MedicationAdministrationRecord row : rows) {
            if (row.getStatus() != MedicationAdministrationStatus.GIVEN || !shown.contains(row.getId())
                    || com.example.hms.service.emar.StrengthConflictAtBedside.recordLineOf(row.getNotes()) == null) {
                continue;
            }
            noted.put(row.getId(), row);
            UUID at = row.getHospital() != null && row.getHospital().getId() != null
                ? row.getHospital().getId() : hospitalId;
            if (at != null) {
                askedByHospital.computeIfAbsent(at, key -> new java.util.HashSet<>()).add(row.getId());
            }
        }
        if (noted.isEmpty()) {
            return;
        }
        Set<UUID> acknowledged = new java.util.HashSet<>();
        askedByHospital.forEach((at, ids) -> acknowledged.addAll(strengthConflict.acknowledgedAmong(ids, at)));
        if (justAcknowledged != null) {
            acknowledged.add(justAcknowledged);
        }
        // The audit decides the marker only: the acknowledgement's line apart, and the rest of the note under
        // it. A dose the audit does not name keeps its whole note, shown as the note it is.
        for (NurseMedicationTaskResponseDTO task : tasks) {
            if (task.getDoseHistory() == null) {
                continue;
            }
            for (MarDoseHistoryDTO dose : task.getDoseHistory()) {
                MedicationAdministrationRecord row = acknowledged.contains(dose.getId()) ? noted.get(dose.getId()) : null;
                if (row != null) {
                    dose.setStrengthConflictNote(
                        com.example.hms.service.emar.StrengthConflictAtBedside.recordLineOf(row.getNotes()));
                    dose.setNote(com.example.hms.service.emar.StrengthConflictAtBedside.afterRecordLine(row.getNotes()));
                }
            }
        }
    }

    /**
     * Owner decision 2026-12-24: a GIVEN dose of an order whose name and catalogue item state two strengths is
     * refused without the nurse's documented reason and the strength given ({@link com.example.hms.service.emar.StrengthConflictAtBedside}).
     * Every write that records an administration calls it (OrderedStrengthAgreementGuardTest); HELD and REFUSED pass.
     */
    private com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement requireStrengthConflictAcknowledged(
        Prescription rx, MedicationAdministrationStatus status, com.example.hms.service.emar.StrengthConflictAtBedside.Stated stated
    ) {
        return strengthConflict == null ? null : strengthConflict.requireAcknowledged(rx, status, stated);
    }

    /** The dose's chart note with the strength acknowledgement's line, within the column. */
    private static String withStrengthLine(String note, com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement ack) {
        return com.example.hms.service.emar.StrengthConflictAtBedside.withRecordLine(note, ack, MAR_NOTES_MAX, "note");
    }

    /** After commit: the audit of a dose given on the acknowledgement, and the notice to the order's prescriber. */
    private void recordStrengthConflictAfterCommit(com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement ack, Prescription rx,
                                                   UUID nurseUserId, UUID hospitalId, UUID administrationId) {
        if (strengthConflict != null) {
            strengthConflict.recordAfterCommit(ack, rx, nurseUserId, hospitalId, administrationId);
        }
    }

    /** The order's drug name (the MAR row's copy when the order is gone). */
    private static String medicationNameOf(MedicationAdministrationRecord mar) {
        Prescription rx = mar.getPrescription();
        if (rx != null && rx.getMedicationName() != null && !rx.getMedicationName().isBlank()) {
            return rx.getMedicationName();
        }
        return mar.getMedicationName();
    }

    /**
     * QA D1563: the allergy cards of one order, its patient's allergies read now (at any hospital, as
     * for the prescriber): every bedside check and every recorded dose answers with them. QA D1584:
     * with the stop's review state, the plan for a clinical reader at the order's own hospital.
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck.Reading allergyCardsFor(
        Prescription rx, String medicationName, UUID actingHospitalId
    ) {
        return allergyCheck().readFor(rx, medicationName,
            com.example.hms.service.allergy.CurrentAllergyRecheck.mayReadReviewPlan(rx, actingHospitalId));
    }

    /**
     * QA D1563 / Policy 4: a GIVEN dose of a drug the patient's current allergies stop is held until
     * an authorized prescriber reviews the conflict (pending clinical approval); the nurse's own reason
     * never releases it. Every write that records an administration calls it (AllergyRecheckGuardTest);
     * HELD and REFUSED pass.
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement requireAllergyAcknowledged(
        Prescription rx, String medicationName, MedicationAdministrationStatus status
    ) {
        if (status != MedicationAdministrationStatus.GIVEN) {
            return null;
        }
        return allergyCheck().requirePrescriberReview(com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.MAR_DOSE,
            rx, medicationName);
    }

    /** The dose's chart note with the allergy acknowledgement's line, within the column. */
    private static String withAllergyLine(String note, com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement ack) {
        return com.example.hms.service.allergy.CurrentAllergyRecheck.withRecordLine(note, ack, MAR_NOTES_MAX, "note");
    }

    /** The MAR row's notes column. */
    private static final int MAR_NOTES_MAX = 2000;

    /**
     * QA D514: a patient with no bed here only has eMAR doses while an
     * emergency visit the order was written in is still open (treatment in
     * the department, before any admission). An outpatient's take-home
     * prescription is never a nursing dose.
     */
    static boolean givenDuringOpenEmergencyVisit(Prescription rx) {
        com.example.hms.model.Encounter encounter = rx.getEncounter();
        return encounter != null
            && encounter.getEncounterType() == com.example.hms.enums.EncounterType.EMERGENCY
            && encounter.getStatus() != null
            && !encounter.getStatus().isClosed();
    }

    /** QA D136: the shared rule ({@link com.example.hms.service.InpatientOrderEnd}). */
    static boolean endedWithAStay(Prescription rx, List<Admission> closedStays) {
        return com.example.hms.service.InpatientOrderEnd.endedWithAStay(rx, closedStays);
    }

    /**
     * QA D1159 (round 21): a dose held or refused says why, on the server.
     * The eMAR sent {@code {"status":"HELD"}} alone and the record kept no
     * reason; the reason is the note, kept as the record's reason.
     */
    static void requireReasonForWithheldDose(MedicationAdministrationStatus status, String note) {
        if ((status == MedicationAdministrationStatus.HELD || status == MedicationAdministrationStatus.REFUSED)
                && (note == null || note.isBlank())) {
            throw new com.example.hms.exception.FieldBusinessException("note", "nurse.mar.reasonRequired");
        }
    }

    /** DUE or OVERDUE: a dose the nurse can record now (QA D949). */
    private static boolean isDueStatus(String marStatus) {
        return STATUS_DUE.equals(marStatus) || STATUS_OVERDUE.equals(marStatus);
    }

    /** Returns true when a status filter is active and the given status does not match it. */
    private boolean isFilteredOut(String statusFilter, String actualStatus) {
        if (statusFilter == null || statusFilter.isBlank()) return false;
        String wanted = statusFilter.trim().toUpperCase(Locale.ROOT);
        // D76: "PENDING" means "still to give". The list never emits a
        // PENDING status, so an exact match always came back empty.
        if (STATUS_PENDING.equals(wanted)) {
            return !(STATUS_DUE.equals(actualStatus) || STATUS_OVERDUE.equals(actualStatus));
        }
        return !wanted.equals(actualStatus);
    }

    @Override
    @Transactional
    public NurseMedicationTaskResponseDTO recordMedicationAdministration(
        UUID medicationTaskId,
        UUID nurseUserId,
        UUID hospitalId,
        NurseMedicationAdministrationRequestDTO request
    ) {
        if (medicationTaskId == null) {
            throw new BusinessException("nurse.medicationTask.idRequired");
        }
        String normalizedStatus = normalizeAdministrationStatus(request);
        MedicationAdministrationStatus marStatus = MedicationAdministrationStatus.valueOf(normalizedStatus);
        String note = request != null ? request.getNote() : null;
        String overrideReason = request != null ? request.getOverrideReason() : null;
        UUID witnessUserId = request != null ? request.getWitnessUserId() : null;
        java.math.BigDecimal quantityDrawn = request != null ? request.getQuantityDrawn() : null;
        java.math.BigDecimal wasteQuantity = request != null ? request.getWasteQuantity() : null;
        String earlyDoseReason = request != null ? request.getEarlyDoseReason() : null;
        // What the request states of the strength conflict, with the pair the nurse was shown.
        com.example.hms.service.emar.StrengthConflictAtBedside.Stated strengthStated = request == null ? null
            : new com.example.hms.service.emar.StrengthConflictAtBedside.Stated(request.getStrengthConflictReason(), request.getStrengthGiven(),
                request.getStrengthSeenInName(), request.getStrengthSeenOfCatalogItem());
        requireReasonForWithheldDose(marStatus, note);

        // Try to find a real prescription matching the task ID
        // Locked: two concurrent administrations of the same prescription
        // must not both see the same dose as still due (D77).
        // Tenant-scoped lock: a foreign-hospital id must not lock that row.
        Optional<Prescription> rxOpt = lockPrescription(medicationTaskId, hospitalId);
        if (rxOpt.isPresent()) {
            Prescription rx = rxOpt.get();
            validateHospitalMatch(rx.getHospital(), hospitalId);
            requireOrderStillStands(rx, hospitalId);
            LocalDateTime givenBeforeHold = requireReviewAllows(rx, marStatus, request);
            requirePharmacistVerification(rx, marStatus);
            // QA D922: a controlled dose is given with a witness, refused before anything is written.
            User witness = controlledAdministrationWitness.resolve(rx, marStatus, witnessUserId, nurseUserId);
            // QA R97-28: what was drawn and discarded, recorded only with that confirmed witness.
            com.example.hms.service.emar.ControlledAdministrationWaste.Stated waste =
                controlledAdministrationWitness.statedWaste(rx, marStatus, quantityDrawn, wasteQuantity, witness);
            NurseMedicationTaskResponseDTO recorded = persistMarRecord(rx, nurseUserId, hospitalId,
                new AdministrationOutcome(marStatus, chartNote(note, givenBeforeHold, request), overrideReason, witness, earlyDoseReason,
                    givenBeforeHold, waste, strengthStated));
            chartGivenBeforeHold(rx, givenBeforeHold, request);
            return recorded;
        }

        // Fall back: check existing MAR records
        Optional<MedicationAdministrationRecord> existingMar = marRepository.findById(medicationTaskId);
        if (existingMar.isPresent()) {
            MedicationAdministrationRecord marRecord = existingMar.get();
            validateHospitalMatch(marRecord.getHospital(), hospitalId);
            // QA D1392: the order's lock comes before its status is read, so a
            // withdrawal committed while this panel was open is seen here.
            lockOrderOf(marRecord, hospitalId);
            requireOrderStillStands(marRecord.getPrescription(), hospitalId);
            LocalDateTime givenBeforeHold = requireReviewAllows(marRecord.getPrescription(), marStatus, request);
            requireStillPending(marRecord, hospitalId);
            requirePharmacistVerification(marRecord.getPrescription(), marStatus);
            requireScanByAdministeringNurse(marRecord, marStatus, nurseUserId, hospitalId);
            // QA D922: a controlled dose is given with a witness, refused before anything is written.
            marRecord.setWitnessUser(controlledAdministrationWitness.resolve(
                marRecord.getPrescription(), marStatus, witnessUserId, nurseUserId));
            // QA R97-28: what was drawn and discarded, recorded only with that confirmed witness.
            com.example.hms.service.emar.ControlledAdministrationWaste.Stated waste =
                controlledAdministrationWitness.statedWaste(marRecord.getPrescription(), marStatus, quantityDrawn,
                    wasteQuantity, marRecord.getWitnessUser());
            // QA D1210: never sooner than the minimum interval since the last GIVEN, without a reason.
            String early = requireDoseInterval(marRecord.getPrescription(), marStatus, marRecord.getId(), earlyDoseReason);
            // QA D1563 / Policy 4: never a drug the patient's current allergies stop, unless a prescriber reviewed it.
            com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck = requireAllergyAcknowledged(
                marRecord.getPrescription(), medicationNameOf(marRecord), marStatus);
            // Owner decision 2026-12-24: never in silence a medicine whose name and item state two strengths.
            com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement strengthAck =
                requireStrengthConflictAcknowledged(marRecord.getPrescription(), marStatus, strengthStated);
            marRecord.setStatus(marStatus);
            marRecord.setAdministeredAt(givenBeforeHold != null ? givenBeforeHold : LocalDateTime.now());
            marRecord.setNotes(withStrengthLine(withAllergyLine(chartNote(note, givenBeforeHold, request), allergyAck), strengthAck));
            recordWithheldDoseReason(marRecord, marStatus, note);
            if (early != null) {
                marRecord.setReason(early);
            }
            resolveNurseStaff(nurseUserId, hospitalId).ifPresent(marRecord::setAdministeredByStaff);
            recordOverrideOnAdminister(marRecord, marStatus, overrideReason);
            marRepository.save(marRecord);
            controlledAdministrationWitness.recordWaste(marRecord, marRecord.getPrescription(), waste, nurseUserId);
            allergyCheck().auditAfterCommit(allergyAck, nurseUserId, hospitalId,
                marRecord.getPatient() != null ? marRecord.getPatient().getId() : null, marRecord.getId());
            recordStrengthConflictAfterCommit(strengthAck, marRecord.getPrescription(), nurseUserId, hospitalId, marRecord.getId());
            chartGivenBeforeHold(marRecord.getPrescription(), givenBeforeHold, request);

            Patient patient = marRecord.getPatient();
            return answerAfterDose(NurseMedicationTaskResponseDTO.builder()
                .id(marRecord.getId())
                .patientId(patient.getId())
                .patientName(patient.getFullName())
                .medication(marRecord.getMedicationName())
                .dose(marRecord.getDose())
                .route(marRecord.getRoute())
                .routeCode(com.example.hms.service.emar.MedicationRoutes.canonical(marRecord.getRoute()))
                .dueTime(marRecord.getScheduledTime())
                .status(normalizedStatus)
                .witnessName(witnessName(marRecord.getWitnessUser()))
                .build(), marRecord.getPrescription(), marStatus, hospitalId,
                strengthAck != null ? marRecord.getId() : null);
        }

        // Last resort: work with synthetic task list (backward-compatible)
        List<NurseMedicationTaskResponseDTO> tasks = getMedicationTasks(nurseUserId, hospitalId, null);
        return tasks.stream()
            .filter(task -> medicationTaskId.equals(task.getId()))
            .findFirst()
            .map(task -> toAdministeredTask(task, normalizedStatus))
            .orElseThrow(() -> new ResourceNotFoundException("nurse.medicationTask.notFound", medicationTaskId));
    }

    /* ═══════════════════════════════════════════════════════════════════
       eMAR five-rights verification (P1 #8)
       ═══════════════════════════════════════════════════════════════════ */

    private static void recordWithheldDoseReason(MedicationAdministrationRecord mar,
                                                  MedicationAdministrationStatus status, String note) {
        if (status == MedicationAdministrationStatus.HELD || status == MedicationAdministrationStatus.REFUSED) {
            mar.setReason(note);
        }
    }

    @Override
    @Transactional
    public MarVerificationResponseDTO verifyMedicationAdministration(
        UUID marId, UUID nurseUserId, UUID hospitalId, MarVerificationRequestDTO request
    ) {
        if (marId == null) {
            throw new BusinessException("nurse.mar.idRequiredForVerification");
        }
        if (request == null) {
            throw new BusinessException("nurse.mar.verificationBodyRequired");
        }

        MedicationAdministrationRecord mar = loadOrMaterializeMar(marId, nurseUserId, hospitalId);
        validateHospitalMatch(mar.getHospital(), hospitalId);
        // QA D1428 class: a recorded dose keeps its scans, override and nurse.
        if (mar.getStatus() != MedicationAdministrationStatus.PENDING) {
            throw new BusinessException("nurse.mar.alreadyRecorded");
        }

        FiveRightsVerificationResult result = fiveRightsVerificationService.verify(
            mar,
            request.getPatientScanValue(),
            request.getMedicationScanValue(),
            request.getDoseScanValue(),
            request.getRouteScanValue(),
            request.getAdministeredAt()
        );

        LocalDateTime verifiedAt = LocalDateTime.now();
        mar.setPatientScanValue(request.getPatientScanValue());
        mar.setMedicationScanValue(request.getMedicationScanValue());
        mar.setDoseScanValue(request.getDoseScanValue());
        mar.setRouteScanValue(request.getRouteScanValue());
        mar.setScanVerifiedAt(verifiedAt);
        mar.setFiveRightsStatus(result.allPassed() ? FiveRightsStatus.VERIFIED : FiveRightsStatus.NOT_VERIFIED);
        // A new verification supersedes any prior override decision: clear
        // both the JSON override list and the free-text reason so a stale
        // OVERRIDDEN reason from an earlier attempt cannot survive a clean
        // re-verify.
        mar.setFiveRightsOverrides(null);
        mar.setOverrideReason(null);

        resolveNurseStaff(nurseUserId, hospitalId).ifPresent(mar::setAdministeredByStaff);
        marRepository.save(mar);

        Map<String, Boolean> outcomes = new LinkedHashMap<>();
        result.getOutcomes().forEach((check, ok) -> outcomes.put(check.name(), ok));

        Map<String, String> reasons = new LinkedHashMap<>();
        result.getFailureReasons().forEach((check, reason) -> reasons.put(check.name(), reason));

        List<String> failed = result.failedChecks().stream().map(Enum::name).toList();

        // QA D1563: the order's drug against the patient's allergies on record NOW.
        com.example.hms.service.allergy.CurrentAllergyRecheck.Reading allergy =
            allergyCardsFor(mar.getPrescription(), medicationNameOf(mar), hospitalId);
        MarVerificationResponseDTO verification = MarVerificationResponseDTO.builder()
            .marId(mar.getId())
            .outcomes(outcomes)
            .failedChecks(failed)
            .failureReasons(reasons)
            .allPassed(result.allPassed())
            .verifiedAt(verifiedAt)
            .build();
        // QA D799: the five rights can all pass and the dose still need a
        // second look; the advisory never turns allPassed false.
        allergy.applyTo(verification);
        // Owner decision 2026-12-24: the strength conflict is part of what the bedside check answers. It never
        // turns a right false: the scan can match and the order still state two strengths.
        if (strengthConflict != null) {
            strengthConflict.conflictOf(mar.getPrescription()).ifPresent(conflict -> {
                verification.setStrengthConflict(true);
                verification.setStrengthInName(conflict.named());
                verification.setStrengthOfCatalogItem(conflict.ofItem());
                verification.setStrengthInNameToken(conflict.namedPlain());
                verification.setStrengthOfCatalogItemToken(conflict.ofItemPlain());
            });
        }
        withParacetamolExposureAfterCommit(mar.getPrescription(), hospitalId, false, verification.getCdsAdvisories(),
            verification::setCdsAdvisories);
        return verification;
    }

    /**
     * Resolve a MAR row by id, materialising one from a Prescription if the id
     * still points at the synthetic prescription-as-task identifier the MAR
     * list endpoint emits before the first administration is recorded.
     */
    private MedicationAdministrationRecord loadOrMaterializeMar(
        UUID marId, UUID nurseUserId, UUID hospitalId
    ) {
        Optional<MedicationAdministrationRecord> existing = marRepository.findById(marId);
        if (existing.isPresent()) {
            MedicationAdministrationRecord row = existing.get();
            validateHospitalMatch(row.getHospital(), hospitalId);
            // QA D1392: a bedside check of a withdrawn order is refused, as its dose is.
            requireOrderStillStands(row.getPrescription(), hospitalId);
            com.example.hms.service.support.OrderReviewHoldGuard.refuseIfReviewPending(row.getPrescription(), MEDICATION_TASK_FIELD);
            return row;
        }

        Prescription rx = lockPrescription(marId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("nurse.mar.notFound", marId));
        validateHospitalMatch(rx.getHospital(), hospitalId);
        requireOrderStillStands(rx, hospitalId);
        com.example.hms.service.support.OrderReviewHoldGuard.refuseIfReviewPending(rx, MEDICATION_TASK_FIELD);

        // Re-verifying the same dose reuses its PENDING row instead of
        // leaving one orphan row per verify call (D77).
        LocalDateTime slot = requireNextDue(rx);
        Optional<MedicationAdministrationRecord> pending = findPendingForSlot(rx, slot);
        if (pending.isPresent()) return pending.get();

        MedicationAdministrationRecord seeded = MedicationAdministrationRecord.builder()
            .prescription(rx)
            .patient(rx.getPatient())
            .hospital(rx.getHospital())
            .medicationName(rx.getMedicationName())
            .dose(buildDoseDisplay(rx))
            .route(rx.getRoute())
            .scheduledTime(slot)
            .status(MedicationAdministrationStatus.PENDING)
            .build();
        resolveNurseStaff(nurseUserId, hospitalId).ifPresent(seeded::setAdministeredByStaff);
        return marRepository.save(seeded);
    }

    /**
     * Stamp a finalised MAR row with the override decision once the
     * administration is being recorded. Always re-runs the five-rights check
     * — the TIME right depends on the final {@code administeredAt}, which is
     * set by the administer call (not by verify), so a row that was
     * VERIFIED earlier may now be outside the time window. The route used
     * here is the persisted scanned route ({@code routeScanValue}), not the
     * prescription's own route, so a route mismatch caught at verify is not
     * silently exonerated by reusing the prescribed value.
     */
    private void recordOverrideOnAdminister(
        MedicationAdministrationRecord mar,
        MedicationAdministrationStatus status,
        String overrideReason
    ) {
        if (status != MedicationAdministrationStatus.GIVEN) return;

        FiveRightsVerificationResult check = fiveRightsVerificationService.verify(
            mar,
            mar.getPatientScanValue(),
            mar.getMedicationScanValue(),
            mar.getDoseScanValue(),
            mar.getRouteScanValue(),
            mar.getAdministeredAt()
        );
        if (check.allPassed()) {
            mar.setFiveRightsStatus(FiveRightsStatus.VERIFIED);
            mar.setFiveRightsOverrides(null);
            mar.setOverrideReason(null);
            return;
        }

        if (overrideReason == null || overrideReason.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("overrideReason", "nurse.mar.fiveRightsFailedOverrideRequired",
                check.failedChecks().stream().map(Enum::name).toList().toString());
        }
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(overrideReason)) {
            throw new com.example.hms.exception.FieldBusinessException("overrideReason", "clinical.override.reasonMin");
        }
        mar.setFiveRightsStatus(FiveRightsStatus.OVERRIDDEN);
        mar.setOverrideReason(com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(overrideReason));
        mar.setFiveRightsOverrides(serializeOverrides(check.failedChecks()));
    }

    private String serializeOverrides(Set<FiveRightsCheck> failed) {
        try {
            return objectMapper.writeValueAsString(failed.stream().map(Enum::name).toList());
        } catch (JacksonException e) {
            log.warn("Failed to serialize five-rights overrides; falling back to toString. {}", e.getMessage());
            return failed.stream().map(Enum::name).toList().toString();
        }
    }

    /**
     * Convert an existing task DTO to an administered-status copy. QA D1375:
     * a copy of the WHOLE row (the PRN fields, the verification flags, the
     * advisories and the history), never a hand-picked subset of it.
     */
    private static NurseMedicationTaskResponseDTO toAdministeredTask(
        NurseMedicationTaskResponseDTO task, String status
    ) {
        return task.toBuilder().status(status).build();
    }

    /* ═══════════════════════════════════════════════════════════════════
       Orders — derived from the real lab / imaging / procedure order tables
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseOrderTaskResponseDTO> getOrderTasks(UUID nurseUserId, UUID hospitalId, String statusFilter, int limit) {
        int effectiveLimit = clampLimit(limit);
        String normalized = statusFilter != null && !statusFilter.isBlank()
            ? statusFilter.trim().toUpperCase(Locale.ROOT) : null;

        return deriveOrderTasks(nurseUserId, hospitalId).stream()
            .filter(t -> normalized == null
                || (t.getPriority() != null && normalized.equals(t.getPriority().toUpperCase(Locale.ROOT))))
            .limit(effectiveLimit)
            .toList();
    }

    /**
     * Nurse-actionable orders: lab draws not yet collected, imaging studies
     * still in prep, procedures not yet under way. Three hospital-level
     * queries, then an in-memory filter to the nurse's assigned patients —
     * never per-patient queries (N+1 with the all-hospital fallback).
     */
    private List<NurseOrderTaskResponseDTO> deriveOrderTasks(UUID nurseUserId, UUID hospitalId) {
        if (hospitalId == null) return List.of();
        Set<UUID> scope = assignedPatientIds(nurseUserId, hospitalId);

        List<NurseOrderTaskResponseDTO> tasks = new ArrayList<>();
        for (LabOrder order : labOrderRepository.findByHospital_IdAndStatusIn(hospitalId, NURSE_ACTION_LAB_STATUSES)) {
            Patient patient = order.getPatient();
            String labPatientName = listedNameOf(patient, scope, "lab order", order.getId());
            if (labPatientName == null) continue;
            tasks.add(orderTask(order.getId(), patient.getId(), labPatientName, ORDER_TYPE_LAB,
                normalizePriority(order.getPriority()), order.getOrderDatetime()));
        }
        for (ImagingOrder order : imagingOrderRepository
                .findByHospital_IdAndStatusInOrderByOrderedAtDesc(hospitalId, NURSE_ACTION_IMAGING_STATUSES)) {
            Patient patient = order.getPatient();
            String imagingPatientName = listedNameOf(patient, scope, "imaging order", order.getId());
            if (imagingPatientName == null) continue;
            tasks.add(orderTask(order.getId(), patient.getId(), imagingPatientName, ORDER_TYPE_IMAGING,
                order.getPriority() != null ? order.getPriority().name() : PRIORITY_ROUTINE,
                order.getOrderedAt()));
        }
        for (ProcedureOrder order : procedureOrderRepository
                .findByHospital_IdAndStatusIn(hospitalId, NURSE_ACTION_PROCEDURE_STATUSES)) {
            Patient patient = order.getPatient();
            String procedurePatientName = listedNameOf(patient, scope, "procedure order", order.getId());
            if (procedurePatientName == null) continue;
            tasks.add(orderTask(order.getId(), patient.getId(), procedurePatientName, ORDER_TYPE_PROCEDURE,
                order.getUrgency() != null ? order.getUrgency().name() : PRIORITY_ROUTINE,
                order.getScheduledDatetime() != null ? order.getScheduledDatetime() : order.getOrderedAt()));
        }

        tasks.sort(Comparator.comparing(NurseOrderTaskResponseDTO::getDueTime,
            Comparator.nullsLast(Comparator.naturalOrder())));
        return tasks;
    }

    /**
     * The patient's display name when the order belongs on this nurse's board, else null:
     * null when the patient is outside the nurse's assigned scope, and null when the row
     * behind the lazy proxy is gone. A hard-deleted patient leaves its orders behind (the
     * V156 keys are NOT VALID, and procedure orders carry no key at all); one such order
     * used to fail the whole nurse board and dashboard summary with a 500 (dev,
     * 2026-09-13). It is skipped with a warning instead. The id itself is read from the
     * proxy without a query; only the name touches the row.
     */
    private String listedNameOf(Patient patient, Set<UUID> scope, String orderType, UUID orderId) {
        if (!inScope(patient, scope)) {
            return null;
        }
        try {
            return patient.getFullName();
        } catch (EntityNotFoundException e) {
            log.warn("Skipping {} {}: its patient {} no longer exists", orderType, orderId, patient.getId());
            return null;
        }
    }

    private NurseOrderTaskResponseDTO orderTask(
        UUID id, UUID patientId, String patientName, String orderType, String priority, LocalDateTime dueTime
    ) {
        return NurseOrderTaskResponseDTO.builder()
            .id(id)
            .patientId(patientId)
            .patientName(patientName)
            .orderType(orderType)
            .priority(priority)
            .dueTime(dueTime)
            .build();
    }

    private boolean inScope(Patient patient, Set<UUID> scope) {
        return patient != null && (scope == null || scope.contains(patient.getId()));
    }

    private String normalizePriority(String raw) {
        return raw == null || raw.isBlank() ? PRIORITY_ROUTINE : raw.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Patient-ID scope for assignee=me queries. {@code null} means "no
     * filter": either the caller asked for the whole unit (assignee=all) or
     * the nurse has no explicit assignments — mirroring the all-hospital
     * fallback in {@link #resolvePatients}.
     */
    private Set<UUID> assignedPatientIds(UUID nurseUserId, UUID hospitalId) {
        if (nurseUserId == null || hospitalId == null) return null;
        List<PatientResponseDTO> assigned = nurseDashboardService.getPatientNamesForNurse(nurseUserId, hospitalId);
        Set<UUID> ids = assigned.stream()
            .map(PatientResponseDTO::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        return ids.isEmpty() ? null : ids;
    }

    /* ═══════════════════════════════════════════════════════════════════
       Handoffs — persisted SBAR records (P0 #1)
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseHandoffSummaryDTO> getHandoffSummaries(UUID nurseUserId, UUID viewerUserId, UUID hospitalId,
                                                            int limit, String status) {
        if (hospitalId == null) return List.of();
        int effectiveLimit = clampLimit(limit);
        Set<UUID> scope = assignedPatientIds(nurseUserId, hospitalId);

        // Only the two statuses that exist; anything else is a caller bug and
        // silently returning [] for a typo would read as "no handoffs".
        String effectiveStatus = status == null || status.isBlank() ? STATUS_PENDING : status.trim().toUpperCase();
        if (!STATUS_PENDING.equals(effectiveStatus) && !STATUS_COMPLETED.equals(effectiveStatus)) {
            // QA D1384 (round 32): the refusal names the parameter, so the filter is marked.
            throw new com.example.hms.exception.FieldBusinessException("status", "nurse.handoff.unknownStatus",
                String.valueOf(status));
        }

        // Scan page is larger than the display limit so the assignee filter
        // can still fill it.
        return nurseHandoffRepository
            .findByHospital_IdAndStatusOrderByCreatedAtDesc(hospitalId, effectiveStatus,
                // QA D1255: an uncapped list reads every handoff of that status.
                effectiveLimit == NO_LIMIT ? Pageable.unpaged() : PageRequest.of(0, HANDOFF_SCAN_PAGE))
            .stream()
            // QA D776: a handoff addressed to me is mine whoever the patient's nurse is.
            .filter(h -> inScope(h.getPatient(), scope) || addressedTo(h, nurseUserId))
            .limit(effectiveLimit)
            // QA D785: completableByMe is about the caller, not the filter.
            // It was computed for nurseUserId, which is null unless
            // assignee=me, so every other list said false to the recipient.
            .map(h -> toHandoffSummary(h, viewerUserId))
            .toList();
    }

    @Override
    @Transactional
    public NurseHandoffSummaryDTO createHandoff(UUID nurseUserId, UUID hospitalId, NurseHandoffCreateRequestDTO request) {
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        Patient patient = patientRepository.findByIdUnscoped(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, request.getPatientId()));

        if (!patient.isRegisteredInHospital(hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "nurse.patient.notRegisteredHere");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D1477: nobody hands over a patient who has gone: the visit or the stay has ended.
        requireNotDischargedWithoutVisit(patient.getId(), hospitalId, "nurse.handoff.patientDischarged");

        // QA D235: a handoff type from the fixed list, not free text.
        String direction = request.getDirection() == null ? ""
            : request.getDirection().trim().toUpperCase(Locale.ROOT);
        // QA D331: an SBAR handoff with no Situation tells the next nurse
        // nothing about why the patient is being handed over.
        // QA D776: a handoff is handed TO someone: a colleague at this
        // hospital who can take the patient, never the author.
        // QA D1282: the recipient is named, so the handoff form marks its picker.
        // QA D1355 class (round 30): the type, the situation and the recipient
        // are named in one refusal, not one per press.
        UUID recipientId = request.getRecipientUserId();
        com.example.hms.exception.RequiredFields.check()
            .require(HANDOFF_DIRECTIONS.contains(direction), "direction", "nurse.handoff.direction.invalid")
            .requireValue(trimToNull(request.getSituation()), "situation", "nurse.handoff.situation.required")
            .requireValue(recipientId, FIELD_RECIPIENT_USER_ID, "nurse.handoff.recipient.required")
            .orThrow();
        if (recipientId.equals(nurseUserId)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_RECIPIENT_USER_ID, "nurse.handoff.recipient.notSelf");
        }
        if (!assignmentRepository.existsActiveWitness(recipientId, hospitalId, HANDOFF_RECIPIENT_ROLE_CODES)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_RECIPIENT_USER_ID, "nurse.handoff.recipient.invalid");
        }

        NurseHandoff handoff = NurseHandoff.builder()
            .hospital(hospital)
            .patient(patient)
            .direction(direction)
            .situation(trimToNull(request.getSituation()))
            .background(trimToNull(request.getBackground()))
            .assessment(trimToNull(request.getAssessment()))
            .recommendation(trimToNull(request.getRecommendation()))
            .createdByName(resolveNurseName(nurseUserId))
            .createdByUserId(nurseUserId)
            .recipientUserId(recipientId)
            .recipientName(resolveNurseName(recipientId))
            .build();

        NurseHandoff saved = nurseHandoffRepository.save(handoff);
        tellRecipient(saved);
        return toHandoffSummary(saved, nurseUserId);
    }

    @Override
    @Transactional
    public void completeHandoff(UUID handoffId, UUID nurseUserId, UUID hospitalId) {
        if (handoffId == null) {
            throw new BusinessException("nurse.handoff.idRequired");
        }
        if (hospitalId == null) {
            throw new BusinessException("nurse.handoff.hospitalRequired");
        }
        // ── Tenant isolation: id + hospital lookup — a handoff from another
        // hospital reads as not-found. ──
        NurseHandoff handoff = nurseHandoffRepository.findByIdAndHospital_Id(handoffId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("nurse.handoff.notFound", handoffId));
        if (STATUS_COMPLETED.equals(handoff.getStatus())) {
            return; // already completed — keep the endpoint idempotent
        }
        // QA D776: the author completed her own handoff. The recipient takes
        // the patient and completes it; a legacy row (no recipient) may be
        // completed by anyone but its author.
        if (!mayComplete(handoff, nurseUserId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("nurse.handoff.complete.recipientOnly"));
        }
        handoff.setStatus(STATUS_COMPLETED);
        handoff.setCompletedAt(LocalDateTime.now());
        handoff.setCompletedByName(resolveNurseName(nurseUserId));
        nurseHandoffRepository.save(handoff);
        if (staffNotices != null) {
            staffNotices.withdraw(handoffId, HANDOFF_REFERENCE_TYPE);
        }
    }

    private static boolean addressedTo(NurseHandoff h, UUID userId) {
        return userId != null && userId.equals(h.getRecipientUserId());
    }

    /** QA D776: who may complete a handoff (see {@link #completeHandoff}). */
    static boolean mayComplete(NurseHandoff h, UUID userId) {
        if (userId == null) {
            return false;
        }
        if (h.getRecipientUserId() != null) {
            return h.getRecipientUserId().equals(userId);
        }
        return !userId.equals(h.getCreatedByUserId());
    }

    @Override
    public List<com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO> getHandoffRecipients(UUID nurseUserId, UUID hospitalId) {
        if (hospitalId == null) return List.of();
        java.util.Map<UUID, com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO> byUser = new java.util.LinkedHashMap<>();
        for (com.example.hms.model.UserRoleHospitalAssignment a : assignmentRepository.findStaffRowsByHospitalId(hospitalId)) {
            User user = a.getUser();
            if (!Boolean.TRUE.equals(a.getActive()) || user == null || !user.isActive() || user.isDeleted()
                || a.getRole() == null || a.getRole().getCode() == null
                || user.getId() == null || user.getId().equals(nurseUserId)
                || !HANDOFF_RECIPIENT_ROLE_CODES.contains(a.getRole().getCode().toUpperCase(Locale.ROOT))) {
                continue;
            }
            byUser.putIfAbsent(user.getId(), new com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO(
                user.getId(), formatFullName(user.getFirstName(), user.getLastName(), user.getUsername())));
        }
        return byUser.values().stream()
            .sorted(java.util.Comparator.comparing(com.example.hms.payload.dto.nurse.NurseHandoffRecipientDTO::displayName,
                java.util.Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
            .toList();
    }

    private NurseHandoffSummaryDTO toHandoffSummary(NurseHandoff h, UUID viewerId) {
        Patient patient = h.getPatient();
        return NurseHandoffSummaryDTO.builder()
            .id(h.getId())
            .patientId(patient != null ? patient.getId() : null)
            .patientName(patient != null ? patient.getFullName() : DEFAULT_PATIENT_NAME)
            .direction(h.getDirection())
            .updatedAt(h.getUpdatedAt() != null ? h.getUpdatedAt() : h.getCreatedAt())
            .createdAt(h.getCreatedAt())
            .note(h.getSituation())
            .background(h.getBackground())
            .assessment(h.getAssessment())
            .recommendation(h.getRecommendation())
            .status(h.getStatus())
            .createdByName(h.getCreatedByName())
            .completedAt(h.getCompletedAt())
            .completedByName(h.getCompletedByName())
            .recipientUserId(h.getRecipientUserId())
            .recipientName(h.getRecipientName())
            .completableByMe(STATUS_PENDING.equals(h.getStatus()) && mayComplete(h, viewerId))
            .build();
    }

    private String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /* ═══════════════════════════════════════════════════════════════════
       Announcements — backed by real Announcement entity
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseAnnouncementDTO> getAnnouncements(UUID hospitalId, int limit) {
        if (hospitalId == null) return List.of();
        int effectiveLimit = clampLimit(limit);
        Pageable page = PageRequest.of(0, effectiveLimit);

        // QA D4309: the hospital's announcements and the platform's.
        List<Announcement> dbAnnouncements = announcementRepository.findVisibleAtHospital(hospitalId, page);

        if (!dbAnnouncements.isEmpty()) {
            return dbAnnouncements.stream()
                .map(a -> NurseAnnouncementDTO.builder()
                    .id(a.getId())
                    .text(a.getText())
                    .createdAt(a.getDate())
                    .startsAt(a.getDate())
                    .expiresAt(a.getDate().plusHours(12))
                    .category("SHIFT")
                    .build())
                .toList();
        }

        return List.of();
    }

    /* ═══════════════════════════════════════════════════════════════════
       Dashboard Summary — aggregated counts from real data
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public NurseDashboardSummaryDTO getDashboardSummary(UUID nurseUserId, UUID hospitalId) {
        List<PatientContext> patients = resolvePatientContexts(nurseUserId, hospitalId);
        long assignedPatients = patients.stream().filter(p -> p.patientId() != null).count();

        LocalDateTime now = LocalDateTime.now();

        // QA D1402: the rows of GET /nurse/vitals/due at its default look-ahead (VITALS_LOOK_AHEAD).
        long vitalsDue = dueVitalRounds(patients, hospitalId, normalizeWindow(null), now).size();
        MarCounts medCounts = countMedicationStatuses(patients, hospitalId, now);

        long ordersPending = deriveOrderTasks(nurseUserId, hospitalId).size();
        long handoffsPending = countPendingHandoffs(nurseUserId, hospitalId);

        // Announcement count
        long announcementCount = hospitalId != null ? announcementRepository.countVisibleAtHospital(hospitalId) : 0L;

        return NurseDashboardSummaryDTO.builder()
            .assignedPatients(assignedPatients)
            .vitalsDue(vitalsDue)
            .medicationsDue(medCounts.due())
            .medicationsOverdue(medCounts.overdue())
            .medicationsAsNeeded(medCounts.asNeeded())
            .ordersPending(ordersPending)
            .handoffsPending(handoffsPending)
            .announcements(announcementCount)
            .build();
    }

    /** Pending-handoff count matching the same assignee scope as the list endpoint. */
    private long countPendingHandoffs(UUID nurseUserId, UUID hospitalId) {
        if (hospitalId == null) return 0L;
        Set<UUID> scope = assignedPatientIds(nurseUserId, hospitalId);
        if (scope == null) {
            return nurseHandoffRepository.countByHospital_IdAndStatus(hospitalId, STATUS_PENDING);
        }
        return nurseHandoffRepository
            // QA D1402: the count reads what the uncapped list reads (QA D1255), not its first 100.
            .findByHospital_IdAndStatusOrderByCreatedAtDesc(hospitalId, STATUS_PENDING, Pageable.unpaged())
            .stream()
            // QA D776: a handoff addressed to me is mine whoever the patient's nurse is.
            .filter(h -> inScope(h.getPatient(), scope) || addressedTo(h, nurseUserId))
            .count();
    }

    private String usernameOf(UUID userId) {
        if (userId == null) return null;
        return userRepository.findById(userId).map(com.example.hms.model.User::getUsername).orElse(null);
    }

    /** Policy 2026-11-20: the round of a pregnant or postpartum woman, named after her maternal level of concern. */
    static String maternalRoundType(com.example.hms.service.vitals.MaternalEarlyWarning.Score mews, boolean overdue) {
        return switch (mews.responseTier()) {
            case HIGH -> VITALS_ROUND_MEWS_HIGH;
            case MEDIUM -> VITALS_ROUND_MEWS_MEDIUM;
            case LOW_MEDIUM -> VITALS_ROUND_MEWS_LOW_MEDIUM;
            case LOW -> overdue ? VITALS_ROUND_FULL_SET : VITALS_ROUND_ROUTINE;
        };
    }

    /** QA D207: a MEDIUM/HIGH NEWS2 round is named as such, ahead of the overdue/routine split. */
    static String vitalsRoundType(NewsScoreCalculator.NewsScoreResult news, boolean overdue) {
        if (news != null && news.riskBand() == NewsScoreCalculator.RiskBand.HIGH) return VITALS_ROUND_NEWS2_HIGH;
        if (news != null && (news.riskBand() == NewsScoreCalculator.RiskBand.MEDIUM
            || news.riskBand() == NewsScoreCalculator.RiskBand.LOW_MEDIUM)) return VITALS_ROUND_NEWS2_MEDIUM;
        return overdue ? VITALS_ROUND_FULL_SET : VITALS_ROUND_ROUTINE;
    }

    /** The patient's discharged stays here; none are fetched when there is no prescription to end. */
    private List<Admission> closedStaysFor(UUID patientId, UUID hospitalId, List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return List.of();
        }
        return admissionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId).stream()
            .filter(a -> a.getActualDischargeDateTime() != null)
            .toList();
    }

    /**
     * Whether an order belongs on the ward MAR (QA D514, D702): it stands, it is
     * not ended by a stay, and either an order of the patient's current stay or
     * one given during an open emergency visit.
     *
     * <p>QA D3941: what the pharmacy supplied is no part of this. A ward order
     * supplied in full or in part is still to be given: it stays until the
     * prescriber stops it, its course ends or its stay ends, and the row says
     * what was supplied. The old status list hid it once supplied, and that was
     * also what kept a handed-over take-home order of the stay off the ward. A
     * take-home order is never a ward dose (QA D757, D3303: it starts when the
     * stay's ward orders end), so that is said here, supplied or not.
     */
    static boolean onWardMar(Prescription rx, List<Admission> closedStays, Admission currentStay) {
        return ACTIVE_RX_STATUSES.contains(rx.getStatus()) && !rx.isTakeHome() && !endedWithAStay(rx, closedStays)
            && (orderOfCurrentStay(rx, currentStay) || givenDuringOpenEmergencyVisit(rx));
    }

    /**
     * QA D702: a dose is due on the ward only for an order of the current
     * stay. The rule is shared with the discharge, which ends exactly these
     * orders (QA D757): {@link com.example.hms.service.InpatientOrderEnd#orderOfStay}.
     */
    static boolean orderOfCurrentStay(Prescription rx, Admission stay) {
        return com.example.hms.service.InpatientOrderEnd.orderOfStay(rx, stay);
    }

    /**
     * QA D6008: a patient with no vitals at all is overdue since the stay began; with no admission
     * time (or one in the future) the round reads as overdue for half an hour, as before.
     */
    static LocalDateTime firstSetDue(LocalDateTime admittedAt, LocalDateTime now) {
        LocalDateTime fallback = now.minusMinutes(30);
        return admittedAt != null && admittedAt.isBefore(fallback) ? admittedAt : fallback;
    }

    /** The active stay of each patient in a bed at this hospital (QA D702). */
    java.util.Map<UUID, Admission> activeStaysByPatient(UUID hospitalId) {
        if (hospitalId == null) return java.util.Map.of();
        java.util.Map<UUID, Admission> stays = new java.util.HashMap<>();
        for (Admission a : admissionRepository.findActiveAdmissionsByHospital(hospitalId)) {
            if (a.getPatient() != null && a.getPatient().getId() != null) {
                stays.putIfAbsent(a.getPatient().getId(), a);
            }
        }
        return stays;
    }

    /**
     * What the medication tiles count, each a filter of the eMAR's own rows
     * (QA D1402): scheduled doses due now, scheduled doses overdue, and the
     * as-needed orders on offer, which are no dose waiting to be given but do
     * sit in the same list.
     */
    record MarCounts(long due, long overdue, long asNeeded) {
    }

    /** Count the MAR rows by what the tiles say (QA D1402). */
    private MarCounts countMedicationStatuses(List<PatientContext> patients, UUID hospitalId, LocalDateTime now) {
        long due = 0;
        long overdue = 0;
        long asNeeded = 0;
        // QA D514: counted on the same rule as the eMAR list itself.
        java.util.Map<UUID, Admission> admitted = activeStaysByPatient(hospitalId);
        WardOrders ward = readWardOrders(patientIdsOf(patients), hospitalId, admitted);
        for (PatientContext ctx : patients) {
            if (ctx.patientId() == null) continue;
            for (Prescription rx : ward.ordersOf(ctx.patientId())) {
                String counted = countedMarStatus(rx, ctx.patientId(), ward.stayOf(ctx.patientId()), ward, now);
                if (STATUS_DUE.equals(counted)) {
                    due++;
                } else if (STATUS_OVERDUE.equals(counted)) {
                    overdue++;
                } else if (STATUS_AS_NEEDED.equals(counted)) {
                    asNeeded++;
                }
                // COMPLETED, UPCOMING or not counted at all (QA D949).
            }
        }
        return new MarCounts(due, overdue, asNeeded);
    }

    /**
     * The MAR status an order counts as on the tiles, or {@code null} when it
     * is not on this ward's MAR. QA round 30: an as-needed order is not a dose
     * waiting to be given, so it counts apart ({@link #STATUS_AS_NEEDED}, QA
     * D1402) while the course is open. Sonar S135: one exit per order instead
     * of two {@code continue}s in the loop.
     */
    private String countedMarStatus(Prescription rx, UUID patientId, Admission stay, WardOrders ward, LocalDateTime now) {
        if (!onWardMar(rx, ward.closedStaysOf(patientId), stay)) {
            return null;
        }
        MarNextDose.Due next = MarNextDose.of(rx, now, ward.rowsOf(rx), EARLY_ADMINISTRATION_WINDOW);
        String status = resolveMarStatus(next, now);
        // QA D1419: a running infusion is not a dose waiting either.
        return (next.asNeeded() || next.running()) && STATUS_DUE.equals(status) ? STATUS_AS_NEEDED : status;
    }

    /* ═══════════════════════════════════════════════════════════════════
       Private helpers — MAR
       ═══════════════════════════════════════════════════════════════════ */

    /**
     * The MAR status of a next dose at {@code now}: what every MAR screen keys
     * on. Package-private for MarScreenServerAgreementTest (QA D1254), which
     * proves it against the administer call's own rules.
     */
    static String resolveMarStatus(MarNextDose.Due due, LocalDateTime now) {
        LocalDateTime dueBy = due.dueTime();
        if (dueBy == null) return STATUS_COMPLETED;
        // QA round 30: an as-needed dose is given on demand: always offered,
        // never late (earlyDose flags one inside the minimum interval).
        // QA D1419: nor is a running infusion: it has no next slot, a new bag is recorded when it is hung.
        if (due.asNeeded() || due.running()) return STATUS_DUE;
        // QA D1237: an unread frequency keeps the course open; the row is
        // flagged (frequencyUnread) and each later dose asks for a reason.
        if (due.frequencyUnread()) return STATUS_DUE;
        // A dose may be given up to an hour either side of its slot (D154).
        if (dueBy.plus(EARLY_ADMINISTRATION_WINDOW).isBefore(now)) return STATUS_OVERDUE;
        // QA D949: a slot beyond the early window cannot be given yet (the
        // administer call refuses it), so it is not "due". QA D1236: nor is a
        // missed backlog slot inside the minimum gap since the dose was really
        // given. QA D1254: a dose inside its slot window but before the gap IS
        // due (flagged earlyDose), so Give opens the early-dose reason dialog.
        if (due.notBefore() != null && now.isBefore(due.notBefore())) return STATUS_UPCOMING;
        return STATUS_DUE;
    }

    /** Every dose row of the prescription (PENDING included), newest slot first. */
    private List<MedicationAdministrationRecord> doseRows(Prescription rx) {
        if (rx == null || rx.getId() == null) return List.of();
        return marRepository.findByPrescription_IdOrderByScheduledTimeDesc(rx.getId());
    }

    /** The closed (non-PENDING) rows among {@code rows}, in their order. */
    private static List<MedicationAdministrationRecord> closedDoses(List<MedicationAdministrationRecord> rows) {
        return rows.stream()
            .filter(r -> r.getStatus() != MedicationAdministrationStatus.PENDING)
            .toList();
    }

    /**
     * QA D1225 (round 24): the last outcome, its reason and the recent dose
     * history on every MAR row the nurse reads — the list and each
     * administer answer. The reasons the administer call requires (hold,
     * refusal, early dose, five-rights override) were stored and shown on
     * no screen. {@code closed} is newest first.
     */
    private NurseMedicationTaskResponseDTO withDoseHistory(
        NurseMedicationTaskResponseDTO task, List<MedicationAdministrationRecord> closed
    ) {
        List<MarDoseHistoryDTO> history = closed.stream()
            .limit(DOSE_HISTORY_LIMIT)
            .map(this::toDoseHistory)
            .toList();
        task.setDoseHistory(history);
        if (!history.isEmpty()) {
            MarDoseHistoryDTO last = history.get(0);
            task.setLastOutcome(last.getStatus());
            task.setLastOutcomeAt(last.getRecordedAt());
            task.setLastReason(last.getReason());
            task.setLastGivenEarly(last.isGivenEarly());
        }
        return task;
    }

    /**
     * QA D1375: the order-level reading of a MAR row (the as-needed rule, the
     * prescriber's minimum interval and its label, the early flag, an unread
     * frequency, the controlled and pharmacist-verification flags), set in
     * ONE place for the list row and every administer answer. The answer used
     * to rebuild a subset by hand, so a PRN order came back asNeeded=false.
     */
    private NurseMedicationTaskResponseDTO withOrderReading(NurseMedicationTaskResponseDTO task, Prescription rx,
                                                             MarNextDose.Due due, LocalDateTime now, boolean controlled,
                                                             java.math.BigDecimal supplied) {
        task.setFrequencyUnread(MarNextDose.flaggedUnread(rx, due));
        task.setContinuousInfusion(due.continuous());
        // QA round 30: an as-needed order, with the prescriber's minimum interval.
        task.setAsNeeded(due.asNeeded());
        task.setPrnMinIntervalHours(due.asNeeded() ? rx.getPrnMinIntervalHours() : null);
        task.setPrnLabel(MarPrnLabel.of(rx, due, now));
        task.setEarlyDose(STATUS_DUE.equals(resolveMarStatus(due, now)) && due.earlyAt(now));
        // QA D1080: the same catalogue-or-tick answer everywhere (#978 rule).
        task.setControlledSubstance(controlled);
        task.setRequiresPharmacistVerification(pharmacistVerificationService.requiresVerification(rx, controlled));
        task.setPharmacistVerified(pharmacistVerificationService.isVerified(rx));
        // QA D3941: what the pharmacy supplied, said on the row; it never takes the order off the MAR.
        com.example.hms.service.emar.MarSupply.Reading supply = com.example.hms.service.emar.MarSupply.of(rx, supplied);
        task.setSupplyStatus(supply.state().name());
        task.setQuantitySupplied(supply.supplied());
        task.setQuantityOrdered(supply.ordered());
        task.setSupplyLabel(supply.label());
        return task;
    }

    /**
     * QA D1375: the answer to a recorded dose reads the order again with that
     * dose in its history, so it says what the next GET of the MAR says (the
     * PRN fields, the early flag, the allergy advisories) instead of a partial
     * copy.
     */
    private NurseMedicationTaskResponseDTO answerAfterDose(NurseMedicationTaskResponseDTO task, Prescription rx,
                                                           MedicationAdministrationStatus recorded,
                                                           UUID actingHospitalId, UUID acknowledgedDoseId) {
        List<MedicationAdministrationRecord> rows = doseRows(rx);
        if (rx != null) {
            // The same server clock the list reads (Sonar: the zone made explicit).
            LocalDateTime now = LocalDateTime.now(java.time.ZoneId.systemDefault());
            withOrderReading(task, rx, MarNextDose.of(rx, now, rows, EARLY_ADMINISTRATION_WINDOW), now,
                pharmacistVerificationService.isControlledSubstance(rx), suppliedOn(rx));
            allergyCardsFor(rx, rx.getMedicationName(), actingHospitalId).applyTo(task);
            // The strength conflict of the order, as the next GET of the list says it.
            if (strengthConflict != null) {
                strengthConflict.conflictOf(rx).ifPresent(conflict -> {
                    task.setStrengthConflict(true);
                    task.setStrengthInName(conflict.named());
                    task.setStrengthOfCatalogItem(conflict.ofItem());
                    task.setStrengthInNameToken(conflict.namedPlain());
                    task.setStrengthOfCatalogItemToken(conflict.ofItemPlain());
                });
            }
            // CR-03: only a dose given moves the exposure; one held or refused is no warning to give.
            if (recorded == MedicationAdministrationStatus.GIVEN) {
                withParacetamolExposureAfterCommit(rx, rx.getHospital() != null ? rx.getHospital().getId() : null,
                    true, task.getCdsAdvisories(), task::setCdsAdvisories);
            }
        }
        withDoseHistory(task, closedDoses(rows));
        withStrengthAcknowledgements(List.of(task), rows,
            rx != null && rx.getHospital() != null ? rx.getHospital().getId() : actingHospitalId, acknowledgedDoseId);
        return task;
    }

    /** QA D3941: what the pharmacy handed over on one order, for the answer to a recorded dose. */
    private java.math.BigDecimal suppliedOn(Prescription rx) {
        if (rx.getId() == null) {
            return null;
        }
        java.util.Map<UUID, java.math.BigDecimal> supplied = marWardReader.suppliedByPrescription(List.of(rx.getId()));
        return supplied == null ? null : supplied.get(rx.getId());
    }

    /**
     * CR-03: the documented paracetamol exposure at the dose, a warning that refuses nothing (D1210
     * stays the only refusal here). Read after this transaction commits and in one of its own
     * ({@link com.example.hms.service.emar.ParacetamolExposureCheck}), so a failed read leaves the dose
     * recorded and says the exposure is unknown. The answer is the object the caller returns: it is
     * filled in before it leaves the service proxy.
     */
    private void withParacetamolExposureAfterCommit(
        Prescription rx, UUID hospitalId, boolean doseJustRecorded,
        List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> cards,
        java.util.function.Consumer<List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard>> answer
    ) {
        if (exposureCheck == null || rx == null || rx.getId() == null) {
            return;
        }
        UUID prescriptionId = rx.getId();
        String medication = rx.getMedicationName();
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            List<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard> all = new ArrayList<>(cards);
            try {
                all.addAll(exposureCheck.cards(prescriptionId, hospitalId, doseJustRecorded));
            } catch (RuntimeException ex) {
                log.error("Paracetamol exposure not read for prescription {}: {}", prescriptionId,
                    ex.getClass().getSimpleName(), ex);
                all.add(exposureCheck.unknownCard(medication));
            }
            answer.accept(all);
        });
    }

    private MarDoseHistoryDTO toDoseHistory(MedicationAdministrationRecord dose) {
        String reason = dose.getReason() == null || dose.getReason().isBlank() ? null : dose.getReason().trim();
        // A GIVEN row carries a reason only when it was given early (QA D1210):
        // a held or refused row stores the nurse's reason in the same column.
        boolean early = dose.getStatus() == MedicationAdministrationStatus.GIVEN && reason != null;
        Staff by = dose.getAdministeredByStaff();
        return MarDoseHistoryDTO.builder()
            .id(dose.getId())
            .status(dose.getStatus() != null ? dose.getStatus().name() : null)
            .scheduledTime(dose.getScheduledTime())
            .recordedAt(dose.getAdministeredAt())
            .reason(reason)
            .givenEarly(early)
            .overrideReason(dose.getOverrideReason())
            .administeredBy(by != null ? by.getFullName() : null)
            .witnessName(witnessName(dose.getWitnessUser()))
            // What the nurse wrote on a dose given is always read with it, whatever else is known of the dose.
            .note(dose.getStatus() == MedicationAdministrationStatus.GIVEN && dose.getNotes() != null
                && !dose.getNotes().isBlank() ? dose.getNotes().strip() : null)
            .build();
    }

    /**
     * When the next dose of a prescription is due (D77, QA D1236, QA D1237):
     * {@link MarNextDose}, on the order's own rows.
     */
    private MarNextDose.Due nextDose(Prescription rx, LocalDateTime now) {
        return MarNextDose.of(rx, now, doseRows(rx), EARLY_ADMINISTRATION_WINDOW);
    }

    /**
     * How long before its slot a dose may be given. QA D154: two q12h doses
     * were recorded 72 seconds apart because any future slot counted as due.
     */
    static final Duration EARLY_ADMINISTRATION_WINDOW = Duration.ofHours(1);

    /**
     * QA D1210: the minimum-interval rule ({@link MarDoseInterval}) on the
     * order's own rows, the row being finalised left out. Every write that
     * records an administration calls it (MarDoseIntervalGuardTest).
     *
     * @return the early-dose reason to keep on the row, or {@code null}
     */
    private String requireDoseInterval(Prescription rx, MedicationAdministrationStatus status,
                                       UUID finalisedRowId, String earlyDoseReason) {
        if (rx == null || rx.getId() == null || status != MedicationAdministrationStatus.GIVEN) {
            return null;
        }
        List<MedicationAdministrationRecord> rows = marRepository.findByPrescription_IdOrderByScheduledTimeDesc(rx.getId());
        // QA D1419: the doses closed before this one are the step of a course.
        int closedBefore = (int) closedDoses(rows).stream().filter(r -> !Objects.equals(r.getId(), finalisedRowId)).count();
        return MarDoseInterval.requireIntervalOrReason(rx, status, MarDoseInterval.lastGivenAt(rows, finalisedRowId),
            LocalDateTime.now(java.time.ZoneId.systemDefault()), EARLY_ADMINISTRATION_WINDOW, earlyDoseReason,
            closedBefore);
    }

    /** The slot the next administration fills; refuses when the course has none left. */
    private LocalDateTime requireNextDue(Prescription rx) {
        LocalDateTime now = LocalDateTime.now();
        MarNextDose.Due due = nextDose(rx, now);
        LocalDateTime slot = due.dueTime();
        if (slot == null) {
            throw new BusinessException("nurse.mar.noDoseDue");
        }
        // The slot rule (D154) reads the schedule's own slot; a dose inside the
        // minimum gap since the last real one is then refused by the interval
        // rule unless the nurse says why (QA D1210). The row fills the next
        // dose's slot (QA D1236), never a missed backlog slot.
        if (!slotRuleAllows(due, now)) {
            throw new BusinessException("nurse.mar.doseNotYetDue");
        }
        return slot;
    }

    /**
     * The slot rule (D154): a dose is never recorded more than the early window
     * before the schedule's own slot. Package-private for
     * MarScreenServerAgreementTest (QA D1254).
     */
    static boolean slotRuleAllows(MarNextDose.Due due, LocalDateTime now) {
        return !due.scheduledSlot().isAfter(now.plus(EARLY_ADMINISTRATION_WINDOW));
    }

    private Optional<MedicationAdministrationRecord> findPendingForSlot(Prescription rx, LocalDateTime slot) {
        return marRepository.findByPrescription_IdOrderByScheduledTimeDesc(rx.getId()).stream()
            .filter(r -> r.getStatus() == MedicationAdministrationStatus.PENDING)
            .filter(r -> slot.equals(r.getScheduledTime()))
            .findFirst();
    }

    /**
     * A MAR row may be finalised once. Refuses a row already recorded, and a
     * PENDING row whose slot another row has since closed (D77).
     */
    private void requireStillPending(MedicationAdministrationRecord marRecord, UUID hospitalId) {
        Prescription rx = marRecord.getPrescription();
        if (rx != null && rx.getId() != null) {
            // Same per-prescription lock as the prescription path, taken
            // BEFORE the status is checked so a concurrent finaliser is
            // serialised behind it (D77), and scoped to the caller's tenant.
            lockPrescription(rx.getId(), hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("nurse.medicationTask.notFound", marRecord.getId()));
        }
        // Re-read the status from the database after the lock: the managed
        // entity was loaded before it and may be stale.
        MedicationAdministrationStatus current = marRepository.findStatusById(marRecord.getId())
            .orElse(marRecord.getStatus());
        if (current != MedicationAdministrationStatus.PENDING) {
            throw new BusinessException("nurse.mar.alreadyRecorded");
        }
        if (rx == null || rx.getId() == null) return;
        boolean slotClosed = marRepository.findByPrescription_IdOrderByScheduledTimeDesc(rx.getId()).stream()
            .anyMatch(r -> r.getStatus() != MedicationAdministrationStatus.PENDING
                && !r.getId().equals(marRecord.getId())
                && marRecord.getScheduledTime() != null
                && marRecord.getScheduledTime().equals(r.getScheduledTime()));
        if (slotClosed) {
            throw new BusinessException("nurse.mar.alreadyRecorded");
        }
    }

    /**
     * PESSIMISTIC_WRITE lock on a prescription, within the acting hospital
     * when there is one; only the global view locks by bare id.
     */
    private Optional<Prescription> lockPrescription(UUID prescriptionId, UUID hospitalId) {
        return hospitalId != null
            ? prescriptionRepository.findByIdAndHospitalIdForUpdate(prescriptionId, hospitalId)
            : prescriptionRepository.findByIdForUpdate(prescriptionId);
    }

    /** Build a human-readable dose string from Prescription fields. */
    private String buildDoseDisplay(Prescription rx) {
        String dosage = rx.getDosage();
        String unit = rx.getDoseUnit();
        if (dosage != null && unit != null) return dosage + " " + unit;
        if (dosage != null) return dosage;
        return "See order";
    }

    // Persist a MedicationAdministrationRecord linked to a real Prescription.
    /**
     * Tier 2 item 33 — refuse administration of a high-risk medication that
     * no pharmacist has verified.
     *
     * <p><b>Only GIVEN is blocked.</b> A nurse must always be able to
     * record that a dose was held, refused or missed: those are clinical
     * facts about what happened to the patient, and a gate that swallowed
     * them would destroy the record it exists to protect. Blocking a HELD
     * would also be perverse — holding the dose is exactly what a nurse
     * should do when it cannot be verified.
     *
     * <p>Scope lives in PharmacistVerificationService, not here, so
     * widening it later is one edit.
     */
    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO> listAdministrationWitnessCandidates(
        UUID selfUserId, UUID hospitalId
    ) {
        if (hospitalId == null) {
            return List.of();
        }
        Map<UUID, com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO> byUser = new LinkedHashMap<>();
        for (com.example.hms.model.UserRoleHospitalAssignment a : assignmentRepository.findStaffRowsByHospitalId(hospitalId)) {
            User user = a.getUser();
            if (!Boolean.TRUE.equals(a.getActive()) || user == null || !user.isActive() || user.isDeleted()
                    || a.getRole() == null || a.getRole().getCode() == null
                    || user.getId() == null || user.getId().equals(selfUserId)
                    || !com.example.hms.service.emar.ControlledAdministrationWitness.WITNESS_ROLE_CODES
                        .contains(a.getRole().getCode().toUpperCase(Locale.ROOT))) {
                continue;
            }
            // QA R97-28: what this colleague types to confirm, so the picker asks for the right thing.
            byUser.putIfAbsent(user.getId(), new com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO(
                user.getId(), witnessName(user), controlledAdministrationWitness.confirmationMethodOf(user), false));
        }
        return byUser.values().stream()
            .sorted(Comparator.comparing(com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO::displayName,
                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
            .toList();
    }

    /**
     * QA R97-28: outside any transaction on purpose ({@code NOT_SUPPORTED}), as at the pharmacy. This class
     * is read-only by default, and a method with no annotation of its own would run in that read-only
     * transaction: the confirmation row would never be written, and every controlled dose would be refused
     * as not confirmed. A refused confirmation throws, and the witness's failed attempt (the lockout count,
     * the audit row) must stay counted: each of those writes commits in its own transaction, and the
     * confirmation row is one repository save.
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmAdministrationWitness(
        UUID performerUserId, UUID hospitalId, UUID witnessUserId, String secret
    ) {
        if (hospitalId == null) {
            throw new BusinessException("nurse.hospital.required");
        }
        User performer = performerUserId == null ? null : userRepository.findById(performerUserId).orElse(null);
        if (performer == null) {
            throw new BusinessException("nurse.assignment.unresolvedForAdministration");
        }
        com.example.hms.model.pharmacy.StockWitnessConfirmation confirmed =
            controlledAdministrationWitness.confirmWitness(witnessUserId, secret, performer, hospitalId);
        User witness = userRepository.findById(confirmed.getWitnessUserId()).orElse(null);
        return new com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO(confirmed.getWitnessUserId(),
            witnessName(witness), confirmed.getMethod(), confirmed.getConfirmedAt(), confirmed.getExpiresAt());
    }

    /** QA D922: the witness as the MAR shows it. */
    private String witnessName(User witness) {
        return witness == null ? null
            : formatFullName(witness.getFirstName(), witness.getLastName(), witness.getUsername());
    }

    private void requirePharmacistVerification(
        Prescription rx, MedicationAdministrationStatus status
    ) {
        if (status != MedicationAdministrationStatus.GIVEN) {
            return;
        }
        if (!pharmacistVerificationService.blocksAdministration(rx)) {
            return;
        }
        String name = rx.getMedicationName() != null ? rx.getMedicationName() : "-";
        // The gate stands whatever the nurse states: her acknowledgement of a strength conflict does not replace
        // a pharmacist's verification. But the pharmacist cannot verify an order whose name and item state two
        // strengths, so the refusal says what unblocks the dose: the prescriber corrects the order.
        com.example.hms.service.pharmacy.ProductStrength.Disagreement conflict =
            strengthConflict == null ? null : strengthConflict.conflictOf(rx).orElse(null);
        if (conflict != null) {
            throw new BusinessException("nurse.mar.strengthConflict.pharmacistVerification", name,
                conflict.named(), conflict.ofItem());
        }
        throw new BusinessException("nurse.mar.pharmacistVerificationRequired", name);
    }

    private NurseMedicationTaskResponseDTO persistMarRecord(
        Prescription rx, UUID nurseUserId, UUID hospitalId, AdministrationOutcome outcome
    ) {
        MedicationAdministrationStatus status = outcome.status();
        String note = outcome.note();
        String overrideReason = outcome.overrideReason();
        User witness = outcome.witness();
        LocalDateTime slot = requireNextDue(rx);
        Optional<MedicationAdministrationRecord> verified = findPendingForSlot(rx, slot);
        if (verified.isPresent()) {
            // The bedside verify call already materialised this dose: finalise
            // that row so its five-rights scan counts, instead of demanding an
            // override as if nothing had been scanned (D78).
            return finalizeVerifiedRow(rx, verified.get(), nurseUserId, hospitalId, outcome);
        }
        // QA D1210: never sooner than the minimum interval since the last GIVEN, without a reason.
        String early = requireDoseInterval(rx, status, null, outcome.earlyDoseReason());
        // QA D1563 / Policy 4: never a drug the patient's current allergies stop, unless a prescriber reviewed it.
        com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck =
            requireAllergyAcknowledged(rx, rx.getMedicationName(), status);
        // Owner decision 2026-12-24: never in silence a medicine whose name and item state two strengths.
        com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement strengthAck =
            requireStrengthConflictAcknowledged(rx, status, outcome.strengthStated());
        MedicationAdministrationRecord marRecord = MedicationAdministrationRecord.builder()
            .prescription(rx)
            .patient(rx.getPatient())
            .hospital(rx.getHospital())
            .medicationName(rx.getMedicationName())
            .dose(buildDoseDisplay(rx))
            .route(rx.getRoute())
            .scheduledTime(slot)
            .administeredAt(outcome.givenAt())
            .status(status)
            .reason(status == MedicationAdministrationStatus.HELD
                || status == MedicationAdministrationStatus.REFUSED ? note : early)
            .notes(withStrengthLine(withAllergyLine(note, allergyAck), strengthAck))
            .witnessUser(witness)
            .build();

        resolveNurseStaff(nurseUserId, hospitalId).ifPresent(marRecord::setAdministeredByStaff);
        // No verify call has happened for a fresh prescription-as-task path —
        // GIVEN must therefore be explicitly overridden by the nurse. We
        // stamp scanVerifiedAt with the override decision time so audit
        // queries that range over scan_verified_at still see this record.
        if (status == MedicationAdministrationStatus.GIVEN) {
            if (overrideReason == null || overrideReason.isBlank()) {
                throw new BusinessException("nurse.mar.overrideRequired");
            }
            if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(overrideReason)) {
                throw new com.example.hms.exception.FieldBusinessException("overrideReason", "clinical.override.reasonMin");
            }
            marRecord.setFiveRightsStatus(FiveRightsStatus.OVERRIDDEN);
            marRecord.setOverrideReason(com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(overrideReason));
            marRecord.setFiveRightsOverrides(serializeOverrides(EnumSet.allOf(FiveRightsCheck.class)));
            marRecord.setScanVerifiedAt(LocalDateTime.now());
        }
        MedicationAdministrationRecord saved = marRepository.save(marRecord);
        controlledAdministrationWitness.recordWaste(saved, rx, outcome.waste(), nurseUserId);
        allergyCheck().auditAfterCommit(allergyAck, nurseUserId, hospitalId, rx.getPatient().getId(), saved.getId());
        recordStrengthConflictAfterCommit(strengthAck, rx, nurseUserId, hospitalId, saved.getId());

        log.info("MAR recorded: prescriptionId={}, status={}, fiveRights={}, nurse={}",
            rx.getId(), status, marRecord.getFiveRightsStatus(), nurseUserId);

        return answerAfterDose(NurseMedicationTaskResponseDTO.builder()
            .id(saved.getId())
            .patientId(rx.getPatient().getId())
            .patientName(rx.getPatient().getFullName())
            .medication(rx.getMedicationName())
            .dose(buildDoseDisplay(rx))
            .route(rx.getRoute())
            .routeCode(com.example.hms.service.emar.MedicationRoutes.canonical(rx.getRoute()))
            .dueTime(saved.getScheduledTime())
            .status(status.name())
            .witnessName(witnessName(saved.getWitnessUser()))
            .build(), rx, status, hospitalId, strengthAck != null ? saved.getId() : null);
    }

    /**
     * What the nurse records on a dose: its status, the note, the override
     * reason, the witness and (QA D1210) why it is given before the minimum
     * interval since the last GIVEN dose.
     */
    private record AdministrationOutcome(
        MedicationAdministrationStatus status, String note, String overrideReason, User witness,
        String earlyDoseReason, LocalDateTime givenBeforeHold,
        com.example.hms.service.emar.ControlledAdministrationWaste.Stated waste,
        com.example.hms.service.emar.StrengthConflictAtBedside.Stated strengthStated) {

        LocalDateTime givenAt() {
            return givenBeforeHold != null ? givenBeforeHold : LocalDateTime.now();
        }
    }

    private NurseMedicationTaskResponseDTO finalizeVerifiedRow(
        Prescription rx, MedicationAdministrationRecord marRecord, UUID nurseUserId, UUID hospitalId,
        AdministrationOutcome outcome
    ) {
        MedicationAdministrationStatus status = outcome.status();
        String note = outcome.note();
        User witness = outcome.witness();
        String overrideReason = outcome.overrideReason();
        requireScanByAdministeringNurse(marRecord, status, nurseUserId, hospitalId);
        // QA D1210: never sooner than the minimum interval since the last GIVEN, without a reason.
        String early = requireDoseInterval(rx, status, marRecord.getId(), outcome.earlyDoseReason());
        // QA D1563 / Policy 4: never a drug the patient's current allergies stop, unless a prescriber reviewed it.
        com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck =
            requireAllergyAcknowledged(rx, rx.getMedicationName(), status);
        // Owner decision 2026-12-24: never in silence a medicine whose name and item state two strengths.
        com.example.hms.service.emar.StrengthConflictAtBedside.Acknowledgement strengthAck =
            requireStrengthConflictAcknowledged(rx, status, outcome.strengthStated());
        marRecord.setWitnessUser(witness);
        marRecord.setStatus(status);
        marRecord.setAdministeredAt(outcome.givenAt());
        marRecord.setNotes(withStrengthLine(withAllergyLine(note, allergyAck), strengthAck));
        if (status == MedicationAdministrationStatus.HELD || status == MedicationAdministrationStatus.REFUSED) {
            marRecord.setReason(note);
        } else if (early != null) {
            marRecord.setReason(early);
        }
        resolveNurseStaff(nurseUserId, hospitalId).ifPresent(marRecord::setAdministeredByStaff);
        recordOverrideOnAdminister(marRecord, status, overrideReason);
        MedicationAdministrationRecord saved = marRepository.save(marRecord);
        controlledAdministrationWitness.recordWaste(saved, rx, outcome.waste(), nurseUserId);
        allergyCheck().auditAfterCommit(allergyAck, nurseUserId, hospitalId, rx.getPatient().getId(), saved.getId());
        recordStrengthConflictAfterCommit(strengthAck, rx, nurseUserId, hospitalId, saved.getId());
        return answerAfterDose(NurseMedicationTaskResponseDTO.builder()
            .id(saved.getId())
            .patientId(rx.getPatient().getId())
            .patientName(rx.getPatient().getFullName())
            .medication(rx.getMedicationName())
            .dose(saved.getDose())
            .route(saved.getRoute())
            .routeCode(com.example.hms.service.emar.MedicationRoutes.canonical(saved.getRoute()))
            .dueTime(saved.getScheduledTime())
            .status(status.name())
            .witnessName(witnessName(saved.getWitnessUser()))
            .build(), rx, status, hospitalId, strengthAck != null ? saved.getId() : null);
    }

    /**
     * D411: the bedside five-rights scan belongs to the nurse who performed it.
     * The verify call stamps that nurse as the row's administering staff; a GIVEN
     * recorded by anyone else would carry a VERIFIED status for a scan they never
     * did, so the dose must be re-scanned by the nurse who gives it.
     */
    private void requireScanByAdministeringNurse(
        MedicationAdministrationRecord mar, MedicationAdministrationStatus status,
        UUID nurseUserId, UUID hospitalId
    ) {
        if (status != MedicationAdministrationStatus.GIVEN || mar.getScanVerifiedAt() == null
            || mar.getFiveRightsStatus() == null) {
            return;
        }
        Staff verifier = mar.getAdministeredByStaff();
        if (verifier == null || verifier.getId() == null) {
            // A scan no staff row was stamped on (a pre-D411 row, or a verifier
            // with no staff record here) has no owner to compare against.
            return;
        }
        Staff administering = resolveNurseStaff(nurseUserId, hospitalId).orElse(null);
        if (administering == null || !(verifier.getId().equals(administering.getId())
                || com.example.hms.security.CallerIdentity.sameUser(verifier, administering))) {
            throw new BusinessException("nurse.mar.scanByAnotherNurse");
        }
    }

    /**
     * QA D431: the nurse station accepted vitals for a patient after their
     * discharge, charted as if they were still on the ward. A patient whose
     * stays here are all closed and who has no open visit is not under nursing
     * care here. A patient never admitted (an outpatient) is not affected.
     */
    private void requireNotDischargedWithoutVisit(UUID patientId, UUID hospitalId) {
        requireNotDischargedWithoutVisit(patientId, hospitalId, "nurse.vitals.patientDischarged");
    }

    private void requireNotDischargedWithoutVisit(UUID patientId, UUID hospitalId, String messageKey) {
        dischargedPatientGuard.requireNotDischargedWithoutVisit(patientId, hospitalId, messageKey);
    }

    /**
     * QA D525: a dose of an order the discharge ended was refused with a
     * "not due" reason, as if the timing were the problem.
     */
    private void requireOrderNotEndedByDischarge(Prescription rx, UUID hospitalId) {
        if (rx == null || rx.getPatient() == null || hospitalId == null) {
            return;
        }
        List<Admission> closedStays = closedStaysFor(rx.getPatient().getId(), hospitalId, List.of(rx));
        if (!closedStays.isEmpty() && endedWithAStay(rx, closedStays)) {
            throw new BusinessException("nurse.mar.patientDischarged");
        }
    }

    /**
     * QA D1392: every write that verifies or records a dose comes through here.
     * Only the stay's end was checked, so an order the prescriber had cancelled
     * took a five-rights check and a GIVEN dose (morphine included) from a
     * panel opened before the cancel, or by the API. The discharge's own
     * refusal goes first and keeps its wording; then the order's stay, closed
     * with no discharge (a cancelled stay, QA D1393, for an order a prepared
     * fill still holds); then the order's own status
     * ({@link com.example.hms.service.emar.MarOrderStanding}).
     * Doses already recorded are not touched.
     */
    private void requireOrderStillStands(Prescription rx, UUID hospitalId) {
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(rx != null ? rx.getPatient() : null);
        requireOrderNotEndedByDischarge(rx, hospitalId);
        if (com.example.hms.service.InpatientOrderEnd.endedWithItsStay(rx)) {
            throw new com.example.hms.exception.ConflictException("nurse.mar.stayEnded");
        }
        com.example.hms.service.emar.MarOrderStanding.requireStands(rx);
    }

    /**
     * A held order gives no new dose (user ruling; provisional coordinator's call for the rest, NOT clinically approved).
     * A withheld or refused dose can always be documented. A dose given before the hold must be chartable too, or a
     * double dose becomes possible: with its own earlier time and a reason. Every ordinary check still runs.
     *
     * @return the time it was given, when charted that way; null for an ordinary record
     */
    private LocalDateTime requireReviewAllows(Prescription rx, MedicationAdministrationStatus status,
                                              NurseMedicationAdministrationRequestDTO request) {
        if (status != MedicationAdministrationStatus.GIVEN) {
            return null;
        }
        LocalDateTime since = com.example.hms.service.support.OrderReviewHoldGuard.reviewPendingSince(rx);
        if (since == null) {
            return null;
        }
        LocalDateTime at = request != null ? request.getGivenBeforeHoldAt() : null;
        String why = request != null ? request.getGivenBeforeHoldReason() : null;
        boolean noReason = why == null || why.isBlank();
        if (at == null && noReason) {
            throw new com.example.hms.exception.FieldBusinessException(GIVEN_BEFORE_HOLD_FIELD,
                com.example.hms.service.support.OrderReviewHoldGuard.pendingKey(rx));
        }
        if (noReason) {
            throw new com.example.hms.exception.FieldBusinessException("givenBeforeHoldReason", "order.review.given.reasonRequired");
        }
        // QA D4903 (r82, the D4108 class): charting a dose given before a review hold justifies it clinically.
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(why)) {
            throw new com.example.hms.exception.FieldBusinessException("givenBeforeHoldReason", "clinical.override.reasonMin");
        }
        if (at == null || !at.isBefore(since) || at.isAfter(LocalDateTime.now())
                || (rx.getCreatedAt() != null && at.isBefore(rx.getCreatedAt()))) {
            throw new com.example.hms.exception.FieldBusinessException(GIVEN_BEFORE_HOLD_FIELD, "order.review.given.notBeforeHold");
        }
        return at;
    }

    private static String chartNote(String note, LocalDateTime givenBeforeHold, NurseMedicationAdministrationRequestDTO request) {
        if (givenBeforeHold == null) {
            return note;
        }
        String why = request.getGivenBeforeHoldReason().trim();
        return note == null || note.isBlank() ? why : note.trim() + " | " + why;
    }

    private static void chartGivenBeforeHold(Prescription rx, LocalDateTime givenBeforeHold, NurseMedicationAdministrationRequestDTO request) {
        if (givenBeforeHold != null) {
            com.example.hms.service.support.OrderReviewHoldGuard.doseGivenBeforeHold(rx, givenBeforeHold, request.getGivenBeforeHoldReason().trim());
        }
    }

    /** The lock {@link #requireStillPending} takes again; a foreign or missing order is refused there. */
    private void lockOrderOf(MedicationAdministrationRecord marRecord, UUID hospitalId) {
        Prescription rx = marRecord.getPrescription();
        if (rx != null && rx.getId() != null) {
            lockPrescription(rx.getId(), hospitalId);
        }
    }

    /** Resolve nurse Staff entity from userId + hospitalId. */
    private Optional<Staff> resolveNurseStaff(UUID nurseUserId, UUID hospitalId) {
        if (nurseUserId == null || hospitalId == null) return Optional.empty();
        return staffRepository.findByUserIdAndHospitalId(nurseUserId, hospitalId);
    }

    /* ═══════════════════════════════════════════════════════════════════
    Private helpers — patient resolution
       ═══════════════════════════════════════════════════════════════════ */

    private Duration normalizeWindow(Duration window) {
        long requestedMinutes = window == null ? VITALS_LOOK_AHEAD.toMinutes() : window.toMinutes();
        long clamped = clampLong(requestedMinutes, 15L, 480L);
        return Duration.ofMinutes(clamped);
    }

    private int clampLimit(Integer requested) {
        if (requested != null && requested == NO_LIMIT) {
            return NO_LIMIT;
        }
        int value = requested == null ? DEFAULT_LIMIT : requested;
        return clampInt(value, 1, MAX_LIMIT);
    }

    private List<PatientContext> resolvePatientContexts(UUID nurseUserId, UUID hospitalId) {
        List<PatientResponseDTO> patients = resolvePatients(nurseUserId, hospitalId);
        if (patients.isEmpty()) {
            return List.of();
        }
        return deduplicatePatientContexts(patients);
    }

    private List<PatientContext> deduplicatePatientContexts(List<PatientResponseDTO> patients) {
        List<PatientContext> contexts = new ArrayList<>();
        Set<UUID> seenIds = new HashSet<>();
        Set<String> seenNames = new HashSet<>();

        for (PatientResponseDTO patient : patients) {
            UUID patientId = patient.getId();
            if (patientId != null && seenIds.contains(patientId)) continue;

            String name = resolvePatientName(patient);
            if (name == null || name.isBlank()) name = DEFAULT_PATIENT_NAME;

            if (seenNames.contains(name)) {
                int suffix = 2;
                String candidate = name + " #" + suffix;
                while (seenNames.contains(candidate)) {
                    suffix++;
                    candidate = name + " #" + suffix;
                }
                name = candidate;
            }

            contexts.add(new PatientContext(patientId, name));
            if (patientId != null) seenIds.add(patientId);
            seenNames.add(name);
        }
        return contexts;
    }

    private List<PatientResponseDTO> resolvePatients(UUID nurseUserId, UUID hospitalId) {
        if (hospitalId == null) return List.of();
        // QA D1314: the id and the name are all a nurse's lists read.
        List<PatientResponseDTO> patients = nurseDashboardService.getPatientNamesForNurse(nurseUserId, hospitalId);
        if (patients.isEmpty()) {
            log.warn("No assigned patients found for nurse {}, falling back to all-hospital patient list for hospital {}",
                    nurseUserId, hospitalId);
            patients = nurseDashboardService.getPatientNamesForNurse(null, hospitalId);
        }
        return patients;
    }

    private String resolvePatientName(PatientResponseDTO patient) {
        if (patient.getDisplayName() != null && !patient.getDisplayName().isBlank()) return patient.getDisplayName();
        if (patient.getPatientName() != null && !patient.getPatientName().isBlank()) return patient.getPatientName();
        String full = java.util.stream.Stream.of(patient.getFirstName(), patient.getMiddleName(), patient.getLastName())
            .filter(part -> part != null && !part.isBlank())
            .map(String::trim)
            .collect(java.util.stream.Collectors.joining(" "));
        return full.isEmpty() ? DEFAULT_PATIENT_NAME : full;
    }

    /* ═══════════════════════════════════════════════════════════════════
       Private helpers — misc
       ═══════════════════════════════════════════════════════════════════ */

    private String normalizeAdministrationStatus(NurseMedicationAdministrationRequestDTO request) {
        if (request == null || request.getStatus() == null) return DEFAULT_ADMINISTRATION_STATUS;
        String normalized = request.getStatus().trim().toUpperCase(Locale.ROOT);
        if (normalized.isBlank()) return DEFAULT_ADMINISTRATION_STATUS;
        if (!SUPPORTED_ADMINISTRATION_STATUSES.contains(normalized)) {
            throw new com.example.hms.exception.FieldBusinessException("status", "nurse.mar.unsupportedStatus", String.valueOf(request.getStatus()));
        }
        return normalized;
    }

    private int clampInt(int value, int min, int max) {
        return Math.clamp(value, min, max);
    }

    private long clampLong(long value, long min, long max) {
        return Math.clamp(value, min, max);
    }

    private void validateHospitalMatch(Hospital entityHospital, UUID scopedHospitalId) {
        if (scopedHospitalId == null || entityHospital == null) return;
        if (!scopedHospitalId.equals(entityHospital.getId())) {
            throw new BusinessException(
                "nurse.resource.otherHospital");
        }
    }

    /* ═══════════════════════════════════════════════════════════════════
       MVP-12 — Workboard, Flow Board, Vitals Capture, Admissions Panel
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseWorkboardPatientDTO> getWorkboard(UUID nurseUserId, UUID hospitalId) {
        if (hospitalId == null) return List.of();
        List<Admission> admissions = admissionRepository.findActiveAdmissionsByHospital(hospitalId);
        LocalDateTime now = LocalDateTime.now();

        // QA D1314: the ward's vitals and orders are read at once, not per card.
        Set<UUID> patientIds = admissions.stream()
            .map(Admission::getPatient).filter(Objects::nonNull).map(Patient::getId).filter(Objects::nonNull)
            .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        java.util.Map<UUID, PatientVitalSign> latest = marWardReader.latestObservationSets(hospitalId, patientIds);
        // Each card reads its order against its own stay, so no map of stays here.
        WardOrders ward = readWardOrders(patientIds, hospitalId, java.util.Map.of());
        ObstetricWard obstetric = obstetricPatientIds(hospitalId, new ArrayList<>(patientIds), now);
        // QA D3901: the laboratory's group of every card, in one read.
        java.util.Map<UUID, com.example.hms.payload.dto.BloodGroupStatusDTO> groups = bloodGroupStatus == null
            ? java.util.Map.of()
            : bloodGroupStatus.ofAll(admissions.stream().map(Admission::getPatient).filter(Objects::nonNull)
                .filter(p -> p.getId() != null).collect(Collectors.toMap(Patient::getId, p -> p, (x, y) -> x,
                    java.util.LinkedHashMap::new)).values(), hospitalId);

        List<NurseWorkboardPatientDTO> result = new ArrayList<>();
        for (Admission a : admissions) {
            NurseWorkboardPatientDTO card = toWorkboardCard(a, hospitalId, now, latest, ward, obstetric, groups);
            if (card != null) {
                result.add(card);
            }
        }
        return result;
    }

    private NurseWorkboardPatientDTO toWorkboardCard(Admission a, UUID hospitalId, LocalDateTime now,
                                                     java.util.Map<UUID, PatientVitalSign> latest, WardOrders ward,
                                                     ObstetricWard obstetric,
                                                     java.util.Map<UUID, com.example.hms.payload.dto.BloodGroupStatusDTO> groups) {
        UUID admissionId = a.getId();
        Patient patient = JpaProxyUtils.safeInit(a.getPatient(), ADMISSION_OWNER, admissionId, ASSOCIATION_PATIENT);
        if (patient == null) return null;

        Optional<PatientVitalSign> lastSet = Optional.ofNullable(latest.get(patient.getId()));
        Optional<LocalDateTime> lastVitals = lastSet.map(PatientVitalSign::getRecordedAt);

        // QA D1402: the card says "vitals due" when the vitals list says overdue,
        // not on a threshold of its own.
        NurseVitalTaskResponseDTO vitalRound = vitalTaskFor(new PatientContext(patient.getId(), null),
            hospitalId, now, normalizeWindow(null), lastSet, obstetric, a.getAdmissionDateTime());
        boolean vitalsDue = vitalRound != null && vitalRound.isOverdue();

        // QA D949: due means DUE or OVERDUE, never a later slot or a finished course.
        // QA D1402: of the rows the eMAR lists for this stay; a live take-home
        // order of an earlier visit is no ward dose (QA D702) and was counted here.
        long medsDue = ward.ordersOf(patient.getId()).stream()
            .map(rx -> countedMarStatus(rx, patient.getId(), a, ward, now))
            .filter(NurseTaskServiceImpl::isDueStatus)
            .count();

        Department department = JpaProxyUtils.safeInit(
            a.getDepartment(), ADMISSION_OWNER, admissionId, ASSOCIATION_DEPARTMENT);
        Staff admittingProvider = JpaProxyUtils.safeInit(
            a.getAdmittingProvider(), ADMISSION_OWNER, admissionId, "admittingProvider");
        String departmentName = department != null ? department.getName() : null;
        String attendingDoctor = admittingProvider != null ? admittingProvider.getFullName() : null;

        return NurseWorkboardPatientDTO.builder()
            .patientId(patient.getId())
            .patientName(patient.getFullName())
            .mrn(patient.getMrnForHospital(hospitalId))
            // QA r70 D3220: the group where the nurse works, not only on the chart.
            .bloodType(patient.getBloodType())
            // QA D3901: the laboratory's confirmed group of this hospital beside it.
            .bloodGroup(groups.getOrDefault(patient.getId(),
                com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(patient.getBloodType())))
            .roomBed(a.getRoomBed())
            .acuityLevel(a.getAcuityLevel() != null ? a.getAcuityLevel().name() : null)
            .admissionId(a.getId())
            .departmentName(departmentName)
            .attendingDoctor(attendingDoctor)
            .admittedAt(a.getAdmissionDateTime())
            .lastVitalsTime(lastVitals.orElse(null))
            .vitalsDue(vitalsDue)
            .medsDue(medsDue)
            .build();
    }

    @Override
    public NurseFlowBoardDTO getPatientFlow(UUID hospitalId, UUID departmentId) {
        if (hospitalId == null) {
            return NurseFlowBoardDTO.builder()
                .pending(List.of()).active(List.of())
                .critical(List.of()).awaitingDischarge(List.of())
                .build();
        }

        List<Admission> all;
        if (departmentId != null) {
            // Department-scoped: only ACTIVE, no AWAITING_DISCHARGE cross-filter needed
            // and only the stays of the hospital the board is read for.
            all = admissionRepository.findByDepartmentIdAndStatusOrderByAdmissionDateTimeDesc(
                    departmentId, AdmissionStatus.ACTIVE).stream()
                .filter(a -> a.getHospital() != null && hospitalId.equals(a.getHospital().getId()))
                .toList();
        } else {
            // Hospital-wide: single query fetching ACTIVE, ON_LEAVE, and AWAITING_DISCHARGE
            // with JOIN FETCH to avoid N+1 on patient.hospitalRegistrations
            all = admissionRepository.findFlowBoardAdmissions(
                hospitalId,
                List.of(AdmissionStatus.ACTIVE, AdmissionStatus.ON_LEAVE, AdmissionStatus.AWAITING_DISCHARGE));
        }

        List<NurseFlowPatientCardDTO> pending = new ArrayList<>();
        List<NurseFlowPatientCardDTO> active = new ArrayList<>();
        List<NurseFlowPatientCardDTO> critical = new ArrayList<>();
        List<NurseFlowPatientCardDTO> awaitingDischarge = new ArrayList<>();

        LocalDateTime now = LocalDateTime.now();
        for (Admission a : all) {
            NurseFlowPatientCardDTO card = toFlowCard(a, now);
            if (card == null) continue;
            AcuityLevel acuity = a.getAcuityLevel();
            if (a.getStatus() == AdmissionStatus.AWAITING_DISCHARGE) {
                awaitingDischarge.add(card);
            } else if (acuity == AcuityLevel.LEVEL_4_SEVERE || acuity == AcuityLevel.LEVEL_5_CRITICAL) {
                critical.add(card);
            } else if (a.getStatus() == AdmissionStatus.PENDING) {
                pending.add(card);
            } else {
                active.add(card);
            }
        }

        return NurseFlowBoardDTO.builder()
            .pending(pending)
            .active(active)
            .critical(critical)
            .awaitingDischarge(awaitingDischarge)
            .build();
    }

    private NurseFlowPatientCardDTO toFlowCard(Admission a, LocalDateTime now) {
        UUID admissionId = a.getId();
        Patient patient = JpaProxyUtils.safeInit(a.getPatient(), ADMISSION_OWNER, admissionId, ASSOCIATION_PATIENT);
        if (patient == null) return null;

        Hospital hospital = JpaProxyUtils.safeInit(a.getHospital(), ADMISSION_OWNER, admissionId, "hospital");
        Department department = JpaProxyUtils.safeInit(
            a.getDepartment(), ADMISSION_OWNER, admissionId, ASSOCIATION_DEPARTMENT);
        long waitMinutes = a.getAdmissionDateTime() != null
            ? com.example.hms.utility.ElapsedTime.minutesBetween(a.getAdmissionDateTime(), now) : 0;
        UUID hospId = hospital != null ? hospital.getId() : null;
        return NurseFlowPatientCardDTO.builder()
            .patientId(patient.getId())
            .patientName(patient.getFullName())
            .mrn(hospId != null ? patient.getMrnForHospital(hospId) : null)
            .admissionId(a.getId())
            .acuityLevel(a.getAcuityLevel() != null ? a.getAcuityLevel().name() : null)
            .waitMinutes(waitMinutes)
            .roomBed(a.getRoomBed())
            .departmentName(department != null ? department.getName() : null)
            .admittedAt(a.getAdmissionDateTime())
            .build();
    }

    @Override
    @Transactional
    public com.example.hms.payload.dto.NurseVitalCaptureResponseDTO captureVitals(UUID patientId, UUID nurseUserId,
                              UUID hospitalId, NurseVitalCaptureRequestDTO request) {
        if (patientId == null) throw new BusinessException("nurse.patient.idRequired");
        if (hospitalId == null) throw new BusinessException("nurse.hospital.required");
        if (request == null) throw new BusinessException("nurse.vitals.required");
        // Offline capture: a set a device kept is stored only in the name of the account that entered
        // it. Before anything is read or answered: not even a set already stored is told to another.
        if (request.getCapturedByUserId() != null && !request.getCapturedByUserId().equals(nurseUserId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("nurse.vitals.capturedByAnother"));
        }

        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId));
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));

        // Offline capture: a set the device already sent is answered from the stored row, before any
        // rule runs again and with no second alert, encounter change or row. Before every rule that
        // may have changed since it was stored (a registration ended, a discharge, a death, its age):
        // the answer is about a set this hospital holds for this patient, and nothing else.
        java.util.Optional<com.example.hms.payload.dto.NurseVitalCaptureResponseDTO> alreadyStored =
            findCapturedVitals(request.getClientRequestId(), patientId, hospitalId);
        if (alreadyStored.isPresent()) {
            return alreadyStored.get();
        }
        if (!patient.isRegisteredInHospital(hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId);
        }
        // The set is dated when it was measured: the device reports its age, never a time of day.
        long ageSeconds = request.getCapturedSecondsAgo() == null ? 0L : Math.max(0L, request.getCapturedSecondsAgo());
        // The limit of a new set only: a set already stored was answered above, whatever its age now.
        if (ageSeconds > NurseVitalCaptureRequestDTO.MAX_CAPTURED_SECONDS_AGO) {
            throw new BusinessException("nurse.vitals.capturedAge.range");
        }
        // The device's clock changed between the measure and the sending: the age is a best estimate.
        boolean timeUncertain = Boolean.TRUE.equals(request.getTimeUncertain());
        LocalDateTime measuredAt = LocalDateTime.now().minusSeconds(ageSeconds);
        com.example.hms.service.support.DeceasedPatientGuard.refuseCareAfterDeath(
            patient, ageSeconds > 0 ? measuredAt : null, "recordedAt");
        requireNotDischargedWithoutVisit(patientId, hospitalId);
        // QA D1077: a head circumference is a child's measure (the growth tab's age rule).
        com.example.hms.service.support.PatientMeasureRules.requireHeadCircumferenceApplicable(
            patient, request.getHeadCircumferenceCm(),
            // On the day of the measure: a set kept on a device is judged as it was when it was taken.
            ageSeconds > 0 ? measuredAt.toLocalDate() : java.time.LocalDate.now(java.time.ZoneId.systemDefault()));

        PatientVitalSign vital = PatientVitalSign.builder()
            .patient(patient)
            .hospital(hospital)
            .recordedAt(measuredAt)
            .clientRequestId(request.getClientRequestId())
            .timeUncertain(timeUncertain)
            .source(com.example.hms.service.vitals.News2EscalationService.NURSE_STATION_SOURCE)
            .temperatureCelsius(request.getTemperatureCelsius())
            .heartRateBpm(request.getHeartRateBpm())
            .respiratoryRateBpm(request.getRespiratoryRateBpm())
            .systolicBpMmHg(request.getSystolicBpMmHg())
            .diastolicBpMmHg(request.getDiastolicBpMmHg())
            .spo2Percent(request.getSpo2Percent())
            .bloodGlucoseMgDl(request.getBloodGlucoseMgDl())
            .weightKg(request.getWeightKg())
            .heightCm(request.getHeightCm())
            .headCircumferenceCm(request.getHeadCircumferenceCm())
            .onOxygen(request.getOnOxygen())
            .consciousnessLevel(request.getConsciousnessLevel())
            // QA D1045: the ward pain reassessment is charted as the triage one is.
            // QA D1169: the score is a number, rendered in the reader's language when read.
            .notes(request.getNotes() != null && !request.getNotes().isBlank() ? request.getNotes().strip() : null)
            .painScore(request.getPainScale())
            // r54: the organ-damage signs the shared severe-blood-pressure rule reads.
            .organDamageSymptoms(com.example.hms.enums.OrganDamageSymptom.join(request.getOrganDamageSymptoms()))
            // Policy 2026-11-20: the additional concerns the maternal early warning reads.
            .maternalConcerns(com.example.hms.enums.MaternalConcern.join(request.getMaternalConcerns()))
            .build();
        // QA r128: a maternal warning sign ticked behind a block the form hides for a recorded male is not kept,
        // nor judged: dropped before the set is read by anything.
        if (com.example.hms.service.support.PatientMeasureRules.dropMaternalConcernsNotApplicable(vital)) {
            log.info("Maternal concerns dropped from a vitals set of a patient recorded male (patient {})", patientId);
        }

        // QA D1564: the shared judgement - a newborn's set against the newborn bands, every
        // other age against the per-vital limits and NEWS2 (P3 #25b), as this station had.
        com.example.hms.service.vitals.VitalSignJudgement.Judgement judgement = vitalSignJudgement.judge(vital);
        boolean clinicallySig = vital.isClinicallySignificant();

        resolveNurseStaff(nurseUserId, hospitalId).ifPresent(staff -> {
            vital.setRecordedByStaff(staff);
            // The QA run found nurse-station rows with no recording assignment
            // (D29 evidence): carry the nurse's assignment when it is at this hospital.
            UserRoleHospitalAssignment assignment = staff.getAssignment();
            if (assignment != null && assignment.getHospital() != null
                && hospitalId.equals(assignment.getHospital().getId())) {
                vital.setRecordedByAssignment(assignment);
            }
        });
        vitalSignRepository.save(vital);
        // QA D207: MEDIUM/HIGH NEWS2 alerts the nurse and the responsible physician;
        // QA D1564: so does an urgent newborn finding.
        com.example.hms.service.vitals.MaternalEarlyWarningService.PageStatus maternalPage =
            vitalSignJudgement.escalate(vital, judgement, patientId, hospitalId, usernameOf(nurseUserId), null);

        // Advance encounter status after vitals are captured.
        // ARRIVED → WAITING_FOR_PHYSICIAN  (vitals captured = triage complete)
        // TRIAGE  → WAITING_FOR_PHYSICIAN  (patient was already in triage, now done)
        // Offline capture: a set measured earlier advances only the visit it was measured in. A
        // visit that began after the measure (the patient came back since) keeps its own triage.
        // A set whose time cannot be trusted moves no visit at all: it may be older than it says, and
        // belong to an earlier visit. The nurse triages the visit on screen with a set taken now.
        if (!timeUncertain) {
            LocalDateTime measuredBefore = ageSeconds > 0 ? measuredAt : null;
            advanceVisitAfterVitals(patientId, hospitalId, EncounterStatus.ARRIVED, measuredBefore);
            advanceVisitAfterVitals(patientId, hospitalId, EncounterStatus.TRIAGE, measuredBefore);
        }

        log.info("Vitals captured: patientId={}, nurse={}, significant={}", patientId, nurseUserId, clinicallySig);
        return com.example.hms.payload.dto.NurseVitalCaptureResponseDTO.builder()
            .vitalSignId(vital.getId())
            .clinicallySignificant(clinicallySig)
            .recordedAt(vital.getRecordedAt())
            .timeUncertain(timeUncertain)
            .newbornAlerts(vitalSignJudgement.alerts(judgement))
            .postpartumAlerts(vitalSignJudgement.postpartumAlerts(judgement))
            .hypertensionAlerts(vitalSignJudgement.hypertensionAlerts(judgement))
            .maternalAlerts(vitalSignJudgement.maternalAlerts(judgement, maternalPage))
            .build();
    }

    /**
     * The newest visit in {@code status} goes to the physician's queue once vitals are captured.
     * {@code measuredAt} is null for a set saved as it was measured; for a set kept on a device it is
     * the time of the measure, and a visit that began after it is left as it is.
     */
    private void advanceVisitAfterVitals(UUID patientId, UUID hospitalId, EncounterStatus status,
                                         LocalDateTime measuredAt) {
        encounterRepository
            .findFirstByPatient_IdAndHospital_IdAndStatusOrderByEncounterDateDesc(patientId, hospitalId, status)
            .ifPresent(encounter -> {
                if (measuredAt != null && encounter.getEncounterDate() != null
                    && encounter.getEncounterDate().isAfter(measuredAt)) {
                    log.info("Encounter {} began after the offline vitals were measured; its status is kept",
                        encounter.getId());
                    return;
                }
                encounter.setTriageTimestamp(measuredAt != null ? measuredAt : LocalDateTime.now());
                encounter.setStatus(EncounterStatus.WAITING_FOR_PHYSICIAN);
                encounterRepository.save(encounter);
                log.info("Encounter {} transitioned {} → WAITING_FOR_PHYSICIAN after vitals", encounter.getId(), status);
            });
    }

    @Override
    @Transactional
    public java.util.Optional<com.example.hms.payload.dto.NurseVitalCaptureResponseDTO> findCapturedVitals(
            UUID clientRequestId, UUID patientId, UUID hospitalId) {
        if (clientRequestId == null) {
            return java.util.Optional.empty();
        }
        return vitalSignRepository.findByClientRequestId(clientRequestId).map(stored -> {
            boolean samePatient = stored.getPatient() != null && stored.getPatient().getId().equals(patientId);
            boolean sameHospital = stored.getHospital() != null && stored.getHospital().getId().equals(hospitalId);
            if (!samePatient || !sameHospital) {
                // The identifier names another patient's or another hospital's set: nothing of it is told.
                throw new com.example.hms.exception.ConflictException(
                    com.example.hms.utility.MessageUtil.resolve("nurse.vitals.clientRequestConflict"));
            }
            // The nurse whose first answer was lost reads the same warnings as that answer carried:
            // the stored set is judged again (the same rules, at the time it was measured). Nothing is
            // escalated a second time: the first request already told who had to be told.
            // The stored set is read, never changed: the judgement marks a set significant when it is,
            // and the mark the first request stored is put back, so a replay cannot rewrite the record
            // (the patient's circumstances may have changed since).
            boolean storedSignificance = stored.isClinicallySignificant();
            com.example.hms.service.vitals.VitalSignJudgement.Judgement judgement = vitalSignJudgement.judge(stored);
            stored.setClinicallySignificant(storedSignificance);
            return com.example.hms.payload.dto.NurseVitalCaptureResponseDTO.builder()
                .vitalSignId(stored.getId())
                .clinicallySignificant(storedSignificance)
                .recordedAt(stored.getRecordedAt())
                .alreadyRecorded(true)
                .timeUncertain(stored.isTimeUncertain())
                .newbornAlerts(vitalSignJudgement.alerts(judgement))
                .postpartumAlerts(vitalSignJudgement.postpartumAlerts(judgement))
                .hypertensionAlerts(vitalSignJudgement.hypertensionAlerts(judgement))
                // What became of the first request's page is not known here, so the sentence is the
                // careful one: tell the team directly. It never claims that somebody was told.
                .maternalAlerts(vitalSignJudgement.maternalAlerts(judgement,
                    com.example.hms.service.vitals.MaternalEarlyWarningService.PageStatus.NOBODY))
                .build();
        });
    }

    @Override
    public List<NurseAdmissionSummaryDTO> getPendingAdmissions(UUID hospitalId, UUID departmentId) {
        if (hospitalId == null) return List.of();

        LocalDateTime twoHoursAgo = LocalDateTime.now().minusHours(2);

        // New arrivals: PENDING or ACTIVE admitted within the last 2 hours
        List<Admission> newArrivals = admissionRepository.findActiveAdmissionsByHospital(hospitalId)
                .stream()
                .filter(a -> a.getAdmissionDateTime() != null
                    && (a.getStatus() == AdmissionStatus.PENDING
                        || a.getAdmissionDateTime().isAfter(twoHoursAgo)))
                .filter(a -> departmentId == null
                    || (a.getDepartment() != null && departmentId.equals(a.getDepartment().getId())))
                .toList();

        // Patients awaiting discharge
        List<Admission> awaitingDischarge = admissionRepository
            .findByHospitalIdAndStatusOrderByAdmissionDateTimeDesc(hospitalId, AdmissionStatus.AWAITING_DISCHARGE);

        List<NurseAdmissionSummaryDTO> result = new ArrayList<>();
        for (Admission a : newArrivals) {
            NurseAdmissionSummaryDTO summary = toAdmissionSummary(a);
            if (summary != null) {
                result.add(summary);
            }
        }
        for (Admission a : awaitingDischarge) {
            // Avoid duplicates if somehow already included
            if (result.stream().noneMatch(r -> a.getId().equals(r.getAdmissionId()))) {
                NurseAdmissionSummaryDTO summary = toAdmissionSummary(a);
                if (summary != null) {
                    result.add(summary);
                }
            }
        }
        return result;
    }

    private NurseAdmissionSummaryDTO toAdmissionSummary(Admission a) {
        UUID admissionId = a.getId();
        Patient patient = JpaProxyUtils.safeInit(a.getPatient(), ADMISSION_OWNER, admissionId, ASSOCIATION_PATIENT);
        if (patient == null) return null;

        Hospital hospital = JpaProxyUtils.safeInit(a.getHospital(), ADMISSION_OWNER, admissionId, "hospital");
        Department department = JpaProxyUtils.safeInit(
            a.getDepartment(), ADMISSION_OWNER, admissionId, ASSOCIATION_DEPARTMENT);
        Staff admittingProvider = JpaProxyUtils.safeInit(
            a.getAdmittingProvider(), ADMISSION_OWNER, admissionId, "admittingProvider");
        UUID hospId = hospital != null ? hospital.getId() : null;
        return NurseAdmissionSummaryDTO.builder()
            .admissionId(a.getId())
            .patientId(patient.getId())
            .patientName(patient.getFullName())
            .mrn(hospId != null ? patient.getMrnForHospital(hospId) : null)
            .status(a.getStatus() != null ? a.getStatus().name() : null)
            .acuityLevel(a.getAcuityLevel() != null ? a.getAcuityLevel().name() : null)
            .roomBed(a.getRoomBed())
            .departmentName(department != null ? department.getName() : null)
            .admittingDoctor(admittingProvider != null ? admittingProvider.getFullName() : null)
            .admissionDateTime(a.getAdmissionDateTime())
            .admissionType(a.getAdmissionType() != null ? a.getAdmissionType().name() : null)
            .build();
    }

    /* ═══════════════════════════════════════════════════════════════════
       MVP-13 — Nursing Task Board, Care Notes, Inbox
       ═══════════════════════════════════════════════════════════════════ */

    @Override
    public List<NurseTaskItemDTO> getNursingTaskBoard(UUID hospitalId, String statusFilter) {
        if (hospitalId == null) return List.of();

        List<NursingTask> tasks;
        if (statusFilter != null && !statusFilter.isBlank() && !"ALL".equalsIgnoreCase(statusFilter)) {
            tasks = nursingTaskRepository.findByHospital_IdAndStatusOrderByDueAtAsc(hospitalId, statusFilter.toUpperCase(Locale.ROOT));
        } else {
            // Default: show PENDING and IN_PROGRESS only (exclude COMPLETED/CANCELLED)
            tasks = nursingTaskRepository.findByHospital_IdAndStatusNotOrderByDueAtAsc(hospitalId, STATUS_COMPLETED);
        }

        LocalDateTime now = LocalDateTime.now();
        return tasks.stream()
            .map(t -> toTaskItemDTO(t, now))
            .toList();
    }

    @Override
    @Transactional
    public NurseTaskItemDTO createNursingTask(UUID nurseUserId, UUID hospitalId, NurseTaskCreateRequestDTO request) {
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        Patient patient = patientRepository.findByIdUnscoped(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, request.getPatientId()));

        if (!patient.isRegisteredInHospital(hospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "nurse.patient.notRegisteredHere");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D525: a ward task for a patient who went home sat in the list.
        requireNotDischargedWithoutVisit(patient.getId(), hospitalId, "nurse.task.patientDischarged");

        // QA D294: a task due in 2020 was accepted and sat overdue for ever.
        // A task is for this shift onward; a little back-dating is allowed.
        if (request.getDueAt() != null
            && request.getDueAt().isBefore(LocalDateTime.now(java.time.ZoneId.systemDefault()).minus(TASK_DUE_BACKDATE_LIMIT))) {
            throw new com.example.hms.exception.FieldBusinessException("dueAt", "nurse.task.dueAt.past");
        }

        String createdByName = resolveNurseName(nurseUserId);

        NursingTask task = NursingTask.builder()
            .hospital(hospital)
            .patient(patient)
            .category(request.getCategory().toUpperCase(Locale.ROOT))
            .description(request.getDescription())
            .priority(request.getPriority() != null
                ? request.getPriority().toUpperCase(Locale.ROOT) : PRIORITY_ROUTINE)
            .status(STATUS_PENDING)
            .dueAt(request.getDueAt())
            .createdByName(createdByName)
            .build();

        NursingTask saved = nursingTaskRepository.save(task);
        return toTaskItemDTO(saved, LocalDateTime.now());
    }

    @Override
    @Transactional
    public NurseTaskItemDTO completeNursingTask(UUID taskId, UUID nurseUserId, UUID hospitalId, NurseTaskCompleteRequestDTO request) {
        NursingTask task = nursingTaskRepository.findByIdAndHospital_Id(taskId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("nurse.task.notFound", taskId));

        // QA D431: a task could be completed twice, the second call
        // overwriting who completed it and when.
        if (STATUS_COMPLETED.equalsIgnoreCase(task.getStatus())) {
            throw new com.example.hms.exception.ConflictException("nurse.task.alreadyCompleted");
        }
        String nurseName = resolveNurseName(nurseUserId);
        task.setStatus(STATUS_COMPLETED);
        task.setCompletedAt(LocalDateTime.now());
        task.setCompletedByName(nurseName);
        if (request != null && request.getCompletionNote() != null) {
            task.setCompletionNote(request.getCompletionNote().trim());
        }

        NursingTask saved = nursingTaskRepository.save(task);
        return toTaskItemDTO(saved, LocalDateTime.now());
    }

    @Override
    public List<NurseInboxItemDTO> getNurseInboxItems(String nurseUsername, int limit) {
        if (nurseUsername == null || nurseUsername.isBlank()) return List.of();
        int historyLimit = Math.clamp(limit, 1, 50);
        // QA D1295 (round 28, patient safety): the inbox asked for 20 rows with
        // no order, so the database returned two-day-old items and cut today's
        // NEWS2 16 escalation. Every UNREAD item is returned (nothing still
        // waiting for the nurse is ever cut), newest first; the limit bounds
        // only the already-read history that follows, newest first too.
        List<Notification> unread = notificationRepository
            .findByRecipientUsernameAndReadOrderByCreatedAtDesc(nurseUsername, false);
        List<Notification> history = notificationRepository
            .findByRecipientUsernameAndRead(nurseUsername, true, PageRequest.of(0, historyLimit, INBOX_NEWEST_FIRST))
            .getContent();
        // QA D1286 (round 27): the stored text is the staff-language copy; the
        // NEWS2 escalation (and every keyed item) is rendered from its key in
        // the reader's language, as the bell and /notifications already do.
        java.util.Locale reader = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        return java.util.stream.Stream.concat(unread.stream(), history.stream())
            .map(row -> notificationLocalizer.localized(row, reader))
            .map(n -> NurseInboxItemDTO.builder()
                .id(n.getId())
                .message(n.getMessage())
                .read(n.isRead())
                .createdAt(n.getCreatedAt())
                .build())
            .toList();
    }

    @Override
    @Transactional
    public void markNurseInboxRead(UUID itemId, String nurseUsername) {
        Notification notification = notificationRepository.findById(itemId)
            .orElseThrow(() -> new ResourceNotFoundException("notification.notFound", itemId));
        if (!notification.getRecipientUsername().equals(nurseUsername)) {
            throw new BusinessException("nurse.notification.otherNurse");
        }
        notification.setRead(true);
        notificationRepository.save(notification);
    }

    /** Every part a care note can say something in (DAR, SOAPIE, narrative). */
    private static Object[] careNoteParts(NurseCareNoteRequestDTO request) {
        if (request == null) {
            return new Object[0];
        }
        return new Object[]{request.getDataPart(), request.getActionPart(), request.getResponsePart(),
            request.getSubjective(), request.getObjective(), request.getAssessment(), request.getPlan(),
            request.getImplementation(), request.getEvaluation(), request.getNarrative()};
    }

    @Override
    @Transactional
    public NurseCareNoteResponseDTO createCareNote(UUID patientId, UUID nurseUserId,
                                                   UUID hospitalId, NurseCareNoteRequestDTO request) {
        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId));
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        // QA D1151 class (round 21): a care note says something.
        com.example.hms.service.support.ClinicalContent.requireAny("narrative", "nurse.careNote.contentRequired",
            careNoteParts(request));

        if (!patient.isRegisteredInHospital(hospitalId)) {
            // QA D1870 (round 53): a patient not registered here is "not found", like GET /patients/{id};
            // a distinct answer told a caller holding the id that the patient exists at another hospital.
            throw new ResourceNotFoundException(PATIENT_NOT_FOUND_KEY, patientId);
        }

        User author = userRepository.findById(nurseUserId)
            .orElseThrow(() -> new ResourceNotFoundException("user.notFound", nurseUserId));

        NursingNoteTemplate template;
        try {
            template = NursingNoteTemplate.valueOf(request.getTemplate().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            template = NursingNoteTemplate.DAR;
        }

        String authorName = formatFullName(author.getFirstName(), author.getLastName(), author.getUsername());
        LocalDateTime documentedAt = LocalDateTime.now(java.time.ZoneId.systemDefault());

        NursingNote.NursingNoteBuilder noteBuilder = NursingNote.builder()
            .patient(patient)
            .hospital(hospital)
            .author(author)
            .authorStaff(staffRepository.findByUserIdAndHospitalId(nurseUserId, hospitalId).orElse(null))
            .authorName(authorName)
            .template(template)
            .documentedAt(documentedAt)
            // QA D1107: the care-note dialog has no draft state and no sign
            // step - the nurse saves the note and attests it (attestAccuracy
            // below). Saved, it is final and signed by its author, as a
            // nursing note is in a real ward; a later change is an addendum.
            // Left unsigned, every doctor read it as "Brouillon".
            .signedAt(documentedAt)
            .signedByName(authorName)
            .narrative(request.getNarrative())
            // QA D1044: the title the nurse typed is kept with the note.
            .title(request.getTitle() != null && !request.getTitle().isBlank()
                ? request.getTitle().strip() : null)
            .attestAccuracy(true);

        if (template == NursingNoteTemplate.SOAPIE) {
            noteBuilder
                .dataSubjective(request.getSubjective())
                .dataObjective(request.getObjective())
                .dataAssessment(request.getAssessment())
                .dataPlan(request.getPlan())
                .dataImplementation(request.getImplementation())
                .dataEvaluation(request.getEvaluation());
        } else {
            // DAR
            noteBuilder
                .dataSubjective(request.getDataPart())
                .actionSummary(request.getActionPart())
                .responseSummary(request.getResponsePart());
        }

        NursingNote saved = nursingNoteRepository.save(noteBuilder.build());

        String title = saved.getTitle() != null ? saved.getTitle()
            : com.example.hms.utility.MessageUtil.resolveOrRaw("nurse.careNote.defaultTitle",
                template.name(), patient.getFullName());
        String summary = buildNoteSummary(request, template);

        return NurseCareNoteResponseDTO.builder()
            .noteId(saved.getId())
            .patientId(patient.getId())
            .patientName(patient.getFullName())
            .template(template.name())
            .title(title)
            .summary(summary)
            .authorName(authorName)
            .documentedAt(saved.getDocumentedAt())
            .build();
    }

    /* ── MVP-13 helpers ──────────────────────────────────────────────── */

    private NurseTaskItemDTO toTaskItemDTO(NursingTask t, LocalDateTime now) {
        boolean overdue = t.getDueAt() != null
            && STATUS_PENDING.equals(t.getStatus())
            && t.getDueAt().isBefore(now);

        String mrn = null;
        try {
            mrn = t.getPatient().getMrnForHospital(t.getHospital().getId());
        } catch (Exception ignored) { /* not critical */ }

        return NurseTaskItemDTO.builder()
            .id(t.getId())
            .patientId(t.getPatient().getId())
            .patientName(t.getPatient().getFullName())
            .mrn(mrn)
            .category(t.getCategory())
            .description(t.getDescription())
            .priority(t.getPriority())
            .status(t.getStatus())
            .dueAt(t.getDueAt())
            .overdue(overdue)
            .completedAt(t.getCompletedAt())
            .completedByName(t.getCompletedByName())
            .completionNote(t.getCompletionNote())
            .createdByName(t.getCreatedByName())
            .build();
    }

    private String resolveNurseName(UUID nurseUserId) {
        if (nurseUserId == null) return "Nurse";
        return userRepository.findById(nurseUserId)
            .map(u -> formatFullName(u.getFirstName(), u.getLastName(), u.getUsername()))
            .orElse("Nurse");
    }

    private String formatFullName(String firstName, String lastName, String fallback) {
        if (firstName == null) return fallback;
        return lastName != null ? firstName + " " + lastName : firstName;
    }

    private String buildNoteSummary(NurseCareNoteRequestDTO req, NursingNoteTemplate template) {
        if (req.getNarrative() != null && !req.getNarrative().isBlank()) {
            String n = req.getNarrative().trim();
            return n.length() > 120 ? n.substring(0, 117) + "..." : n;
        }
        if (template == NursingNoteTemplate.SOAPIE && req.getSubjective() != null) {
            String s = req.getSubjective().trim();
            return s.length() > 120 ? s.substring(0, 117) + "..." : s;
        }
        if (template == NursingNoteTemplate.DAR && req.getDataPart() != null) {
            String d = req.getDataPart().trim();
            return d.length() > 120 ? d.substring(0, 117) + "..." : d;
        }
        return "";
    }
}
