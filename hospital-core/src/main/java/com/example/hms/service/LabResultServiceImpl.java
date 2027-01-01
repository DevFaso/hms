package com.example.hms.service;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LabResultComparisonDTO;
import com.example.hms.payload.dto.LabResultReferenceRangeDTO;
import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.payload.dto.LabResultSignatureRequestDTO;
import com.example.hms.payload.dto.LabResultTrendPointDTO;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.service.lab.ClinicalLabResultView;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.ElapsedTime;
import com.example.hms.service.lab.SupersededLabResults;
import com.example.hms.utility.RoleValidator;
import com.example.hms.utility.TransactionCallbacks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.model.LabReflexRule;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.repository.LabReflexRuleRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.service.lab.LabOrderLifecycle;

@Service
@RequiredArgsConstructor
public class LabResultServiceImpl implements LabResultService {
    private com.example.hms.service.notification.UrgentOrderNotices urgentOrderNotices;

    @org.springframework.beans.factory.annotation.Autowired
    public void setUrgentOrderNotices(com.example.hms.service.notification.UrgentOrderNotices notices) {
        this.urgentOrderNotices = notices;
    }

    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_RESULT_DATE = "resultDate";
    private static final String FIELD_SUPERSEDES_RESULT_ID = "supersedesResultId";

    private static final String ROLE_SUPER_ADMIN = "ROLE_SUPER_ADMIN";
    private static final String ROLE_LAB_DIRECTOR = "ROLE_LAB_DIRECTOR";
    private static final String UNKNOWN_CLINICIAN = "Unknown clinician";
    private static final String CRITICAL_FLAG = "CRITICAL";


    private static final String LAB_RESULT_NOT_FOUND = "labresult.notfound";
    private static final String LAB_ORDER_NOT_FOUND = "laborder.notfound";
    /** The in-basket reference type of a lab result item. */
    private static final String LAB_RESULT_REFERENCE_TYPE = "LAB_RESULT";

    private static final Logger LOG = LoggerFactory.getLogger(LabResultServiceImpl.class);

    private final LabResultRepository labResultRepository;
    private final com.example.hms.service.lab.LabResultEntryGuard labResultEntryGuard;
    private final LabOrderRepository labOrderRepository;
    private final com.example.hms.repository.LabSpecimenRepository labSpecimenRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final LabResultMapper labResultMapper;
    private final RoleValidator roleValidator;
    private final AuthService authService;
    private final UserRepository userRepository;
    private final InstrumentOutboxService instrumentOutboxService;
    private final LabReflexRuleRepository labReflexRuleRepository;
    private final LabTestDefinitionRepository labTestDefinitionRepository;
    private final CriticalValueNotificationService criticalValueNotificationService;
    private final com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;
    private final com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;

    /** Ceiling on an accounted result page — see {@link com.example.hms.utility.PageBounds}. */
    private static final int MAX_RESULT_PAGE_SIZE = 500;

    /** The one description every performing-laboratory result disclosure carries (Sonar S1192). */
    private static final String PERFORMED_HERE_REACH_DESCRIPTION =
        com.example.hms.service.recordaccess.CrossHospitalReachRecorder.LAB_RESULT_PERFORMED_HERE_DESCRIPTION;
    /** The description PatientLabResultServiceImpl accounts the same kind of read under. */
    private static final String TREATMENT_REACH_DESCRIPTION =
        "Cross-hospital lab result read on the treatment relationship";
    /** Who released a result that nobody released: the auto-verifier. */
    private static final String AUTO_RELEASE_DISPLAY = "Autoverification";
    /** How many of a patient's results for one test a trend shows. */
    private static final int TREND_WINDOW = 12;
    /** Fills the trend query's IN list in global view, where it must match nothing. */
    private static final UUID NO_HOSPITAL = new UUID(0L, 0L);
    private final com.example.hms.service.lab.LabOrderRoutingNotifier routingNotifier;
    private final AuditEventLogService auditEventLogService;
    private final com.example.hms.service.lab.LabOrderDuplicateCheck labOrderDuplicateCheck;
    /** QA D178: a released result lands in the ordering clinician's in-basket. */
    private final InBasketService inBasketService;
    /** QA D938 / D931: the patient's and the clinician's notice of a release or a correction. */
    private final com.example.hms.service.lab.LabResultReleaseNotifier releaseNotifier;
    /** r63 D2304: no release while the test's latest QC run is rejected, without a documented override. */
    private final LabQcReleaseGate qcReleaseGate;
    /** R116-P2-02: a reflex order no longer indicated is cancelled through the order's own cancel. */
    private final LabOrderService labOrderService;

    /**
     * Whether a normal-range result is released the moment it is saved, with
     * nobody attesting to it.
     *
     * <p><b>Default false, and that is deliberate (B5).</b> Release is the
     * laboratory saying "this number is correct and you may act on it"
     * ({@link com.example.hms.service.lab.LabResultAuthority#RELEASE_ROLES}
     * narrows who may say so). Auto-verification used to say it for every
     * non-abnormal result instantly, under the name "Autoverification", which
     * made the release gate decorative for the bulk of results. A hospital
     * whose analysers and delta checks justify auto-release turns this on with
     * {@code hms.lab.auto-verification.enabled=true}; until then a human
     * releases.
     */
    @Value("${hms.lab.auto-verification.enabled:false}")
    private boolean autoVerificationEnabled;

    /** Hibernate assigns the next workflow version on flush, including changes made by notification hooks. */
    private LabResultResponseDTO responseAfterWrite(LabResult result) {
        labResultRepository.flush();
        return labResultMapper.toResponseDTO(result);
    }

    @Override
    @Transactional
    public LabResultResponseDTO createLabResult(LabResultRequestDTO request, Locale locale) {
        return createLabResult(request, false, null);
    }

    @Override
    @Transactional
    public LabResultResponseDTO createIngestedLabResult(LabResultRequestDTO request,
                                                        UUID senderHospitalId,
                                                        Locale locale) {
        // The HL7 inbound adapter: the caller is an interface account posting
        // an ORU under a lab role, with no X-Hospital-Id and possibly no
        // assignment of its own. It is named explicitly rather than inferred
        // from "no scope resolves", which also fitted any ordinary staff user
        // holding two assignments who forgot the header. The hospital comes
        // from the allowlist entry the message's sending pair resolved to.
        return createLabResult(request, true, senderHospitalId);
    }

    /**
     * The tenant boundary for a new result: true when the caller is an
     * ingest account with no hospital scope of its own (the allowlist pin is
     * then the boundary), false when the order was compared against the
     * acting scope.
     */
    private boolean requireOrderReachable(LabOrder labOrder, boolean ingested, UUID senderHospitalId) {
        // THE tenant boundary on the ingest path. The sending pair in the
        // message header was resolved against the MLLP allowlist before we
        // were called, and senderHospitalId is the hospital that entry points
        // at; the order must be one that hospital handles, on B1's
        // ordering-or-performing predicate. Null (the sender identified itself
        // as nobody we know) never gets here: the gate above refused it with
        // this same 404 (and isHandledBy(null) is true, so it must), so
        // an unknown sender and an order at another hospital are one answer.
        //
        // This replaces a flag. Until now the ingest path decided whether to
        // waive the tenancy comparison from "does a hospital scope resolve for
        // this caller", which is not proof of a machine: a lab-role human with
        // no active assignment, or with two and no X-Hospital-Id, satisfies it
        // too. That waiver therefore sat behind a property defaulting to off,
        // which left the endpoint unusable by the interface accounts it exists
        // for. An allowlist entry is a real identity, so the waiver no longer
        // needs one.
        if (ingested && !labOrder.isHandledBy(senderHospitalId)) {
            throw new ResourceNotFoundException(LAB_ORDER_NOT_FOUND);
        }

        // An ingest caller with no hospital scope of its own. There is nothing
        // to compare the order against for them, which is why the allowlist
        // pin above is the boundary. A caller that HAS a scope is still
        // compared against it below, so an allowlisted sending facility never
        // widens what is reachable - it only narrows it.
        boolean unscopedIngest = ingested && !hasResolvableHospitalScope();

        // Same 404-not-403 tenancy comparison as every other single-row path
        // here (B11, on B1's ordering-or-performing predicate): a hospital on
        // neither side must not learn the order exists, let alone attach a
        // result to it.
        if (!unscopedIngest) {
            requireOrderInActiveHospital(labOrder);
        }
        return unscopedIngest;
    }

    private LabResultResponseDTO createLabResult(LabResultRequestDTO request,
                                                 boolean ingested,
                                                 UUID senderHospitalId) {
        // The ingest caller's own standing, settled BEFORE the order is read.
        // Every refusal in it depends on who is calling and which hospital the
        // message names, never on the order, and each one is the missing-order
        // 404 - so an order id that exists and one that does not get the same
        // answer however the caller stands.
        if (ingested) {
            requireIngestCallerAtSender(request, senderHospitalId);
        }

        // Read first, lock later. The write lock on the order is needed only
        // for the status decision further down, and taking it here held it
        // across the permission checks and — before the side effects moved
        // after the commit — across a blocking SMS gateway call.
        LabOrder labOrder = labOrderRepository.findById(request.getLabOrderId())
                .orElseThrow(() -> new ResourceNotFoundException(LAB_ORDER_NOT_FOUND));
        boolean unscopedIngest = requireOrderReachable(labOrder, ingested, senderHospitalId);
        // QA D820: an order voided as entered in error takes no result: it
        // would be saved and then never load (LabResult's restriction).
        if (labOrder.getStatus() == LabOrderStatus.ENTERED_IN_ERROR) {
            throw new com.example.hms.exception.FieldBusinessException("labOrderId", "lab.order.enteredInError");
        }

        Hospital hospital = extractHospitalFromLabOrder(labOrder);
        // requireActiveHospitalId THROWS when nothing resolves, which is an
        // interface account's normal state; a null acting hospital then means
        // "no scope to judge against", which the helpers below already handle.
        UUID actingHospitalId = unscopedIngest ? null : roleValidator.requireActiveHospitalId();
        // QA D4150: the result of an order sent to another laboratory is entered there. A message from an
        // analyzer is judged by the hospital that sent it (whoever relays it), a typed result by where it is typed.
        requireEnteredByPerformingLab(labOrder,
            ingested && senderHospitalId != null ? senderHospitalId : actingHospitalId);

        // Who may record THIS test's result. Role alone cannot answer it: a
        // nurse recording a bedside glucose is doing their job, and the same
        // nurse typing in a chemistry panel is not. The gate reads the test's
        // point-of-care flag, which is why it lives here rather than in the
        // controller annotation — the annotation runs before the order and
        // its test are loaded.
        labResultEntryGuard.requireMayEnterResult(labOrder.getLabTestDefinition());
        java.util.List<com.example.hms.model.LabResultComponent> panelValues = java.util.List.of();
        if (!ingested) {
            panelValues = checkInteractiveEntry(request, labOrder);
        } else {
            // r63: components are entered by a person; an analyzer sends one OBX per analyte.
            request.setComponents(null);
        }
        requireResultValue(request, panelValues);

    UUID currentUserId = authService.getCurrentUserId();
    // Never skipped, including for an unscoped ingest caller. It used to be,
    // on the premise that an interface account holds no role anywhere - but
    // "holds no role anywhere" also describes a lab technician whose
    // assignments were revoked this morning and whose token has not expired
    // yet. Roles are baked into the token at login; this check is not, it asks
    // the database for an ACTIVE assignment. Skipping it therefore handed an
    // offboarded technician a write, needing only a well-known analyzer pair
    // to quote, and an allowlist entry cannot tell them apart because the
    // sending pair is plaintext the caller types into the body.
    //
    // An unscoped ingest caller is judged at the hospital its allowlist entry
    // names, since that is the only hospital anything about this request
    // points at. A genuine interface account passes by being provisioned the
    // way every other actor in this system is: a lab role at the hospital it
    // sends for. It already has to name an assignment that hospital handles,
    // so this asks for nothing it was not already carrying.
    validateLabResultAuthor(currentUserId, unscopedIngest
        ? senderHospitalId
        : authorityHospitalId(labOrder, hospital, actingHospitalId));

        // An interface principal has no acting hospital, so the acting-hospital
        // comparison below would wave any tenant's assignment through and put
        // that staff member's name on the result and in the response. The
        // order is the anchor instead: the assignment must belong to a
        // hospital that handles it (ordering or performing, B1's predicate).
        UserRoleHospitalAssignment assignment = unscopedIngest
            ? requireAssignmentHandlingOrder(request.getAssignmentId(), labOrder)
            : requireAssignmentAtActingHospital(request.getAssignmentId(), actingHospitalId);

        // From here to the status write the order row is LOCKED. The
        // duplicate check belongs inside it: run before the lock, two
        // concurrent retries both saw no existing row and both inserted —
        // precisely the double record this check exists to prevent.
        LabOrder lockedOrder = labOrderRepository.findWithLockById(labOrder.getId()).orElse(labOrder);
        // The locking finder hands back the instance this persistence context
        // loaded above, unlocked, and Hibernate does not refresh its fields,
        // so the entity's status can predate the lock. The committed value
        // comes from a scalar projection, which is not served from the
        // first-level cache.
        LabOrderStatus committedStatus = labOrderRepository.findStatusById(lockedOrder.getId());
        if (!ingested) {
            // QA D1392 class: a result is not typed onto an order the clinician
            // cancelled. An analyser's late ORU stays recorded without moving the
            // order (LabOrderLifecycle.statusAfterNewResult): the machine did run it.
            if (committedStatus == LabOrderStatus.CANCELLED) {
                throw new com.example.hms.exception.FieldBusinessException("labOrderId", "lab.order.cancelledNoResult");
            }
            requireSpecimenTaken(committedStatus, lockedOrder, labSpecimenRepository);
        }

        // QA D708 (round 10) narrows what follows: an order is one test
        // definition, one analyte, and the portal enters one value for it. A
        // second plain result on it is refused below, by the live-result check;
        // a correction names the result it replaces. Only the ingest path,
        // whose ORU carries one OBX per analyte, records several rows.
        // A retried post records a second result, deliberately. Detecting the
        // retry meant comparing the fields a request carries, and the portal's
        // entry form carries too few to tell two results apart: no analyte
        // code, a minute-precision result date, usually blank notes. Two
        // analytes of one order entered in the same minute with the same value
        // and unit therefore collapsed, and the endpoint answered 201 with
        // somebody else's row — a result silently lost. A duplicate row is
        // visible, correctable and moves the order to RESULTED, which the
        // compare-and-set below handles and a release corrects; a dropped
        // result is none of those things.
        // Replay protection, ingest only. The interactive path stays
        // dedup-free on purpose (its form cannot describe a result precisely
        // enough to tell a retry from a second analyte), but the HL7 adapter
        // is the one caller that genuinely retransmits, and a retransmission
        // reuses MSH-3, MSH-4 and MSH-10 — the triple the MLLP path already
        // recognises. Without this a resent message doubled the result, the
        // critical alert, the SMS and the outbound message.
        if (ingested) {
            java.util.Optional<LabResult> alreadyRecorded = findRecordedMessage(request);
            if (alreadyRecorded.isPresent()) {
                LabResult existing = alreadyRecorded.get();
                // Ids and nothing else. The control id, the sending
                // application and the sending facility all come off the
                // message, so a caller could put newlines and control
                // characters in them and forge log entries; the result id
                // identifies the row just as well and cannot be authored.
                LOG.info("An HL7 ORU that was already recorded as result {} arrived again; not recorded twice",
                    existing.getId());
                initialiseTestDefinition(existing.getLabOrder());
                return labResultMapper.toResponseDTO(existing);
            }
        }

        LabResult superseded = null;
        String correctionReason = null;
        if (!ingested) {
            superseded = requireSupersedable(request.getSupersedesResultId(), lockedOrder);
            requireNoLiveResult(superseded, lockedOrder);
            correctionReason = requireCorrectionReason(superseded, request.getCorrectionReason());
        }
        if (!ingested && (assignment.getUser() == null || !Objects.equals(currentUserId, assignment.getUser().getId()))) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.noRoleHere");
        }
        LabResult result = labResultMapper.toEntity(request, labOrder, assignment);
        if (!ingested) {
            // Ingest-only fields: a hand-entered result is nobody's
            // preliminary and arrived on no message, whatever a client sent.
            result.setTestCode(null);
            result.setSourceSendingApplication(null);
            result.setSourceSendingFacility(null);
            result.setSourceMessageControlId(null);
            // QA D286: a positive qualitative answer is abnormal. An ingested
            // result keeps the analyzer's own OBX-8 flag.
            result.setAbnormalFlag(LabResultValueRules.flagFor(result.getResultValue(), null, result.getAbnormalFlag()));
            // QA D1095: units come from the test definition; a blank one is the definition's.
            result.setResultUnit(LabResultMapper.unitOrTestUnit(result.getResultUnit(), labOrder.getLabTestDefinition()));
            if (panelValues.isEmpty()) {
                requireGradableUnit(result);
            }
            if (!panelValues.isEmpty()) {
                // r63: a panel's values are its components; the summary line carries no unit or flag of its own.
                result.setComponents(panelValues);
                result.setResultUnit(null);
                result.setAbnormalFlag(null);
            }
        }
        if (superseded != null) {
            result.setSupersedesResultId(superseded.getId());
        }
        // QA D4143: the reason of a correction, and of nothing else, whatever a client sent.
        result.setCorrectionReason(correctionReason);
        LabResult saved = labResultRepository.save(result);
        // The released row is NOT marked superseded here: an unreleased (or
        // later deleted) correction must not withdraw the value clinicians
        // act on. The back-link is written when the correction is released.

        // An entered result IS the order's RESULTED state (B2). Nothing else
        // advanced the order, so released results never reached the ordering
        // doctor's review queue, which keys on COMPLETED. A result landing on
        // a COMPLETED order (a correction, a late analyte) re-opens it: the
        // doctor must see the order as having something new to review.
        //
        // Written as a compare-and-set STATEMENT, not through the entity: the
        // instance's snapshot predates the lock, and when the target equals
        // that snapshot value (snapshot RESULTED, database COMPLETED, target
        // RESULTED) the dirty check sees no change and flushes nothing — the
        // re-open vanished and the order stayed COMPLETED.
        moveStatus(lockedOrder.getId(), committedStatus,
            LabOrderLifecycle.statusAfterNewResult(committedStatus));
        // One severity for both decisions below. The REST path never sets
        // abnormalFlag (no DTO field; only MLLP populates it), so gating
        // auto-release on the flag alone released critical manual results.
        String severity = severityOf(saved);
        performAutoVerification(saved, severity);
        LabResult supersededOnRelease = null;
        if (saved.isReleased()) {
            auditAutoReleaseAfterCommit(saved, lockedOrder);
            supersededOnRelease = linkCorrectionOnRelease(saved, lockedOrder, currentUserId);
            completeOrderIfAllReleased(lockedOrder);
            // R116-P2-02: a reflex test follows a validated result; one only entered fires nothing.
            reflexOnValidatedResult(saved);
        }

        // P0 #5 — critical values must reach the ordering provider. This runs
        // IN this transaction: the alert row and the criticalNotifiedAt stamp
        // are local writes, so they commit with the result and no restart can
        // lose them. The service defers only its SMS, which is the blocking
        // network hop.
        criticalValueNotificationService.notifyIfCritical(saved, severity);
        if (saved.isReleased()) {
            // QA D938 / D931: an auto-verified result is released here, and a
            // release tells the same people whichever path performed it.
            announceRelease(saved, supersededOnRelease);
        }

        // The outbound message is queued IN this transaction too. It was
        // deferred to after the commit for a moment, which quietly made it
        // losable: a crash or a failed REQUIRES_NEW between commit and
        // callback drops it for good, because the dispatcher only sends rows
        // that exist and nothing re-derives them from the result. Enqueuing
        // here is the outbox pattern as intended — row and result commit
        // together or not at all — and it costs nothing to hold: building an
        // ORU message is local work, not a network hop. (The SMS is the
        // network hop, and that is what waits for the commit.) Reconciliation
        // was the alternative; a periodic job that re-derives missing rows is
        // more moving parts for a guarantee one transaction already gives.
        instrumentOutboxService.enqueueResultObservation(saved);

        return responseAfterWrite(saved);
    }

    /**
     * The mapper's reference-range verdict (NORMAL / LOW / HIGH / UNSPECIFIED),
     * or null when it cannot map.
     *
     * <p>The mapper answers UNSPECIFIED for a test definition it finds
     * uninitialised, and the order's definition is LAZY: on a laboratory
     * role's entry nothing has touched it yet at this point (the entry guard
     * reads it only for bedside roles), so without the explicit initialise a
     * potassium of 50 read as "unspecified" here and as HIGH in the response.
     */
    private String severityOf(LabResult result) {
        initialiseTestDefinition(result.getLabOrder());
        LabResultResponseDTO dto = labResultMapper.toResponseDTO(result);
        return dto != null ? dto.getSeverityFlag() : null;
    }

    /**
     * The result this exact message already produced, if it has.
     *
     * <p>Scoped to the order in the request, and that scope is the whole
     * security of it. The three message values come off the request body
     * here — unlike the MLLP path, which has resolved the sending analyzer
     * to a hospital before it asks — so an unscoped lookup let a caller
     * write an MSH copying another hospital's analyzer, facility and control
     * id, match that hospital's row, and be handed it back in full, patient
     * name and value included. Inside one order there is nothing to leak:
     * the caller's own tenancy check already covers it.
     *
     * <p>The composite is still what HL7 v2 guarantees — MSH-10 is unique
     * only within a sending system, so two analyzers may legitimately emit
     * the same control id — and the partial unique index from V98 still
     * backs it.
     */
    private java.util.Optional<LabResult> findRecordedMessage(LabResultRequestDTO request) {
        if (request.getSourceMessageControlId() == null
                || request.getSourceMessageControlId().isBlank()) {
            return java.util.Optional.empty();
        }
        return labResultRepository
            .findFirstByLabOrder_IdAndSourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                request.getLabOrderId(),
                request.getSourceSendingApplication(),
                request.getSourceSendingFacility(),
                request.getSourceMessageControlId());
    }

    /**
     * The mapper reads the order's test definition for the test name and code,
     * the reference ranges and the severity it derives from them, and treats
     * an uninitialised one as absent — so anything mapping a result has to
     * touch it first while the session is open.
     */
    private void initialiseTestDefinition(LabOrder labOrder) {
        if (labOrder != null && labOrder.getLabTestDefinition() != null) {
            org.hibernate.Hibernate.initialize(labOrder.getLabTestDefinition());
        }
    }

    /**
     * The ONLY writer of a lab order's status on this service's paths.
     *
     * <p>A compare-and-set statement, never a field on a managed entity. Two
     * reasons, both learned the hard way in this PR. The instance these paths
     * hold was loaded before the row was locked, so its snapshot predates the
     * lock: writing through it silently flushes nothing when the target
     * happens to equal the snapshot value, and flushes a full-row UPDATE
     * otherwise — reverting whatever another transaction changed in any other
     * column meanwhile. {@code expected} is the status read under the lock, so
     * a row somebody else moved is reported, not overwritten.
     *
     * @return whether the order moved
     */
    private boolean moveStatus(UUID orderId, LabOrderStatus expected, LabOrderStatus target) {
        if (orderId == null || target == null || target == expected) {
            return false;
        }
        int moved = labOrderRepository.updateStatusFrom(orderId, expected, target);
        if (moved == 0) {
            LOG.info("Lab order {} moved from {} while its result was being recorded; status left alone",
                orderId, expected);
        }
        return moved > 0;
    }

    /**
     * The order is COMPLETED once every one of its results is released — the
     * point at which the ordering doctor's review queue picks it up.
     *
     * <p>"Every result" means every result that exists when the release
     * lands. A LabOrder names exactly one {@code LabTestDefinition}
     * ({@code @ManyToOne}), so the common case is one result per order;
     * reflex tests are separate child orders. A result that arrives later
     * (a correction, an extra analyte) re-opens the order to RESULTED in
     * {@code createLabResult}, so completing early is never final.
     *
     * <p>The order row is locked ({@code PESSIMISTIC_WRITE}) first, which
     * serialises two concurrent releases of the last two results; what then
     * fixes the race is the RE-QUERY of the results underneath that lock —
     * the second release re-reads them after the first has committed and sees
     * its sibling released. (The lock alone would not: the locking finder
     * returns the order instance this persistence context already has, with
     * the field values it was loaded with.)
     *
     * <p>Because that instance can be stale, the committed status is read
     * under the lock before deciding. A cancellation that landed while this
     * transaction worked is a decision somebody made, and completing over it
     * would erase it.
     *
     * @return whether the order's status moved
     */
    private boolean completeOrderIfAllReleased(LabOrder labOrder) {
        if (labOrder == null || labOrder.getId() == null) {
            return false;
        }
        labOrderRepository.findWithLockById(labOrder.getId());
        UUID orderId = labOrder.getId();
        // Everything below decides from the status the DATABASE holds, read
        // under that lock. Deciding from the loaded instance meant a
        // concurrent re-open was invisible: the order was advanced from a
        // stale value and stranded with every result released and nothing
        // left to move it.
        LabOrderStatus committedStatus = labOrderRepository.findStatusById(orderId);
        if (committedStatus == LabOrderStatus.CANCELLED || committedStatus == LabOrderStatus.ENTERED_IN_ERROR) {
            LOG.debug("Lab order {} was cancelled or voided while its result was being released; not completing",
                orderId);
            return false;
        }
        List<LabResult> results = labResultRepository.findByLabOrder_Id(orderId);
        // #720's rule, kept: a preliminary row the lab has since finalised and
        // released is not work still outstanding — it is a record of what the
        // analyzer said first. Left counted, it would hold the order open for
        // ever, since nobody will ever release a superseded preliminary.
        if (com.example.hms.service.lab.LabOrderCompletion.allReleased(results,
                labResultRepository.countPendingCulturesForOrder(orderId) == 0, false)) {
            // ...and #721's writer: the status is written by the compare-and-set
            // statement, decided on the value committed under the lock.
            return moveStatus(orderId, committedStatus,
                LabOrderLifecycle.statusAfterAllResultsReleased(committedStatus));
        }
        return false;
    }

    /**
     * The ingest path's gate on the caller, run before the order is read.
     *
     * <p>Two rules, by whether the caller has a hospital scope of their own
     * (a verified super-admin is exempt from both, as from every other author
     * check here):
     * <ul>
     *   <li><b>Unscoped</b> (no active assignment, or several and no
     *       {@code X-Hospital-Id}): nothing of their own to compare the order
     *       against, so the hospital the message names is the only anchor.
     *       They must hold a live lab or clinical role at THAT hospital, and
     *       {@code X-Assignment-Id} must be their own active assignment there.
     *       A caller with no active assignment anywhere fails the role check,
     *       so they are refused up front.</li>
     *   <li><b>Scoped</b>: the acting-hospital comparisons after the lookup
     *       stay the boundary, unchanged, so a lab user acting at the ordering
     *       hospital can still post the performing laboratory's message for an
     *       order both handle. Only {@code X-Assignment-Id} is added here: it
     *       must be their own active assignment (at the acting hospital, which
     *       the check after the lookup still enforces).</li>
     * </ul>
     *
     * <p>Why before the lookup, and why every refusal is the missing-order
     * 404: the sending pair is plaintext in the body, so a caller can quote
     * any hospital's allowlisted pair. When an unscoped caller was judged
     * after the order was read, one with no assignment at that hospital got
     * 400 ("no lab or clinical role") for an order id that hospital handles
     * and 404 for any other id - which confirmed which order ids exist.
     * Decided here, the answer cannot depend on the order at all. A scoped
     * caller's later refusals are only reachable for orders their own
     * hospital handles, so they reveal nothing.
     *
     * <p>The role check is the database lookup, not {@code
     * validateLabResultAuthor}: that one waves through a token carrying the
     * super-admin authority, which is not the verified signal, and a bypass
     * here would put the post-lookup checks back in front of such a caller.
     */
    private void requireIngestCallerAtSender(LabResultRequestDTO request, UUID senderHospitalId) {
        if (senderHospitalId == null) {
            throw new ResourceNotFoundException(LAB_ORDER_NOT_FOUND);
        }
        if (roleValidator.isSuperAdminFromJwtClaim()) {
            return;
        }
        boolean unscoped = !hasResolvableHospitalScope();
        UUID currentUserId = authService.getCurrentUserId();
        if (currentUserId == null
                || (unscoped && !holdsLabResultAuthorRole(currentUserId, senderHospitalId))) {
            throw new ResourceNotFoundException(LAB_ORDER_NOT_FOUND);
        }
        UserRoleHospitalAssignment named = request.getAssignmentId() == null
            ? null
            : assignmentRepository.findById(request.getAssignmentId()).orElse(null);
        boolean ownLiveAssignment = named != null
            && Boolean.TRUE.equals(named.getActive())
            && named.getUser() != null
            && currentUserId.equals(named.getUser().getId());
        boolean atSender = named != null
            && named.getHospital() != null
            && senderHospitalId.equals(named.getHospital().getId());
        if (!ownLiveAssignment || (unscoped && !atSender)) {
            throw new ResourceNotFoundException(LAB_ORDER_NOT_FOUND);
        }
    }

    /**
     * Can a hospital scope be resolved for this caller at all?
     *
     * <p>Mirrors the branches {@code requireActiveHospitalId} takes before it
     * gives up and throws: a real super-admin, an explicit {@code
     * X-Hospital-Id} context, or a single active assignment. False means an
     * interface principal — nothing to compare an order against. It is one
     * half of the ingest exemption, never the whole of it.
     */
    private boolean hasResolvableHospitalScope() {
        com.example.hms.security.context.HospitalContext ctx =
            com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty();
        return ctx.isSuperAdmin()
            || ctx.getActiveHospitalId() != null
            || roleValidator.isSuperAdminFromAuth()
            || roleValidator.getCurrentHospitalId() != null;
    }

    /**
     * The 404-not-403 tenancy comparison for the order a result hangs off
     * (B11), on B1's predicate: the ordering hospital and the laboratory
     * performing the order both handle it. Comparing on the ordering hospital
     * alone would refuse the performing laboratory the very result paths B1
     * exists to open. A third hospital must not learn the order exists, let
     * alone attach a result to it.
     */
    private void requireOrderInActiveHospital(LabOrder labOrder) {
        // isHandledBy(null) is true, so the null-scope rule has to be applied
        // before it: only a verified super-admin may attach across tenants.
        if (!labOrder.isHandledBy(actingHospitalOrVerifiedGlobalView(LAB_ORDER_NOT_FOUND))) {
            throw new ResourceNotFoundException(LAB_ORDER_NOT_FOUND);
        }
    }

    /**
     * Whether this row reached us from an external analyzer, and so must not
     * be transmitted back to one.
     *
     * <p>Shares {@link SupersededLabResults#cameFromAnAnalyzer}, which asks the
     * same question for a different purpose — which rows the pre-V164 pairing
     * fallback may govern. One predicate, so a sender that identifies itself
     * in an unusual way cannot be an analyzer to one of them and ours to the
     * other.
     */
    private static boolean wasIngestedFromAnAnalyzer(LabResult labResult) {
        return SupersededLabResults.cameFromAnAnalyzer(labResult);
    }

    @Override
    @Transactional(readOnly = true)
    public LabResultResponseDTO getLabResultById(UUID id, Locale locale) {
        return readLabResultById(id, true);
    }

    @Override
    @Transactional(readOnly = true)
    public LabResultResponseDTO getLabResultById(UUID id, Locale locale, boolean includeUnreleased) {
        return readLabResultById(id, includeUnreleased);
    }

    private LabResultResponseDTO readLabResultById(UUID id, boolean includeUnreleased) {
        LabResult labResult = labResultRepository.findById(id)
            // QA D741: outside the laboratory a superseded row or a legacy
            // duplicate is not the result, judged against its order's rows.
            .filter(r -> includeUnreleased || isCurrentForReader(r))
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));

        requireResultInActiveHospital(labResult);

        // The result and the trend around it are one read, accounted once.
        List<LabResult> trend = readableTrendFor(labResult, includeUnreleased);
        recordReadReach(List.of(labResult), trend);

        LabResultResponseDTO response = labResultMapper.toResponseDTO(labResult);
        response.setTrendHistory(toTrendPoints(trend));
        addDetailContext(response, labResult.getLabOrder());
        addSupersededValue(response, labResult);
        return response;
    }

    /**
     * r44: the context the result's detail drawer shows when it is recorded:
     * the collected specimen (its type and collection time) and the performing
     * laboratory of an outsourced order. Read here, on the single-result read,
     * so the list query is not charged a specimen and hospital fetch per row.
     * A rejected or never-collected specimen is not "the" specimen; of the
     * collected ones the latest collection is shown.
     */
    private void addDetailContext(LabResultResponseDTO response, LabOrder order) {
        if (order == null) {
            return;
        }
        if (order.getId() != null) {
            labSpecimenRepository.findByLabOrder_Id(order.getId()).stream()
                .filter(Objects::nonNull)
                .filter(s -> s.getStatus() != com.example.hms.enums.LabSpecimenStatus.REJECTED)
                .filter(s -> s.getCollectedAt() != null)
                .max(Comparator.comparing(com.example.hms.model.LabSpecimen::getCollectedAt))
                .ifPresent(specimen -> {
                    response.setSpecimenType(specimen.getSpecimenType());
                    response.setSpecimenCollectedAt(specimen.getCollectedAt());
                    response.setSpecimenCollectedBeforeOrderReason(specimen.getCollectedBeforeOrderReason());
                });
        }
        Hospital performing = order.getPerformingHospital();
        if (performing != null) {
            response.setPerformingLabName(performing.getName());
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultResponseDTO> getAllLabResults(Locale locale) {
        UUID currentUserId = authService.getCurrentUserId();

        if (authService.hasRole(ROLE_SUPER_ADMIN)) {
            return labResultRepository.findAll().stream()
                .map(labResultMapper::toResponseDTO)
                .toList();
        }

        List<UserRoleHospitalAssignment> assignments = assignmentRepository.findByUser_IdAndActiveTrue(currentUserId);
        if (assignments.isEmpty()) {
            return List.of();
        }

        Set<UUID> hospitalIds = assignments.stream()
            .map(UserRoleHospitalAssignment::getHospital)
            .filter(Objects::nonNull)
            .map(Hospital::getId)
            // The hospital the request acts at, not every hospital the caller works at.
            .filter(hospitalId -> !com.example.hms.security.tenant.TenantOwnership.actsAtAnotherHospitalThan(hospitalId))
            .collect(Collectors.toSet());

        if (hospitalIds.isEmpty()) {
            return List.of();
        }

        List<LabResult> results = labResultRepository.findHandledByHospitals(hospitalIds);
        recordPerformedHereReach(results);
        return results.stream()
            .map(labResultMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabResultResponseDTO> getLabResultsPage(Pageable pageable, Locale locale) {
        return readLabResultsPage(pageable, null, null, true);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabResultResponseDTO> getLabResultsPage(Pageable pageable, Locale locale,
                                                        UUID patientId, boolean includeUnreleased) {
        return readLabResultsPage(pageable, patientId, null, includeUnreleased);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabResultResponseDTO> getLabResultsPage(Pageable pageable, Locale locale,
                                                        UUID patientId, UUID labOrderId, boolean includeUnreleased) {
        return readLabResultsPage(pageable, patientId, labOrderId, includeUnreleased);
    }

    private Page<LabResultResponseDTO> readLabResultsPage(Pageable pageable, UUID patientId, UUID labOrderId,
                                                          boolean includeUnreleased) {
        // QA D781: the labOrderId filter was ignored and every result of the hospital came back.
        boolean anyOrder = labOrderId == null;
        // QA D1361: the portal reads every page of this list with no sort, and
        // the query has no ORDER BY - PostgreSQL broke the order differently for
        // each OFFSET (16 of 202 results twice, 16 never). Newest result first;
        // StablePageOrderConfig closes any order with the unique id.
        Pageable ordered = newestResultFirst(pageable);
        UUID orderParam = anyOrder ? NO_HOSPITAL : labOrderId;
        UUID hospitalId = listScopeOrVerifiedGlobalView();
        if (hospitalId == null) {
            // Verified super-admin in global view. QA D211 (round 5): this
            // branch applied neither the patientId filter nor released-only.
            return currentForReader(labResultRepository.findAllForReader(!includeUnreleased, patientId == null,
                    patientId == null ? NO_HOSPITAL : patientId, anyOrder, orderParam,
                    com.example.hms.utility.PageBounds.atMost(ordered, MAX_RESULT_PAGE_SIZE)), includeUnreleased)
                .map(labResultMapper::toResponseDTO);
        }
        Page<LabResult> page = currentForReader(labResultRepository.findHandledByHospitalForReader(hospitalId,
            !includeUnreleased, patientId == null, patientId == null ? NO_HOSPITAL : patientId, anyOrder, orderParam,
            com.example.hms.utility.PageBounds.atMost(ordered, MAX_RESULT_PAGE_SIZE)), includeUnreleased);
        recordPerformedHereReach(page.getContent());
        return page.map(labResultMapper::toResponseDTO);
    }

    /** QA D1361: the caller's sort, or newest result first when it sent none. */
    static Pageable newestResultFirst(Pageable pageable) {
        if (pageable == null || pageable.isUnpaged() || pageable.getSort().isSorted()) {
            return pageable;
        }
        return org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
            org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, FIELD_RESULT_DATE));
    }

    /** QA D741: released, and current against every row of its order. */
    private boolean isCurrentForReader(LabResult row) {
        LabOrder order = row.getLabOrder();
        List<LabResult> siblings = order == null || order.getId() == null
            ? List.of() : labResultRepository.findByLabOrder_Id(order.getId());
        return ClinicalLabResultView.isReleasedAndCurrent(row, siblings);
    }

    /**
     * QA D741: the query drops unreleased rows, rows with a back-link and rows
     * a released correction names; a legacy duplicate carries no link at all,
     * so each page is judged again against every row of its orders.
     */
    private Page<LabResult> currentForReader(Page<LabResult> page, boolean includeUnreleased) {
        if (includeUnreleased || page.isEmpty()) {
            return page;
        }
        List<LabResult> kept = ClinicalLabResultView.releasedAndCurrentAmongOrders(page.getContent(),
            labResultRepository::findByLabOrder_IdIn);
        long hiddenHere = (long) page.getNumberOfElements() - kept.size();
        return new org.springframework.data.domain.PageImpl<>(kept, page.getPageable(),
            Math.max(kept.size(), page.getTotalElements() - hiddenHere));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<LabResultResponseDTO> getPendingRelease(Pageable pageable, Locale locale) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // A release worklist is one hospital's queue; the global view has none.
            throw new BusinessException("lab.result.releaseScopeRequired");
        }
        // B1: a laboratory releases what it ran, so an order another hospital
        // sent here belongs on this queue — releasing it is exactly what the
        // performing laboratory is for. Unlike every other lab-side read this
        // one is NOT the ordering-OR-performing predicate: an outsourced
        // result waits on the performing laboratory's queue alone, because
        // putting it on both invited the ordering hospital to sign off work
        // its laboratory never did.
        Page<LabResult> page = labResultRepository.findPendingReleaseHandledBy(hospitalId,
            com.example.hms.utility.PageBounds.atMost(pageable, MAX_RESULT_PAGE_SIZE));
        recordPerformedHereReach(page.getContent());
        java.util.Map<String, java.util.Optional<com.example.hms.model.LabQcEvent>> holdsByTest = new java.util.HashMap<>();
        return page.map(result -> withReleaseContext(labResultMapper.toResponseDTO(result), result, holdsByTest));
    }

    /**
     * r65 D2613 / D2614: what the release dialog needs before it is filled:
     * the QC run holding the release (read once per test on the page, the
     * gate's own reading) and the patient's identifiers for the critical call.
     */
    private LabResultResponseDTO withReleaseContext(
            LabResultResponseDTO dto, LabResult result,
            java.util.Map<String, java.util.Optional<com.example.hms.model.LabQcEvent>> holdsByTest) {
        LabOrder order = result.getLabOrder();
        if (order == null) {
            return dto;
        }
        com.example.hms.model.Patient patient = order.getPatient();
        if (patient != null) {
            UUID orderingHospitalId = order.getHospital() != null ? order.getHospital().getId() : null;
            dto.setPatientMrn(patient.getMrnForHospital(orderingHospitalId));
            dto.setPatientDateOfBirth(patient.getDateOfBirth());
            dto.setPatientGender(patient.getGender());
        }
        UUID testId = order.getLabTestDefinition() != null ? order.getLabTestDefinition().getId() : null;
        java.util.Optional<com.example.hms.model.LabQcEvent> hold = testId == null
            ? qcReleaseGate.blockingRun(order)
            : holdsByTest.computeIfAbsent(LabQcReleaseGate.runningHospitalId(order) + ":" + testId,
                key -> qcReleaseGate.blockingRun(order));
        hold.ifPresent(run -> dto.setQcHold(LabResultResponseDTO.LabQcHoldDTO.builder()
            .runId(run.getId())
            .qcLevel(run.getQcLevel() != null ? run.getQcLevel().name() : null)
            .recordedAt(run.getRecordedAt())
            .recordedBy(run.getRecordedByDisplay())
            .sdFlag(run.getSdFlag())
            .build()));
        return dto;
    }

    @Override
    @Transactional
    public LabResultResponseDTO returnForCorrection(UUID id, String reason, Long workflowVersion) {
        LabResult result = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        requireResultInActiveHospital(result);
        LabOrder order = result.getLabOrder();
        UUID hospital = runningHospitalId(order, extractHospitalFromLabOrder(order));
        UUID actor = authService.getCurrentUserId();
        UUID active = roleValidator.requireActiveHospitalId();
        validateReleasePermissions(actor, hospital, active);
        if (!Objects.equals(active, hospital)) {
            throw new BusinessException("lab.result.releaseOtherLab");
        }
        requireWorkflowVersion(result, workflowVersion);
        requireNotReleased(result);
        requireWaiting(result);
        if (LabResultMapper.enteredByUserIdOf(result) == null) {
            throw new BusinessException("lab.result.noAuthor");
        }
        requireIndependentReviewer(result, actor);
        String trimmed = reason == null ? "" : reason.strip();
        if (trimmed.isEmpty() || trimmed.length() > 500) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "lab.result.returnReason");
        }
        result.setReturnReason(trimmed);
        withdrawSignature(result);
        labResultRepository.save(result);
        auditWorkflow(result, actor, hospital, AuditEventRequestDTO.builder()
            .eventType(AuditEventType.LAB_RETURN_REASON).eventDescription("Reason for laboratory result return"), java.util.Map.of("reason", trimmed));
        routingNotifier.notifyReturnedResult(hospital, LabResultMapper.enteredByUserIdOf(result));
        return responseAfterWrite(result);
    }

    private static void requireIndependentReviewer(LabResult labResult, UUID actorId) {
        if (LabResultMapper.enteredBy(labResult, actorId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.secondReviewer");
        }
    }

    private static void requireWorkflowVersion(LabResult result, Long displayed) {
        if (displayed == null) {
            throw new com.example.hms.exception.FieldBusinessException("workflowVersion", "lab.result.versionRequired");
        }
        if (displayed.longValue() != result.getWorkflowVersion()) {
            throw new ConflictException(com.example.hms.utility.MessageUtil.resolveOrRaw("lab.result.staleReview"));
        }
    }

    private static void requireWaiting(LabResult result) {
        if (result.getReturnReason() != null) {
            throw new BusinessException("lab.result.correctionPending");
        }
    }

    /**
     * Written once the change is committed. The audit writer's own transaction can still fail as it commits, and
     * an exception here would answer the reader with an error for a change that was saved: it is logged instead.
     */
    private void logAfterCommit(AuditEventRequestDTO event) {
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(event);
            } catch (RuntimeException ex) {
                LOG.warn("Audit row {} not written for {} {}: {}", event.getEventType(), event.getEntityType(),
                    event.getResourceId(), ex.getClass().getSimpleName());
            }
        });
    }

    private void auditWorkflow(LabResult result, UUID actor, UUID hospital,
                               AuditEventRequestDTO.AuditEventRequestDTOBuilder builder,
                               java.util.Map<String, Object> details) {
        LabOrder order = result.getLabOrder();
        AuditEventRequestDTO event = builder.userId(actor).hospitalId(hospital).status(AuditStatus.SUCCESS)
            .patientId(order.getPatient() == null ? null : order.getPatient().getId())
            .entityType(LAB_RESULT_REFERENCE_TYPE).resourceId(result.getId().toString())
            .details(details).build();
        logAfterCommit(event);
    }

    private static List<String> changedFields(LabResult result, LabResultRequestDTO request,
                                               List<com.example.hms.model.LabResultComponent> components) {
        List<String> fields = new java.util.ArrayList<>();
        if (!Objects.equals(result.getResultValue(), request.getResultValue())) fields.add("resultValue");
        if (!Objects.equals(result.getResultUnit(), request.getResultUnit())) fields.add("resultUnit");
        if (!Objects.equals(result.getComponents() == null ? List.of() : result.getComponents(), components)) {
            fields.add("components");
        }
        if (!Objects.equals(result.getResultDate(), request.getResultDate())) fields.add("resultDate");
        if (!Objects.equals(result.getNotes(), request.getNotes())) fields.add("notes");
        return List.copyOf(fields);
    }

    @Override
    @Transactional
    public LabResultResponseDTO updateLabResult(UUID id, LabResultRequestDTO request, Locale locale) {
    LabResult labResult = labResultRepository.findById(id)
        .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));

        // Hospital scope enforcement
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        requireResultInActiveHospital(labResult);
        UUID author = authService.getCurrentUserId();
        if (!LabResultMapper.enteredBy(labResult, author) || labResult.getLabOrder() == null
                || !labResult.getLabOrder().getId().equals(request.getLabOrderId())) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.returnRequired");
        }
        if (!mayCorrect(labResult, author, activeHospitalId)) {
            throw new ResourceNotFoundException(LAB_RESULT_NOT_FOUND);
        }
        requireWorkflowVersion(labResult, request.getWorkflowVersion());
        requireNotReleased(labResult);
        if (labResult.getReturnReason() == null) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.returnRequired");
        }
        String reason = labResult.getReturnReason();

        // Amending a result is entering one. Same gate — otherwise a bedside
        // role blocked from creating a lab-performed result could simply
        // overwrite an existing one instead.
        labResultEntryGuard.requireMayEnterResult(
            labResult.getLabOrder() != null ? labResult.getLabOrder().getLabTestDefinition() : null);

        LabOrder labOrder = labOrderRepository.findById(request.getLabOrderId())
                .orElseThrow(() -> new ResourceNotFoundException(LAB_ORDER_NOT_FOUND));

        Hospital hospital = extractHospitalFromLabOrder(labOrder);
        if (!labOrder.isHandledBy(activeHospitalId)) {
            throw new ResourceNotFoundException("laborder.notfound");
        }
        // QA D4150: nor is it edited by the laboratory that sent the order out.
        requireEnteredByPerformingLab(labOrder, activeHospitalId);
        // QA D6501: the order the amended result now names is judged too, so a
        // bedside result cannot be re-pointed at a laboratory test.
        labResultEntryGuard.requireMayEnterResult(labOrder.getLabTestDefinition());
        request.setResultDate(plausibleResultDate(request.getResultDate(), labOrder));
        // r63: a panel's values are checked per component and summarised; a single value as before.
        java.util.List<com.example.hms.model.LabResultComponent> panelValues =
            LabPanelEntry.componentsFor(request, labOrder.getLabTestDefinition());
        if (panelValues.isEmpty()) {
            request.setResultValue(LabResultValueRules.normalizeDecimalComma(request.getResultValue()));
            LabResultValueRules.requireValidValue(request.getResultValue(), labOrder.getLabTestDefinition());
            // QA D1095: as on entry, a blank unit is the test definition's.
            request.setResultUnit(LabResultMapper.unitOrTestUnit(request.getResultUnit(), labOrder.getLabTestDefinition()));
        }
        requireResultValue(request, panelValues);
        validateLabResultAuthor(author, authorityHospitalId(labOrder, hospital, activeHospitalId));

        requireAssignmentAtActingHospital(request.getAssignmentId(), activeHospitalId);
        withdrawSignature(labResult);

        java.util.List<com.example.hms.model.LabResultComponent> newComponents =
            new java.util.ArrayList<>(panelValues);
        List<String> changes = changedFields(labResult, request, newComponents);
        boolean valueChanged = !Objects.equals(labResult.getResultValue(), request.getResultValue())
            || !Objects.equals(labResult.getResultUnit(), request.getResultUnit())
            || !Objects.equals(labResult.getComponents() == null ? java.util.List.of() : labResult.getComponents(),
                newComponents)
            || labResult.getLabOrder() == null
            || !Objects.equals(labResult.getLabOrder().getId(), labOrder.getId());

        labResult.setAbnormalFlag(!panelValues.isEmpty() ? null : LabResultValueRules.flagFor(
            request.getResultValue(), labResult.getResultValue(), labResult.getAbnormalFlag()));
        labResult.setComponents(newComponents);
        labResult.setLabOrder(labOrder);
        labResult.setResultValue(request.getResultValue());
        labResult.setResultUnit(request.getResultUnit());
        if (panelValues.isEmpty()) {
            // QA D6100: an amendment is an entry; the same unit rule.
            requireGradableUnit(labResult);
        }
        labResult.setResultDate(request.getResultDate());
        labResult.setNotes(request.getNotes());
        // Keep the original author, including across a change of active role.
        labResult.setReturnReason(null);
        auditWorkflow(labResult, author, activeHospitalId, AuditEventRequestDTO.builder()
            .eventType(AuditEventType.LAB_RESULT_CORRECTED).eventDescription("Laboratory result corrected"),
            java.util.Map.of("changedFields", changes, "reason", reason));

        if (valueChanged) {
            // QA D206 review: the critical stamp describes a page about the
            // OLD value. Amending an unreleased typo (79 -> 4.2) left it set,
            // so the corrected result stayed on the critical tile and the
            // escalation sweep kept chasing it. The chain restarts from the
            // new value: re-paged below if it is still critical, gone if not.
            labResult.setCriticalNotifiedAt(null);
            labResult.setCriticalEscalatedAt(null);
            labResult.setCriticalEscalationLevel((short) 0);
            labResult.setCriticalReadBackValue(null);
            labResult.setCriticalReadBackAt(null);
            labResult.setCriticalReadBackByUserId(null);
            labResult.setCriticalReadBackByDisplay(null);
            // QA r70 (C5): the unanswered episode was about the old value: its incident closes as amended (a
            // new one opens if the new value goes unanswered too), and a page about the new value is a new
            // page, texted like any other.
            labResult.setEscalationBacklog(false);
            criticalValueNotificationService.incidentEndedByAmendment(labResult);
        }

        LabResult updated = labResultRepository.save(labResult);
        if (valueChanged) {
            criticalValueNotificationService.notifyIfCritical(updated, severityOf(updated));
        }

        return responseAfterWrite(updated);
    }

    /**
     * D107: a laboratory result is the analysis of a specimen, so a hand
     * entered one may not land on an order whose specimen was never
     * collected (still ORDERED or PENDING). A point-of-care test is measured
     * at the bedside with no specimen workflow and is exempt; an analyzer's
     * message is evidence of its own sample.
     *
     * <p>QA D1204 (round 23): a rejected specimen sends the order back to
     * awaiting collection, and the refusal said "no specimen has been
     * collected", which is false and hides why. An order whose specimen the
     * laboratory rejected (and that has no live specimen since) gets its own
     * refusal: the specimen was rejected, collect a new one.
     *
     * <p>R117-D-06: a culture report is a result too, and its service asks here
     * before it opens one.
     */
    public static void requireSpecimenTaken(LabOrderStatus committedStatus, LabOrder labOrder,
                                     com.example.hms.repository.LabSpecimenRepository specimens) {
        if (committedStatus != LabOrderStatus.ORDERED && committedStatus != LabOrderStatus.PENDING) {
            return;
        }
        LabTestDefinition test = labOrder.getLabTestDefinition();
        if (test != null && test.isPointOfCare()) {
            return;
        }
        boolean rejected = specimens != null && labOrder.getId() != null
            && specimens.findByLabOrder_Id(labOrder.getId()).stream()
                .anyMatch(s -> s.getStatus() == com.example.hms.enums.LabSpecimenStatus.REJECTED);
        throw new BusinessException(rejected ? "labresult.specimen.rejected" : "labresult.specimen.required");
    }

    /** Clock skew tolerated between the entering workstation and the server. */
    private static final java.time.Duration RESULT_DATE_SKEW = java.time.Duration.ofMinutes(5);

    /**
     * D49: a hand-entered result time cannot precede its order or lie in the
     * future. The portal sent the browser's local wall-clock time, which the
     * server stores as its own (UTC) clock, so a result entered from a
     * workstation behind UTC was recorded hours BEFORE the order it answers.
     * The portal now sends the instant; this refuses whatever still arrives
     * impossible. Ingested results keep the analyzer's own time.
     *
     * <p>QA D339: the clock-skew tolerance let a result timed one minute before
     * its order be STORED that way, and the specimen's collection time was not
     * checked at all. The floor is now the later of the order time and the
     * earliest collection; a time beyond the tolerance is refused, and one
     * inside it is moved up to the floor, so no stored result precedes its
     * order or its specimen.
     *
     * @return the result time to store
     */
    private LocalDateTime plausibleResultDate(LocalDateTime resultDate, LabOrder labOrder) {
        if (resultDate == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        if (resultDate.isAfter(now.plus(RESULT_DATE_SKEW))) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_RESULT_DATE, com.example.hms.utility.MessageUtil.resolve("labresult.resultDate.future"));
        }
        LocalDateTime orderedAt = labOrder.getOrderDatetime();
        if (orderedAt != null && resultDate.isBefore(orderedAt.minus(RESULT_DATE_SKEW))) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_RESULT_DATE, com.example.hms.utility.MessageUtil.resolve("labresult.resultDate.beforeOrder"));
        }
        LocalDateTime collectedAt = labOrder.getId() == null ? null
            : labSpecimenRepository.findByLabOrder_Id(labOrder.getId()).stream()
                .map(com.example.hms.model.LabSpecimen::getCollectedAt)
                .filter(java.util.Objects::nonNull)
                .min(java.util.Comparator.naturalOrder())
                .orElse(null);
        if (collectedAt != null && resultDate.isBefore(collectedAt.minus(RESULT_DATE_SKEW))) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_RESULT_DATE, com.example.hms.utility.MessageUtil.resolve("labresult.resultDate.beforeCollection"));
        }
        LocalDateTime floor = orderedAt;
        if (collectedAt != null && (floor == null || collectedAt.isAfter(floor))) {
            floor = collectedAt;
        }
        return floor != null && resultDate.isBefore(floor) ? floor : resultDate;
    }

    // QA D6900: the order-row lock below (findWithLockById) and the status step back need this transaction.
    @Override
    @Transactional
    public void deleteLabResult(UUID id, Locale locale) {
        LabResult labResult = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        requireResultInActiveHospital(labResult);
        // QA D4150 (class): nor is it deleted by the laboratory that sent the order out.
        requireEnteredByPerformingLab(labResult.getLabOrder(), roleValidator.requireActiveHospitalId());
        requireNotReleased(labResult);
        // QA D1428 class: nor is the signature taken away with the row.
        if (labResult.getSignedAt() != null) {
            throw new BusinessException("labresult.signed.noDelete");
        }
        requireWaiting(labResult);
        clearSupersededBackLink(labResult);
        LabOrder labOrder = labResult.getLabOrder();
        // QA D6504 (r94): the order's row is locked before the result goes, so a concurrent entry or release
        // on it is serialised with the step back below.
        if (labOrder != null && labOrder.getId() != null) {
            labOrderRepository.findWithLockById(labOrder.getId());
        }
        labResultRepository.deleteById(id);
        // QA D6504 (r94): deleting a result left the order at « Résultat saisi » with no result on it, so nobody
        // could see it was waiting again. The order now follows what is left on it, decided from the status the
        // database holds under the lock: no result left, back as far as its specimens show (received: IN_PROGRESS,
        // collected: COLLECTED, none: ORDERED); results left that are
        // all released (an unreleased correction deleted, its released original kept), completed again;
        // otherwise unchanged (another unreleased result still makes it RESULTED). Status only, no value read.
        if (labOrder == null || labOrder.getId() == null) {
            return;
        }
        UUID orderId = labOrder.getId();
        if (labResultRepository.findByLabOrder_Id(orderId).isEmpty()) {
            LabOrderStatus committedStatus = labOrderRepository.findStatusById(orderId);
            java.util.List<com.example.hms.enums.LabSpecimenStatus> specimens =
                labSpecimenRepository.findByLabOrder_Id(orderId).stream()
                    .map(com.example.hms.model.LabSpecimen::getStatus).toList();
            moveStatus(orderId, committedStatus,
                LabOrderLifecycle.statusAfterLastResultDeleted(committedStatus, specimens));
            return;
        }
        completeOrderIfAllReleased(labOrder);
    }

    private static void withdrawSignature(LabResult labResult) {
        if (labResult.getSignedAt() == null) {
            return;
        }
        labResult.setSignedAt(null);
        labResult.setSignedByUserId(null);
        labResult.setSignedByDisplay(null);
        labResult.setSignatureValue(null);
        labResult.setSignatureNotes(null);
        labResult.setAcknowledged(false);
        labResult.setAcknowledgedAt(null);
        labResult.setAcknowledgedByUserId(null);
        labResult.setAcknowledgedByDisplay(null);
    }

    /**
     * QA D708: two POSTs 240 ms apart both recorded a result on a single-test
     * order; one was never released, so the patient saw a permanent "pending"
     * row and the chart and record PDF listed the result twice. The order row
     * is locked here, so the second of two concurrent posts sees the first.
     * An unreleased result is edited, a released one is corrected (the
     * request names it in supersedesResultId); neither is a second result.
     */
    private void requireNoLiveResult(LabResult superseded, LabOrder lockedOrder) {
        if (superseded != null) {
            return;
        }
        boolean hasLiveResult = labResultRepository.findByLabOrder_Id(lockedOrder.getId()).stream()
            .anyMatch(existing -> !isSupersededByLiveResult(existing));
        if (hasLiveResult) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolve("labresult.alreadyRecorded"));
        }
    }

    /**
     * A hand-entered result: the order's patient, a plausible date and a valid
     * value. r63: for a panel test, valid component values; they are returned
     * (null for a single-value test) and the request's value becomes their summary.
     */
    private java.util.List<com.example.hms.model.LabResultComponent> checkInteractiveEntry(
            LabResultRequestDTO request, LabOrder labOrder) {
        requireOrderPatient(request.getPatientId(), labOrder);
        request.setResultDate(plausibleResultDate(request.getResultDate(), labOrder));
        java.util.List<com.example.hms.model.LabResultComponent> panelValues =
            LabPanelEntry.componentsFor(request, labOrder.getLabTestDefinition());
        if (panelValues.isEmpty()) {
            request.setResultValue(LabResultValueRules.normalizeDecimalComma(request.getResultValue()));
            LabResultValueRules.requireValidValue(request.getResultValue(), labOrder.getLabTestDefinition());
        }
        return panelValues;
    }

    /** r63: a single value is required once it is no longer a bean constraint (a panel composes its own). */
    private static void requireResultValue(LabResultRequestDTO request,
                                           java.util.List<com.example.hms.model.LabResultComponent> panelValues) {
        if (panelValues.isEmpty() && (request.getResultValue() == null || request.getResultValue().isBlank())) {
            throw new com.example.hms.exception.FieldBusinessException("resultValue", "lab.result.value.required");
        }
    }

    /** QA D708: a patient id that is not the order's patient is a wrong request, not a detail to drop. */
    private static void requireOrderPatient(UUID requestedPatientId, LabOrder labOrder) {
        if (requestedPatientId != null && labOrder.getPatient() != null
            && !requestedPatientId.equals(labOrder.getPatient().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "labresult.patientMismatch");
        }
    }

    /**
     * QA D4143 (r81): a correction of a released result says why. A culture report and a blood grouping both
     * ask for the reason of a correction; a corrected creatinine carried none, and the clinician who had acted
     * on the first value had nothing to read. Null for a result that corrects nothing.
     */
    static String requireCorrectionReason(LabResult superseded, String reason) {
        if (superseded == null) {
            return null;
        }
        if (reason == null || reason.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("correctionReason",
                "labresult.correction.reasonRequired");
        }
        return reason.trim();
    }

    /**
     * QA D4143: the value a correction replaced, read for the single-result read of the correction. The
     * replaced result stays on record (marked superseded) and no list shows it; this is where its value is read.
     */
    private void addSupersededValue(LabResultResponseDTO response, LabResult correction) {
        UUID supersededId = correction.getSupersedesResultId();
        if (supersededId == null) {
            return;
        }
        labResultRepository.findById(supersededId)
            // Only a released value of the same order: what the clinician may have read and acted on.
            .filter(old -> old.getReleasedAt() != null && old.getLabOrder() != null && correction.getLabOrder() != null
                && Objects.equals(old.getLabOrder().getId(), correction.getLabOrder().getId()))
            .ifPresent(old -> {
                response.setSupersededResultValue(old.getResultValue());
                response.setSupersededResultUnit(LabResultMapper.unitOrTestUnit(old.getResultUnit(),
                    old.getLabOrder().getLabTestDefinition()));
                response.setSupersededReleasedAt(old.getReleasedAt());
            });
    }

    /**
     * D81: a correction names the released result it replaces. It must be a
     * released result on the SAME order (the order row is locked here, so two
     * corrections cannot both claim it) that no correction has replaced yet.
     */
    private LabResult requireSupersedable(UUID supersedesResultId, LabOrder lockedOrder) {
        if (supersedesResultId == null) {
            return null;
        }
        LabResult target = labResultRepository.findById(supersedesResultId)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        if (target.getLabOrder() == null || !lockedOrder.getId().equals(target.getLabOrder().getId())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_SUPERSEDES_RESULT_ID, com.example.hms.utility.MessageUtil.resolve("labresult.correction.otherOrder"));
        }
        if (!target.isReleased()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_SUPERSEDES_RESULT_ID, com.example.hms.utility.MessageUtil.resolve("labresult.correction.notReleased"));
        }
        if (isSupersededByLiveResult(target)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_SUPERSEDES_RESULT_ID, com.example.hms.utility.MessageUtil.resolve("labresult.correction.alreadySuperseded"));
        }
        return target;
    }

    /**
     * A back-link to a row that no longer exists (a correction deleted before
     * this fix cleared links on delete) does not supersede anything.
     */
    private boolean isSupersededByLiveResult(LabResult target) {
        UUID by = target.getSupersededByResultId();
        return by != null && labResultRepository.existsById(by);
    }

    /**
     * D81: the released original is withdrawn only once its correction is
     * itself released. The order row is locked so two pending corrections of
     * the same result cannot both be released over it; the target is re-read
     * and re-checked under that lock.
     */
    private LabResult linkCorrectionOnRelease(LabResult correction, LabOrder lockedOrder, UUID actorId) {
        UUID targetId = correction.getSupersedesResultId();
        if (targetId == null) {
            return null;
        }
        LabResult target = requireSupersedable(targetId, lockedOrder);
        // Only the link is written on the released row; its value, release
        // stamps and critical history stay exactly as released.
        target.setSupersededByResultId(correction.getId());
        labResultRepository.save(target);
        // QA D931: the superseded result's in-basket items stayed open, and
        // opening one answered 404 (a superseded result is withdrawn from
        // every clinical read). The open items go with the link, in this
        // transaction; acknowledged ones stay as the record of who saw what.
        if (inBasketService != null) {
            inBasketService.removeOpenItemsForReference(target.getId(), LAB_RESULT_REFERENCE_TYPE);
        }
        auditCorrectionAfterCommit(target.getId(), correction.getId(), actorId);
        return target;
    }

    /** Deleting a correction must leave the original it named current again. */
    private void clearSupersededBackLink(LabResult deleted) {
        UUID targetId = deleted.getSupersedesResultId();
        if (targetId == null) {
            return;
        }
        labResultRepository.findById(targetId)
            .filter(target -> deleted.getId().equals(target.getSupersededByResultId()))
            .ifPresent(target -> {
                target.setSupersededByResultId(null);
                labResultRepository.save(target);
            });
    }

    /** D81: the correction's audit row names both results. Ids only. */
    private void auditCorrectionAfterCommit(UUID supersededId, UUID replacementId, UUID actorId) {
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.LAB_AMENDMENT_APPLIED)
                    .status(AuditStatus.SUCCESS)
                    .userId(actorId)
                    .eventDescription("Laboratory amendment published")
                    .entityType("LabResult")
                    .resourceId(supersededId.toString())
                    .details(java.util.Map.of("resultId", replacementId))
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Correction audit not written for result {}: {}", supersededId, ex.getMessage());
            }
        });
    }

    /**
     * D81: a released result is a record the ordering clinician may already
     * have acted on. Overwriting or deleting it in place left the row marked
     * "released by" the director over a value they never released, with the
     * critical notification still quoting the old one and no trail. A
     * correction is entered as a NEW result on the same order: the released
     * row stays as it was, and both are shown, which is the trail.
     */
    private static void requireNotReleased(LabResult labResult) {
        if (labResult.isReleased()) {
            throw new BusinessException(com.example.hms.utility.MessageUtil.resolve("labresult.released.immutable"));
        }
    }

    @Override
    @Transactional
    public void acknowledgeLabResult(UUID id, Locale locale) {
        UUID currentUserId = authService.getCurrentUserId();
        // Unknown ids used to be silently swallowed to accommodate the
        // synthetic pending-review rows; those are gone, so a missing
        // result is a real 404 again.
        LabResult labResult = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        // Tenant guard (the getLabResultById idiom, 404-not-403): this was
        // the one write path with no scope check — a foreign tenant could
        // acknowledge, and thereby silence, another hospital's critical
        // result by guessing the UUID.
        requireResultInActiveHospital(labResult);
        requireReleasedForClinician(labResult);
        acknowledgeResult(labResult, currentUserId);
        // QA D429: the acknowledge route returns no body; name the patient here.
        com.example.hms.security.audit.WriteAuditDetail.describe(AuditEventType.LAB_RESULT_ACKNOWLEDGED, labResult.getId(),
            labResult.getLabOrder() != null && labResult.getLabOrder().getPatient() != null
                ? labResult.getLabOrder().getPatient().getId() : null);
    }

    @Override
    @Transactional
    public LabResultResponseDTO recordCriticalReadBack(
            UUID id,
            com.example.hms.payload.dto.CriticalValueReadBackRequestDTO request,
            Locale locale) {
        LabResult labResult = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        // Tenant guard: worse than acknowledge — the response DTO carries
        // patient name + value, so this was a cross-tenant PHI read as
        // well as a write, and a matching read-back removes the row from
        // the escalation sweep permanently.
        requireResultInActiveHospital(labResult);
        requireReleasedForClinician(labResult);

        UUID actorId = authService.getCurrentUserId();
        boolean selfAcknowledged = requireNotResultSender(labResult, actorId);
        LabResult updated = criticalValueNotificationService.recordReadBack(
            labResult, request.getRepeatedValue(), actorId, resolveActorDisplay(actorId),
            acknowledgingRole(), request.getChannel());
        // The audit row names the result and its patient, and says when the sender read back his own value.
        com.example.hms.security.audit.WriteAuditDetail.describe(AuditEventType.LAB_CRITICAL_READ_BACK, labResult.getId(),
            labResult.getLabOrder() != null && labResult.getLabOrder().getPatient() != null
                ? labResult.getLabOrder().getPatient().getId() : null,
            java.util.Map.of("criticalReadBack", true, "selfAcknowledged", selfAcknowledged));
        return responseAfterWrite(updated);
    }

    /**
     * QA D4951 (r82) class: a critical value is read back by the clinician who receives it, never by whoever sent
     * it — the person who released the result or phoned it through. The roles of the endpoint already keep the
     * laboratory out; this also covers a clinician who entered and released a result himself.
     */
    private static boolean requireNotResultSender(LabResult labResult, UUID actorId) {
        if (actorId == null) {
            return false;
        }
        if (!actorId.equals(labResult.getReleasedByUserId()) && !actorId.equals(labResult.getCriticalCommunicatedByUserId())) {
            return false;
        }
        // Owner decision 2026-11-28 (review of #1411): the sender who also ordered the test treats the patient (a
        // clinic with one doctor); his read-back stands, and its audit row says it was his own.
        LabOrder order = labResult.getLabOrder();
        com.example.hms.model.Staff ordering = order == null ? null : order.getOrderingStaff();
        if (ordering != null && ordering.getUser() != null && actorId.equals(ordering.getUser().getId())) {
            return true;
        }
        throw new BusinessException("lab.criticalReadBack.bySender");
    }

    /** The clinical role the caller acts under (the endpoint admits only these), for the acknowledgement record. */
    private static String acknowledgingRole() {
        org.springframework.security.core.Authentication auth =
            org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return null;
        }
        java.util.Set<String> held = new java.util.HashSet<>();
        auth.getAuthorities().forEach(authority -> held.add(authority.getAuthority()));
        for (String role : new String[] {"ROLE_SURGEON", "ROLE_PHYSICIAN", "ROLE_DOCTOR", "ROLE_MIDWIFE", "ROLE_NURSE"}) {
            if (held.contains(role)) {
                return role;
            }
        }
        return null;
    }

    /**
     * The shared 404-not-403 tenancy comparison used by every single-row path
     * in this class (get/update/delete/acknowledge/read-back/release/sign/
     * compare). LabResult has no hospital column of its own — scope flows
     * through the order.
     *
     * <p>A null scope is served unscoped only for a VERIFIED super-admin (see
     * {@link #actingHospitalOrVerifiedGlobalView}); anyone else with no
     * hospital gets the same 404 as a result that does not exist, which is
     * also the answer a third hospital gets, so the refusal discloses nothing
     * about the id.
     */
    private void requireResultInActiveHospital(LabResult labResult) {
        UUID activeHospitalId = actingHospitalOrVerifiedGlobalView(LAB_RESULT_NOT_FOUND);
        // B1: the order is handled by its ordering hospital and by the
        // laboratory performing it (LabOrder.isHandledBy); a third hospital
        // gets the same 404 as before.
        if (activeHospitalId != null && labResult.getLabOrder() != null
                && !labResult.getLabOrder().isHandledBy(activeHospitalId)) {
            throw new ResourceNotFoundException(LAB_RESULT_NOT_FOUND);
        }
    }

    /**
     * {@code requireActiveHospitalId()}, without the road that lets an
     * unverified principal read a null scope as "unscoped".
     *
     * <p>{@code requireActiveHospitalId()} returns null two ways. Step 1 is a
     * real super-admin in global view: {@code HospitalContext.isSuperAdmin()},
     * which is what {@link RoleValidator#isSuperAdminFromJwtClaim()} reads.
     * Step 4 is a safety net that fires when that flag is FALSE but
     * {@code isSuperAdminFromAuth()} matches the AUTHORITIES collection, which
     * {@code RoleValidator}'s own javadoc warns can be inflated. Every guard
     * here used to read either null as "super-admin, unscoped, allow", so the
     * step-4 principal could get, amend, delete, acknowledge, read back,
     * release and sign any tenant's result. Now only the verified flag makes
     * a null scope unscoped (the stance of the pharmacy services and #746);
     * anyone else is refused with {@code refusalKey}, a not-found answer the
     * caller's path already gives, so the refusal is not an oracle.
     */
    private UUID actingHospitalOrVerifiedGlobalView(String refusalKey) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException(refusalKey);
        }
        return activeHospitalId;
    }

    /**
     * The list-path form of {@link #actingHospitalOrVerifiedGlobalView}: there
     * is no id to protect, so the refusal is the one a caller with no hospital
     * already gets from {@code requireActiveHospitalId()}.
     */
    private UUID listScopeOrVerifiedGlobalView() {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        return activeHospitalId;
    }

    /**
     * The ingest path's assignment check: no acting hospital to compare
     * against, so the order supplies the anchor.
     *
     * <p>Without this, an ingest caller could name an assignment at any
     * tenant and that staff member's name would be recorded as the author of
     * the result and returned in the response. 404 rather than 403, like
     * every other tenancy answer here.
     */
    private UserRoleHospitalAssignment requireAssignmentHandlingOrder(UUID assignmentId, LabOrder labOrder) {
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> new ResourceNotFoundException("assignment.notfound"));
        UUID assignmentHospitalId = assignment.getHospital() != null
            ? assignment.getHospital().getId() : null;
        if (assignmentHospitalId == null || !labOrder.isHandledBy(assignmentHospitalId)) {
            throw new ResourceNotFoundException("assignment.notfound");
        }
        // And it must still be live. A deactivated assignment is a staff
        // member who no longer works here; attributing a result to them names
        // them as its author in the chart and in the response.
        if (!Boolean.TRUE.equals(assignment.getActive())) {
            throw new ResourceNotFoundException("assignment.notfound");
        }
        return assignment;
    }

    /**
     * The assignment a result is attributed to must belong to the hospital
     * the author is acting at.
     *
     * <p>Nothing checked this: the id came straight off the request and
     * {@code LabResult.validate()} was the only gate, which asks merely that
     * the assignment's hospital handles the order — and B1 widened "handles"
     * to two hospitals. A scientist at the performing laboratory could
     * therefore attribute a result to a named staff member at the ordering
     * hospital and read that person's name back out of the response. 404
     * rather than 403: another hospital's assignment is not this caller's to
     * learn about.
     */
    private UserRoleHospitalAssignment requireAssignmentAtActingHospital(UUID assignmentId, UUID actingHospitalId) {
        UserRoleHospitalAssignment assignment = assignmentRepository.findById(assignmentId)
            .orElseThrow(() -> new ResourceNotFoundException("assignment.notfound"));
        if (actingHospitalId != null
                && (assignment.getHospital() == null
                    || !actingHospitalId.equals(assignment.getHospital().getId()))) {
            throw new ResourceNotFoundException("assignment.notfound");
        }
        return assignment;
    }

    /**
     * B1 + E8: a result of an order this hospital's laboratory performs
     * belongs to the hospital that ordered it, so surfacing it here is a
     * cross-hospital disclosure — the same conclusion the order reads reached,
     * one layer down. The reads were widened by the same predicate change and
     * accounted nothing, which left the result routes disclosing silently
     * while the order routes recorded.
     *
     * <p>Never throws: accounting a read must not fail it.
     */
    private void recordPerformedHereReach(java.util.Collection<LabResult> results) {
        UUID actingHospitalId = roleValidator.requireActiveHospitalId();
        if (actingHospitalId == null || results.isEmpty()) {
            return;
        }
        try {
            java.util.Map<UUID, java.util.Map<String, Long>> perPatient = new java.util.HashMap<>();
            for (LabResult result : results) {
                LabOrder order = result.getLabOrder();
                if (order != null && order.isPerformedAt(actingHospitalId)) {
                    UUID patientId = order.getPatient() != null ? order.getPatient().getId() : null;
                    UUID source = com.example.hms.service.recordaccess.CrossHospitalReachRecorder
                        .hospitalIdOf(order.getHospital());
                    if (patientId != null && source != null) {
                        perPatient.computeIfAbsent(patientId, key -> new java.util.HashMap<>())
                            .merge(source.toString(), 1L, Long::sum);
                    }
                }
            }
            if (perPatient.isEmpty()) {
                return;
            }
            reachRecorder.recordBatchedReach(perPatient, actingHospitalId,
                authService.getCurrentUserId(), null, PERFORMED_HERE_REACH_DESCRIPTION);
        } catch (RuntimeException ex) {
            LOG.warn("Cross-hospital disclosure accounting failed for a performing-laboratory result read at {}: {}",
                actingHospitalId, ex.getMessage());
        }
    }

    /**
     * QA D4150 (r81): entering a result, like releasing it, is the running laboratory's work. The ordering
     * hospital's laboratory typed the value of an order it had sent out: the value then sat in the performing
     * laboratory's validation queue as if it were theirs, and their own entry was refused as a second result.
     * A caller with no hospital scope (a super-admin in global view) is not judged here.
     */
    static void requireEnteredByPerformingLab(LabOrder labOrder, UUID enteringHospitalId) {
        if (enteringHospitalId != null && labOrder != null && labOrder.isPerformedExternally()
                && !labOrder.isPerformedAt(enteringHospitalId)) {
            throw new com.example.hms.exception.FieldBusinessException("labOrderId", "lab.result.entryOtherLab");
        }
    }

    /**
     * B1: the hospital whose laboratory runs the order — the one it was sent
     * to, else the one that ordered it. Releasing a result is that
     * laboratory's attestation of its own work, so it is the running
     * hospital's roles that authorise a release and the running hospital's
     * queue the result waits on. Signing is not a release: it is the
     * receiving clinician taking the result into the chart, and either
     * hospital's clinicians may do it (see {@code signLabResult}).
     */
    private static UUID runningHospitalId(LabOrder labOrder, Hospital orderingHospital) {
        UUID running = labOrder != null ? labOrder.resolvePerformingHospitalId() : null;
        if (running != null) {
            return running;
        }
        return orderingHospital != null ? orderingHospital.getId() : null;
    }

    /**
     * B1: the hospital whose roles authorise a lab-side write. An actor working
     * at the performing laboratory is judged by their roles THERE; everybody
     * else (the ordering hospital, a super-admin in global view) by the
     * ordering hospital's, exactly as before.
     */
    private static UUID authorityHospitalId(LabOrder labOrder, Hospital orderingHospital, UUID actingHospitalId) {
        if (actingHospitalId != null && labOrder != null && labOrder.isPerformedAt(actingHospitalId)) {
            return actingHospitalId;
        }
        return orderingHospital != null ? orderingHospital.getId() : null;
    }

    /**
     * Best-effort human name for the read-back record. A missing display name
     * must not block a clinician confirming a critical value.
     */
    private String resolveActorDisplay(UUID actorId) {
        if (actorId == null) {
            return null;
        }
        try {
            return userRepository.findById(actorId)
                .map(u -> {
                    String first = u.getFirstName() == null ? "" : u.getFirstName();
                    String last = u.getLastName() == null ? "" : u.getLastName();
                    String full = (first + " " + last).trim();
                    return full.isEmpty() ? u.getUsername() : full;
                })
                .orElse(null);
        } catch (RuntimeException ex) {
            LOG.warn("Could not resolve display name for read-back actor {}: {}", actorId, ex.getMessage());
            return null;
        }
    }

    @Override
    @Transactional
    public LabResultResponseDTO releaseLabResult(UUID id, Locale locale) {
        return doReleaseLabResult(id, false, null);
    }

    @Override
    @Transactional
    public LabResultResponseDTO releaseLabResult(UUID id, boolean selfReleaseConfirmed, Locale locale) {
        return doReleaseLabResult(id, false, null);
    }

    @Override
    @Transactional
    public LabResultResponseDTO releaseLabResult(UUID id, boolean selfReleaseConfirmed, boolean ungradedConfirmed,
                                                 Locale locale) {
        return doReleaseLabResult(id, ungradedConfirmed, null);
    }

    @Override
    @Transactional
    public LabResultResponseDTO releaseLabResult(UUID id, boolean selfReleaseConfirmed, boolean ungradedConfirmed,
                                                 com.example.hms.payload.dto.LabResultReleaseRequestDTO release,
                                                 Locale locale) {
        // HTTP validation requires a version, but only after the scoped lookup and access checks.
        return doReleaseLabResult(id, ungradedConfirmed, release == null
            ? new com.example.hms.payload.dto.LabResultReleaseRequestDTO() : release);
    }

    /** The release itself; every public entry point runs it in its own transaction. */
    private LabResultResponseDTO doReleaseLabResult(UUID id, boolean ungradedConfirmed,
                                                    com.example.hms.payload.dto.LabResultReleaseRequestDTO release) {
        LabResult labResult = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        // Release was the one write path here without the scope comparison
        // (B11); it runs before the role check so a foreign tenant — including
        // a super-admin pinned to another hospital — sees 404, not 403.
        requireResultInActiveHospital(labResult);

        Hospital hospital = extractHospitalFromLabOrder(labResult.getLabOrder());
        // B1: releasing is the running laboratory's sign-off. For an order
        // sent out, the ordering hospital reads the result and acts on it but
        // does not release it — its lab staff were being offered the sign-off
        // on work their laboratory never did.
        UUID hospitalId = runningHospitalId(labResult.getLabOrder(), hospital);
        UUID actorId = authService.getCurrentUserId();

        validateReleasePermissions(actorId, hospitalId, roleValidator.requireActiveHospitalId());

        if (release != null) requireWorkflowVersion(labResult, release.getWorkflowVersion());
        if (labResult.isReleased()) {
            // Not a no-op: a result released by a path that does not touch the
            // order (MLLP inbound, or a release from before this lifecycle
            // existed) leaves the order short of COMPLETED with nothing to
            // repair it. Re-releasing is the repair. The call is idempotent.
            boolean orderRepaired = completeOrderIfAllReleased(labResult.getLabOrder());
            // S1753-6: the release already has its row; a second one would count the result twice. An order
            // this call completed is recorded as what it is.
            if (orderRepaired) {
                auditOrderCompletedLate(labResult.getLabOrder(), actorId, hospitalId);
            }
            com.example.hms.security.audit.WriteAuditInterceptor.nothingWritten();
            return responseAfterWrite(labResult);
        }

        requireWaiting(labResult);
        requireIndependentReviewer(labResult, actorId);
        // QA D1092: a value no range can grade (its unit matches none and
        // converts to none) carries no severity, so it can raise no critical
        // alert. It is never released in one unconsidered click: the releaser
        // confirms they reviewed it, and the ordering clinician's in-basket
        // item is flagged for review (fileInOrderingClinicianInBasketAfterCommit).
        if (!ungradedConfirmed) {
            initialiseTestDefinition(labResult.getLabOrder());
            if (labResultMapper.isUngradedForUnitMismatch(labResult)) {
                throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(
                    UNGRADED_RELEASE_CONFIRM_KEY, LabResultMapper.unitOf(labResult)));
            }
            // QA D1394: the same reviewed release for a value whose comparator settles no grade.
            if (labResultMapper.isGradeUnknown(labResult)) {
                throw new ConflictException(com.example.hms.utility.MessageUtil.resolve(
                    GRADE_UNKNOWN_RELEASE_CONFIRM_KEY,
                    com.example.hms.utility.DisplayNumbers.labValueWithUnit(labResult.getResultValue(),
                        LabResultMapper.unitOf(labResult), com.example.hms.utility.DisplayNumbers.requestLocale())));
            }
        }

        // r63 D2304 / D2305: what this release must document, checked before anything is written.
        documentQcOverride(labResult, release, actorId);
        documentCriticalCommunication(labResult, release, actorId, hospitalId);

        LabResult superseded = null;
        if (labResult.getSupersedesResultId() != null) {
            LabOrder lockedOrder = labOrderRepository.findWithLockById(labResult.getLabOrder().getId())
                .orElse(labResult.getLabOrder());
            superseded = linkCorrectionOnRelease(labResult, lockedOrder, actorId);
        }
        labResult.setReleased(true);
        labResult.setReleasedAt(LocalDateTime.now());
        labResult.setReleasedByUserId(actorId);
        labResult.setReleasedByDisplay(resolveActorDisplay(actorId, hospitalId));
        labResultRepository.save(labResult);
        // QA D709: the critical page goes out on release, not on entry.
        criticalValueNotificationService.notifyIfCritical(labResult, severityOf(labResult));
        // Both halves of this line's history: #716 closes the order once every
        // result on it is released, and the release then transmits its final
        // form. Domain write first — the message is the consequence, and it is
        // registered for after this transaction commits.
        completeOrderIfAllReleased(labResult.getLabOrder());
        // R116-P2-02: the reflex rules read the validated value, a returned-and-corrected one included.
        reflexOnValidatedResult(labResult);
        enqueueReleasedObservationAfterCommit(labResult);
        announceRelease(labResult, superseded);
        return responseAfterWrite(labResult);
    }

    /**
     * r63 D2304: while the test's latest QC run (any control level) is
     * rejected at the running laboratory, a result is released only with a
     * documented reason, stamped on the result with who, when and which run.
     */
    private void documentQcOverride(LabResult labResult,
                                    com.example.hms.payload.dto.LabResultReleaseRequestDTO release, UUID actorId) {
        java.util.Optional<com.example.hms.model.LabQcEvent> blocking = qcReleaseGate.blockingRun(labResult.getLabOrder());
        if (blocking.isEmpty()) {
            return;
        }
        String reason = release != null && release.getQcOverrideReason() != null
            ? release.getQcOverrideReason().trim() : "";
        if (reason.isEmpty()) {
            LabTestDefinition test = labResult.getLabOrder().getLabTestDefinition();
            // QA r117: with no target at the blocking level, a rerun cannot be judged and lifts nothing.
            throw new com.example.hms.exception.FieldBusinessException("qcOverrideReason",
                qcReleaseGate.needsTargetFirst(blocking.get()) ? "lab.qc.releaseBlockedNoTarget" : "lab.qc.releaseBlocked",
                test != null ? test.getName() : "");
        }
        if (!com.example.hms.service.clinicalrules.ClinicalOverrideReason.isSufficient(reason)) {
            throw new com.example.hms.exception.FieldBusinessException("qcOverrideReason", "clinical.override.reasonMin");
        }
        reason = com.example.hms.service.clinicalrules.ClinicalOverrideReason.trim(reason);
        labResult.setQcOverrideReason(reason);
        labResult.setQcOverrideEventId(blocking.get().getId());
        labResult.setQcOverrideByUserId(actorId);
        labResult.setQcOverrideAt(LocalDateTime.now());
    }

    /**
     * r63 D2305: releasing a CRITICAL result records the laboratory's call:
     * who was told, when, and the value they read back. All three are
     * required, named in one refusal. This is the laboratory's record; the
     * clinician's acknowledgement and the escalation sweep (C5) are unchanged.
     */
    private void documentCriticalCommunication(LabResult labResult,
                                               com.example.hms.payload.dto.LabResultReleaseRequestDTO release,
                                               UUID actorId, UUID hospitalId) {
        if (!labResultMapper.raisesCriticalAlert(severityOf(labResult))) {
            return;
        }
        String to = release != null ? trimToNull(release.getCriticalCommunicatedTo()) : null;
        LocalDateTime at = release != null ? release.getCriticalCommunicatedAt() : null;
        String readBack = release != null ? trimToNull(release.getCriticalReadBack()) : null;
        com.example.hms.exception.RequiredFields.check()
            .requireValue(to, "criticalCommunicatedTo", "lab.result.critical.communicatedToRequired")
            .requireValue(at, "criticalCommunicatedAt", "lab.result.critical.communicatedAtRequired")
            .requireValue(readBack, "criticalReadBack", "lab.result.critical.readBackRequired")
            .orThrow();
        if (at.isAfter(LocalDateTime.now().plus(RESULT_DATE_SKEW))) {
            throw new com.example.hms.exception.FieldBusinessException("criticalCommunicatedAt",
                "lab.result.critical.communicatedAtFuture");
        }
        // QA D3900: the call log records what the person told read back, and that is checked
        // against the result exactly as the clinician's own read-back is (decimal comma or point,
        // unit and comparator): "9,9" for a potassium of 2,1 is a transcription error caught here,
        // not a record of one.
        if (!CriticalValueNotificationService.readBackConfirmsResult(labResult, readBack)) {
            throw new com.example.hms.exception.FieldBusinessException("criticalReadBack",
                "lab.result.critical.readBackMismatch");
        }
        labResult.setCriticalCommunicatedTo(to);
        labResult.setCriticalCommunicatedAt(at);
        labResult.setCriticalCommunicationReadBack(readBack);
        labResult.setCriticalCommunicatedByUserId(actorId);
        labResult.setCriticalCommunicatedByDisplay(resolveActorDisplay(actorId, hospitalId));
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * Everything a release tells people, for every path that releases: the
     * ordering clinician's in-basket item (QA D178), the patient's notice
     * (QA D938) and, for a correction, the clinician's notice naming the old
     * and the new value (QA D931). Run after the critical check: a correction
     * that paged as critical already says it is a correction, so it is not
     * announced twice.
     */
    @Override
    public void announceReleasedResult(LabResult result) {
        if (result != null && result.isReleased()) {
            // R116-P2-02: a result the HL7 inbound path auto-released is a validated result too.
            reflexOnValidatedResult(result);
            announceRelease(result, null);
        }
    }

    /** The signed-in user releasing the result; nobody for an analyzer's message (HL7), which has no session. */
    private UUID releasingUserIdOrNull() {
        try {
            return authService.getCurrentUserId();
        } catch (RuntimeException noSession) {
            return null;
        }
    }

    private void announceRelease(LabResult labResult, LabResult superseded) {
        fileInOrderingClinicianInBasketAfterCommit(labResult, superseded);
        if (releaseNotifier == null) {
            return;
        }
        releaseNotifier.patientResultReleased(labResult);
        if (superseded != null && labResult.getCriticalNotifiedAt() == null) {
            releaseNotifier.correctionReleased(labResult, superseded);
        }
        // QA r127 A-05: an urgent or STAT order's result rings its prescriber's bell, unless it already paged
        // as critical or is announced as a correction.
        if (superseded == null && labResult.getCriticalNotifiedAt() == null) {
            releaseNotifier.prescriberUrgentResultReleased(labResult, releasingUserIdOrNull());
        }
    }

    /**
     * QA D178: the in-basket's Results tab reads {@code in_basket_items}, and
     * nothing ever wrote a RESULT row, so it counted 0 beside a review queue
     * holding three released results. The release files one for the
     * clinician who ordered the test, at the ordering hospital.
     *
     * <p>Everything is read here, inside the release transaction: the
     * callback runs after commit with no persistence context, so it must not
     * touch a lazy association. Its own transaction, and a failure is logged
     * (ids only) rather than undoing the release.
     */
    static final String CORRECTION_IN_BASKET_TITLE_KEY = "lab.result.correction.inBasketTitle";
    /** QA D1092: the 409 a release of an ungraded result answers until it is confirmed. */
    static final String UNIT_NOT_GRADABLE_KEY = "lab.result.unit.notGradable";

    /**
     * QA D6100 (r94): a hand-entered value is refused when no reference range
     * of its test can grade it - its unit is none of the ranges' and converts
     * to none of them ({@link com.example.hms.mapper.LabUnitConversion}) - and
     * the message names the unit(s) to type. Accepting it would store a value
     * that can raise no abnormal flag and no critical alert: a glucose of 25
     * mmol/L on a g/L test paged nobody. The technician is at the bench and can
     * re-enter it in the right unit at once; a value that arrives by HL7 cannot
     * be sent back, so it is still recorded, held from release and flagged for
     * the validator (isUngradedForUnitMismatch) instead.
     */
    private void requireGradableUnit(LabResult result) {
        if (labResultMapper.isUngradedForUnitMismatch(result)) {
            List<String> units = labResultMapper.gradableUnitsOf(result);
            throw new com.example.hms.exception.FieldBusinessException("resultUnit", UNIT_NOT_GRADABLE_KEY,
                LabResultMapper.unitOf(result), units == null || units.isEmpty() ? "—" : String.join(", ", units));
        }
    }

    static final String UNGRADED_RELEASE_CONFIRM_KEY = "labresult.release.ungraded.confirmRequired";
    /** QA D1092: the in-basket body of a released result no range could grade. */
    static final String UNGRADED_IN_BASKET_BODY_KEY = "lab.result.ungraded.inBasketBody";
    /** QA D1394: the 409 a release of a value that settles no grade answers until it is confirmed. */
    static final String GRADE_UNKNOWN_RELEASE_CONFIRM_KEY = "labresult.release.gradeUnknown.confirmRequired";
    /** QA D1394: the in-basket body of a released value that settled no grade. */
    static final String GRADE_UNKNOWN_IN_BASKET_BODY_KEY = "lab.result.gradeUnknown.inBasketBody";
    static final String CORRECTION_IN_BASKET_BODY_KEY = "lab.result.correction.inBasketBody";

    private void fileInOrderingClinicianInBasketAfterCommit(LabResult labResult, LabResult superseded) {
        if (inBasketService == null) {
            return;
        }
        LabOrder order = labResult.getLabOrder();
        if (order == null || order.getOrderingStaff() == null || order.getOrderingStaff().getUser() == null
                || order.getHospital() == null
                // A prescriber whose role has ended since is not sent the result.
                || !com.example.hms.service.support.ActivePractitionerGuard.stillAt(order.getOrderingStaff(), order.getHospital())) {
            return;
        }
        boolean ungraded = notGradedByAnyRange(labResult);
        com.example.hms.enums.InBasketPriority priority = inBasketPriorityOf(labResult, superseded, ungraded);
        String testName = order.getLabTestDefinition() != null
            ? order.getLabTestDefinition().getName()
            // QA D648: the same "deleted test" label as every other lab screen.
            : com.example.hms.utility.MessageUtil.resolveOrRaw(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL);
        com.example.hms.model.Patient patient = order.getPatient();
        com.example.hms.payload.dto.clinical.CreateInBasketItemRequest request =
            new com.example.hms.payload.dto.clinical.CreateInBasketItemRequest();
        request.setRecipientUserId(order.getOrderingStaff().getUser().getId());
        request.setHospitalId(order.getHospital().getId());
        request.setItemType(com.example.hms.enums.InBasketItemType.RESULT);
        request.setPriority(priority);
        String title = describeChange(request, testName != null ? testName : "Lab result", labResult, superseded,
            ungraded, labResultMapper.isUngradedForUnitMismatch(labResult));
        request.setTitle(title);
        request.setReferenceId(labResult.getId());
        request.setReferenceType(LAB_RESULT_REFERENCE_TYPE);
        request.setPatientId(patient != null ? patient.getId() : null);
        request.setPatientName(patient != null ? patient.getFullName() : null);
        request.setEncounterId(order.getEncounter() != null ? order.getEncounter().getId() : null);
        UUID resultId = labResult.getId();
        TransactionCallbacks.afterCommit(() -> {
            try {
                inBasketService.createItemInNewTransaction(request);
            } catch (RuntimeException ex) {
                LOG.warn("In-basket item not filed for released result {}: {}", resultId, ex.getClass().getSimpleName());
            }
        });
    }

    /** The in-basket priority of a released result for its ordering clinician. */
    private com.example.hms.enums.InBasketPriority inBasketPriorityOf(LabResult labResult, LabResult superseded,
                                                                     boolean ungraded) {
        AbnormalFlag recorded = java.util.Objects.requireNonNull(labResult, "labResult").getAbnormalFlag();
        String severity = labResultMapper.severityFlagOf(labResult);
        com.example.hms.enums.InBasketPriority priority = switch (severity) {
            case LabResultMapper.FLAG_CRITICAL -> com.example.hms.enums.InBasketPriority.CRITICAL;
            case "LOW", "HIGH", LabResultMapper.FLAG_ABNORMAL -> com.example.hms.enums.InBasketPriority.URGENT;
            // QA D286: no range grades a qualitative answer; its recorded flag does.
            default -> recorded != null && recorded != AbnormalFlag.NORMAL
                ? com.example.hms.enums.InBasketPriority.URGENT
                : com.example.hms.enums.InBasketPriority.NORMAL;
        };
        // QA D931: a value the clinician may already have acted on has changed;
        // that is never a routine item, whatever the new value grades as.
        // QA D1092: no range could grade the value (its unit matches none), so
        // nothing can say it is not critical. The clinician reviews it.
        if ((superseded != null || ungraded) && priority == com.example.hms.enums.InBasketPriority.NORMAL) {
            return com.example.hms.enums.InBasketPriority.URGENT;
        }
        return priority;
    }

    /**
     * The correction (QA D931) or ungraded (QA D1092) wording of the item, as text
     * and as keys (QA D1053: each reader sees it in their language). Returns the title.
     */
    private static String describeChange(com.example.hms.payload.dto.clinical.CreateInBasketItemRequest request,
                                         String title, LabResult labResult, LabResult superseded, boolean ungraded,
                                         boolean unitsDiffer) {
        if (superseded != null) {
            // QA D931: the item says it replaces a result, and from what to what.
            Object[] titleArgs = {title};
            Object[] bodyArgs = {
                com.example.hms.service.lab.LabResultReleaseNotifier.valueOf(superseded),
                com.example.hms.service.lab.LabResultReleaseNotifier.valueOf(labResult)
            };
            request.setTitleKey(CORRECTION_IN_BASKET_TITLE_KEY);
            request.setTitleArgs(titleArgs);
            request.setBody(com.example.hms.utility.MessageUtil.resolve(
                com.example.hms.service.i18n.NotificationLocales.STAFF, CORRECTION_IN_BASKET_BODY_KEY, bodyArgs));
            request.setBodyKey(CORRECTION_IN_BASKET_BODY_KEY);
            request.setBodyArgs(bodyArgs);
            return com.example.hms.utility.MessageUtil.resolve(
                com.example.hms.service.i18n.NotificationLocales.STAFF, CORRECTION_IN_BASKET_TITLE_KEY, titleArgs);
        }
        if (ungraded) {
            Object[] bodyArgs = {
                com.example.hms.service.lab.LabResultReleaseNotifier.valueOf(labResult)
            };
            if (unitsDiffer) {
                request.setBody(com.example.hms.utility.MessageUtil.resolve(
                    com.example.hms.service.i18n.NotificationLocales.STAFF, UNGRADED_IN_BASKET_BODY_KEY, bodyArgs));
                request.setBodyKey(UNGRADED_IN_BASKET_BODY_KEY);
            } else {
                // QA D1394: not a question of units; a limit that settles no grade.
                request.setBody(com.example.hms.utility.MessageUtil.resolve(
                    com.example.hms.service.i18n.NotificationLocales.STAFF, GRADE_UNKNOWN_IN_BASKET_BODY_KEY, bodyArgs));
                request.setBodyKey(GRADE_UNKNOWN_IN_BASKET_BODY_KEY);
            }
            request.setBodyArgs(bodyArgs);
        }
        return title;
    }


    /**
     * The ORU enqueued at creation went out as preliminary (OBX-11 P), because
     * that is what an unreleased result is; without a second message a receiver
     * would hold that preliminary for ever.
     *
     * <p>Two conditions, both learned the hard way:
     *
     * <p>Only for a result WE created. A result INGESTED from an analyzer
     * (MLLP ORU^R01) never had a first message from us, so enqueuing one on
     * release would transmit an unsolicited result back to the instrument
     * peers — carrying OBR-2 = our internal order UUID, which is not the
     * accession number the analyzer knows the order by.
     *
     * <p>The signal is the row's own provenance, not the order's. Asking
     * whether an ORU had ever gone out for the ORDER was too coarse: an order
     * holding both a hand-entered result and an ingested one answered yes, and
     * releasing the ingested one then sent exactly the unsolicited message with
     * the internal identifier that this guard exists to prevent. An ingested
     * row carries the sending system's message control id; a row we created
     * carries none.
     *
     * <p>And after commit, in its own transaction, with the id only. An enqueue
     * inside this transaction is inserted and validated at commit, so its
     * try/catch catches nothing and an outbox failure would roll back the
     * release — the clinical write — for the sake of a message.
     */
    private void enqueueReleasedObservationAfterCommit(LabResult labResult) {
        if (wasIngestedFromAnAnalyzer(labResult)) {
            LOG.debug("Release of result {} not transmitted — it was ingested from {}, not sent by us",
                labResult.getId(), labResult.getSourceSendingApplication());
            return;
        }
        UUID labResultId = labResult.getId();
        // The catch belongs HERE, outside the REQUIRES_NEW proxy: the enqueue's
        // INSERT is validated and written when that inner transaction commits,
        // so a catch inside the service method never sees the failure. And an
        // exception escaping an afterCommit callback propagates to whoever
        // committed — the endpoint would answer 500 for a release that DID
        // happen, and the retry would hit the already-released early return and
        // never enqueue anything. The release is the clinical write; the
        // message is not.
        TransactionCallbacks.afterCommit(() -> {
            try {
                instrumentOutboxService.enqueueReleasedObservation(labResultId);
            } catch (RuntimeException ex) {
                LOG.error("Released ORU^R01 not enqueued for result {}: {}",
                    labResultId, ex.getMessage(), ex);
            }
        });
    }

    @Override
    @Transactional
    public LabResultResponseDTO signLabResult(UUID id, LabResultSignatureRequestDTO request, Locale locale) {
        LabResult labResult = labResultRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));
        requireResultInActiveHospital(labResult);

        Hospital hospital = extractHospitalFromLabOrder(labResult.getLabOrder());
        // B1: signing and releasing are different acts, and only releasing is
        // the laboratory's. Three things say so: this endpoint admits DOCTOR
        // and MIDWIFE where /release admits lab roles only, its own summary
        // calls it "a clinician signature", and signing auto-acknowledges —
        // and acknowledging is the ORDERING CLINICIAN confirming receipt (see
        // below). Restricting it to the running laboratory removed the
        // attending doctor's signature from every outsourced order, which is
        // exactly the person who has to take that result into the chart. So
        // the actor is judged at the hospital they act at, either side of the
        // relationship; a third hospital never reaches here (404 above).
        UUID hospitalId = authorityHospitalId(labResult.getLabOrder(), hospital,
            roleValidator.requireActiveHospitalId());
        UUID actorId = authService.getCurrentUserId();

        validateSignPermissions(actorId, hospitalId);
        // Outside the laboratory, only a result the signer can read is signed: the same rule as GET /lab-results/{id}.
        if (!com.example.hms.security.ClinicalActor.readsUnreleasedLabResults(
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication())
            && !isCurrentForReader(labResult)) {
            throw new ResourceNotFoundException(LAB_RESULT_NOT_FOUND);
        }
        // The signature is for the value the signer was shown: a result returned and corrected while the form was
        // open is refused. Acknowledge and read-back need no version, a released result being immutable.
        requireWorkflowVersion(labResult, request == null ? null : request.getWorkflowVersion());
        requireWaiting(labResult);

        String actorDisplay = resolveActorDisplay(actorId, hospitalId);
        LocalDateTime now = LocalDateTime.now();

        labResult.setSignedAt(now);
        labResult.setSignedByUserId(actorId);
        labResult.setSignedByDisplay(actorDisplay);
        labResult.setSignatureValue(normalizeSignatureValue(request));
        labResult.setSignatureNotes(normalizeSignatureNotes(request));

        // Signing and acknowledging are both the receiving clinician's, and
        // this endpoint does the two together. Folding them is mostly a
        // harmless convenience — except on a critical result, where the
        // auto-acknowledge would silence the escalation sweep with no read-back
        // ever recorded, bypassing the guard on the acknowledge path. A signed
        // critical result therefore stays unacknowledged (and the sweep keeps
        // chasing) until someone reads the value back.
        if (labResult.getCriticalNotifiedAt() == null || labResult.getCriticalReadBackAt() != null) {
            labResult.setAcknowledged(true);
            labResult.setAcknowledgedAt(now);
            labResult.setAcknowledgedByUserId(actorId);
            labResult.setAcknowledgedByDisplay(actorDisplay);
        }

        labResultRepository.save(labResult);
        return responseAfterWrite(labResult);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultResponseDTO> getLabResultsByLabOrderId(UUID labOrderId, Locale locale) {
    return labResultRepository.findByLabOrder_Id(labOrderId).stream()
        .map(labResultMapper::toResponseDTO)
        .toList();
    }

    private Hospital extractHospitalFromLabOrder(LabOrder labOrder) {
        if (labOrder.getHospital() != null) {
            return labOrder.getHospital();
        }

        if (labOrder.getEncounter() != null && labOrder.getEncounter().getHospital() != null) {
            return labOrder.getEncounter().getHospital();
        } else if (labOrder.getPatient().getPrimaryHospital() != null) {
            return labOrder.getPatient().getPrimaryHospital();
        } else {
            throw new ResourceNotFoundException("labOrder.hospitalUnresolved", labOrder.getId());
        }
    }

    private void validateReleasePermissions(UUID userId, UUID runningHospitalId, UUID actingHospitalId) {
        if (userId == null) {
            throw new BusinessException("lab.result.releaseUserUnknown");
        }
        if (authService.hasRole(ROLE_SUPER_ADMIN)) {
            return;
        }
        if (runningHospitalId == null) {
            throw new BusinessException("lab.result.releaseHospitalUnknown");
        }
        // B1: an order sent to another laboratory is released there. The
        // ordering hospital still reads the result — this is not a 404 — but
        // it does not sign off work it did not do.
        if (actingHospitalId != null && !actingHospitalId.equals(runningHospitalId)) {
            throw new BusinessException(
                "lab.result.releaseOtherLab");
        }
        UUID hospitalId = runningHospitalId;

        // LabResultAuthority.RELEASE_ROLES, checked against the caller's
        // assignment at THIS hospital (B10). This list used to admit doctors,
        // nurses, midwives and hospital admins — exactly the roles the
        // annotation had already shut out, so a doctor holding a lab role at
        // some other hospital could still release here.
        boolean allowed = roleValidator.isLabScientist(userId, hospitalId)
            || roleValidator.isLabManager(userId, hospitalId)
            || roleValidator.hasRole(userId, hospitalId, ROLE_LAB_DIRECTOR);

        if (!allowed) {
            throw new BusinessException("lab.result.releaseRoleRequired");
        }
    }

    private void validateSignPermissions(UUID userId, UUID hospitalId) {
        if (userId == null) {
            throw new BusinessException("lab.result.signUserUnknown");
        }
        if (authService.hasRole(ROLE_SUPER_ADMIN)) {
            return;
        }
        if (hospitalId == null) {
            throw new BusinessException("lab.result.signHospitalUnknown");
        }

        // QA D5002 (r82): a physician and a surgeon sign as a doctor does; a refusal is a 403.
        boolean allowed = roleValidator.isSigningPhysician(userId, hospitalId)
            || roleValidator.isMidwife(userId, hospitalId)
            || roleValidator.isLabScientist(userId, hospitalId);

        if (!allowed) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.signRoleRequired");
        }
    }

    private String resolveActorDisplay(UUID userId, UUID hospitalId) {
        if (userId == null) {
            return UNKNOWN_CLINICIAN;
        }

        if (hospitalId != null) {
            var assignment = assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(userId, hospitalId);
            if (assignment.isPresent()) {
                return formatUserDisplay(assignment.get().getUser());
            }
        }

        return assignmentRepository.findFirstByUserIdAndActiveTrue(userId)
            .map(UserRoleHospitalAssignment::getUser)
            .map(this::formatUserDisplay)
            .or(() -> userRepository.findById(userId).map(this::formatUserDisplay))
            .orElse(UNKNOWN_CLINICIAN);
    }

    private String formatUserDisplay(User user) {
        if (user == null) {
            return UNKNOWN_CLINICIAN;
        }
        String fullName = (nullToEmpty(user.getFirstName()) + " " + nullToEmpty(user.getLastName())).trim();
        if (StringUtils.hasText(fullName)) {
            return fullName;
        }
        if (StringUtils.hasText(user.getEmail())) {
            return user.getEmail();
        }
        if (StringUtils.hasText(user.getUsername())) {
            return user.getUsername();
        }
        return UNKNOWN_CLINICIAN;
    }

    private String normalizeSignatureValue(LabResultSignatureRequestDTO request) {
        if (request == null) {
            return null;
        }
        String signature = request.getSignature();
        return StringUtils.hasText(signature) ? signature.trim() : null;
    }

    private String normalizeSignatureNotes(LabResultSignatureRequestDTO request) {
        if (request == null) {
            return null;
        }
        String notes = request.getNotes();
        return StringUtils.hasText(notes) ? notes.trim() : null;
    }

    // ── MVP3 helpers ─────────────────────────────────────────────────────────

    /**
     * Auto-release only a result that is normal by BOTH signals: the HL7
     * abnormal flag (set by MLLP inbound) and the mapper's reference-range
     * severity (the only signal a manually entered result has). LOW, HIGH
     * and CRITICAL stay unreleased for a human; UNSPECIFIED (no reference
     * range on the test) counts as "nothing abnormal found" — except when
     * ranges exist and none is in the result's unit: that result was never
     * graded, so a person reviews it on the release worklist.
     */
    private void performAutoVerification(LabResult result, String severity) {
        // r63 D2304: a rejected QC run holds the result for a person, who may override with a reason.
        if (!autoVerificationEnabled || notGradedByAnyRange(result) || qcReleaseGate.isBlocked(result.getLabOrder())) {
            return;
        }
        boolean rangeSaysNormal = "NORMAL".equalsIgnoreCase(severity);
        boolean rangeSilent = severity == null || LabResultMapper.FLAG_UNSPECIFIED.equalsIgnoreCase(severity);
        AbnormalFlag flag = result.getAbnormalFlag();
        // D31: something must have graded the result NORMAL - the range or an
        // explicit flag. No range and no flag is "not interpreted", which a
        // person releases from the worklist, never the autoverifier.
        boolean gradedNormal = (rangeSaysNormal && (flag == null || flag == AbnormalFlag.NORMAL))
            || (rangeSilent && flag == AbnormalFlag.NORMAL);
        if (!result.isReleased() && gradedNormal) {
            result.setReleased(true);
            result.setReleasedAt(LocalDateTime.now());
            result.setReleasedByDisplay(AUTO_RELEASE_DISPLAY);
            labResultRepository.save(result);
            LOG.debug("Auto-verified result {}", result.getId());
        }
    }

    /** Filed under the order, whose history shows what completed it. */
    private void auditOrderCompletedLate(LabOrder order, UUID actorId, UUID hospitalId) {
        AuditEventRequestDTO event = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.LAB_ORDER_UPDATED)
            .status(AuditStatus.SUCCESS)
            .userId(actorId)
            .hospitalId(hospitalId)
            .patientId(order.getPatient() == null ? null : order.getPatient().getId())
            .eventDescription("Laboratory order completed: its results were already released")
            .entityType("LAB_ORDER")
            .resourceId(order.getId().toString())
            .build();
        logAfterCommit(event);
    }

    /**
     * S1753-6: a result released by auto-verification leaves the same release row as one released by hand, or it
     * is never counted. The laboratory that ran it is named, nobody is named as its releaser (a user name would be
     * looked up among the accounts; none given files the row under SYSTEM), and the row is written once the result
     * is committed, from ids only.
     */
    private void auditAutoReleaseAfterCommit(LabResult result, LabOrder order) {
        AuditEventRequestDTO event = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.LAB_RESULT_RELEASED)
            .status(AuditStatus.SUCCESS)
            .hospitalId(runningHospitalId(order, extractHospitalFromLabOrder(order)))
            .patientId(order.getPatient() == null ? null : order.getPatient().getId())
            .eventDescription("Autoverification on entry")
            .entityType(LAB_RESULT_REFERENCE_TYPE)
            .resourceId(String.valueOf(result.getId()))
            .build();
        logAfterCommit(event);
    }

    /** The states of a reflex order that still stands (neither cancelled nor voided). */
    private static final java.util.Set<LabOrderStatus> WITHDRAWN = java.util.EnumSet.of(
        LabOrderStatus.CANCELLED, LabOrderStatus.ENTERED_IN_ERROR);
    /** The states in which a reflex order's specimen is in the laboratory's hands but nothing is reported yet. */
    private static final java.util.Set<LabOrderStatus> SPECIMEN_IN_PROGRESS = java.util.EnumSet.of(
        LabOrderStatus.COLLECTED, LabOrderStatus.RECEIVED, LabOrderStatus.IN_PROGRESS);

    /**
     * R116-P2-02: reflex testing follows a VERIFIED result. A rule used to fire when the value was typed: 1,42
     * ordered an NFS (rule > 1,2), the value was returned, corrected to 0,58 and validated, and the NFS stayed
     * ordered and billed. Called only once a result is released (by a person, by auto-verification, or by the
     * HL7 inbound path), and each time one is, it reconciles every active rule of the order's test with the
     * order's current validated results (a released correction replaces the value it corrects):
     * <ul>
     *   <li>a rule met with no standing order of its own adds one (never two);</li>
     *   <li>a rule no longer met withdraws the order it added: cancelled through the order's cancel while
     *       nothing was collected for it, else the laboratory is told to decide (a tube is never cancelled
     *       over).</li>
     * </ul>
     */
    private void reflexOnValidatedResult(LabResult result) {
        LabOrder parent = result.getLabOrder();
        if (parent == null || parent.getId() == null || parent.getLabTestDefinition() == null) return;
        UUID testDefId = parent.getLabTestDefinition().getId();
        List<LabReflexRule> rules = labReflexRuleRepository
            .findByTriggerTestDefinition_IdAndActiveTrue(testDefId);
        if (rules == null || rules.isEmpty()) return;
        List<LabResult> validated = currentValidatedResults(parent, result);
        List<LabOrder> standing = standingReflexOrders(parent.getId());
        for (LabReflexRule rule : rules) {
            reconcileRule(rule, parent, result, validated, standing);
        }
    }

    /** One rule: added when met with no order of its own standing, withdrawn when no longer met. */
    private void reconcileRule(LabReflexRule rule, LabOrder parent, LabResult result, List<LabResult> validated,
                               List<LabOrder> standing) {
        boolean met = validated.stream().anyMatch(current -> evaluateReflexCondition(rule.getCondition(), current));
        List<LabOrder> added = standing.stream().filter(child -> addedBy(child, rule)).toList();
        if (met && added.isEmpty()) {
            createReflexChildOrder(rule, parent, result);
        } else if (!met) {
            added.forEach(child -> withdrawReflexOrder(child, result));
        }
    }

    /** The reflex orders added on {@code parentId} that are neither cancelled nor voided. */
    private List<LabOrder> standingReflexOrders(UUID parentId) {
        List<LabOrder> children = labOrderRepository.findByReflexParentOrderId(parentId);
        List<LabOrder> standing = new ArrayList<>();
        if (children == null) {
            return standing;
        }
        for (LabOrder child : children) {
            if (child != null && child.getId() != null && !WITHDRAWN.contains(child.getStatus())) {
                standing.add(child);
            }
        }
        return standing;
    }

    /** The released results of the order that no released correction replaced, {@code result} among them. */
    private List<LabResult> currentValidatedResults(LabOrder parent, LabResult result) {
        List<LabResult> current = new ArrayList<>();
        current.add(result);
        List<LabResult> onOrder = labResultRepository.findByLabOrder_Id(parent.getId());
        for (LabResult other : onOrder == null ? List.<LabResult>of() : onOrder) {
            if (other != null && other != result && !Objects.equals(other.getId(), result.getId())
                    && other.isReleased() && other.getSupersededByResultId() == null
                    && !Objects.equals(other.getId(), result.getSupersedesResultId())) {
                current.add(other);
            }
        }
        return current;
    }

    /**
     * The order this rule added: by the rule id kept on it (V725), else, for an order added before that was
     * kept and whose rule V725 could not name, by the test the rule orders.
     */
    private static boolean addedBy(LabOrder child, LabReflexRule rule) {
        if (child.getReflexRuleId() != null) {
            return child.getReflexRuleId().equals(rule.getId());
        }
        LabTestDefinition orderedTest = rule.getReflexTestDefinition();
        UUID ordered = orderedTest != null ? orderedTest.getId() : null;
        return ordered != null && ordered.equals(testIdOf(child));
    }

    /** The test an order was placed for: its kept column, else its definition's id. */
    private static UUID testIdOf(LabOrder order) {
        if (order.getLabTestDefinitionId() != null) {
            return order.getLabTestDefinitionId();
        }
        LabTestDefinition definition = order.getLabTestDefinition();
        return definition != null ? definition.getId() : null;
    }

    /**
     * R116-P2-02: the validated value no longer meets the rule that added {@code child}. Cancelled through the
     * order's cancel while nothing was collected for it (it then leaves the bill and its prescriber is told);
     * once a specimen is in the laboratory's hands the laboratory is told instead. A reported order is left.
     */
    private void withdrawReflexOrder(LabOrder child, LabResult result) {
        UUID childId = child.getId();
        String reason = com.example.hms.utility.MessageUtil.resolve("lab.order.reflexCancelled.reason",
            com.example.hms.service.lab.LabResultReleaseNotifier.parentOrderCodeOf(child));
        if (labOrderService.cancelReflexOrderNoLongerIndicated(childId, reason)) {
            Hospital childHospital = child.getHospital();
            com.example.hms.model.Patient childPatient = child.getPatient();
            logAfterCommit(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.LAB_ORDER_CANCELLED)
                .status(AuditStatus.SUCCESS)
                .userId(authService.getCurrentUserId())
                .hospitalId(childHospital != null ? childHospital.getId() : null)
                .patientId(childPatient != null ? childPatient.getId() : null)
                .eventDescription("Reflex lab order cancelled: the validated result no longer meets its rule")
                .entityType("LAB_ORDER")
                // No details: lab audit details are a reviewed allow-list (LabAuditDetails); the order row
                // itself keeps its parent and rule.
                .resourceId(String.valueOf(childId))
                .build());
            LOG.info("Reflex order {} cancelled: result {} no longer meets its rule", childId, result.getId());
            return;
        }
        LabOrderStatus committed = labOrderRepository.findStatusById(childId);
        if (committed != null && SPECIMEN_IN_PROGRESS.contains(committed)) {
            routingNotifier.notifyReflexNoLongerIndicated(child);
            LOG.info("Reflex order {} has a specimen; its laboratory is told result {} no longer meets its rule",
                childId, result.getId());
        }
    }

    private boolean evaluateReflexCondition(String conditionJson, LabResult result) {
        try {
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> cond =
                new tools.jackson.databind.ObjectMapper()
                    .readValue(conditionJson, java.util.Map.class);
            if (cond.containsKey("severityFlag")) {
                String required = (String) cond.get("severityFlag");
                AbnormalFlag flag = result.getAbnormalFlag() != null
                    ? result.getAbnormalFlag() : AbnormalFlag.NORMAL;
                // A rule written against the family ("ABNORMAL") fires on
                // either direction; a directional rule stays exact.
                return required.equalsIgnoreCase(flag.name())
                    || required.equalsIgnoreCase(flag.severity().name());
            }
            if (cond.containsKey("thresholdValue") && cond.containsKey("thresholdOperator")) {
                double threshold = ((Number) cond.get("thresholdValue")).doubleValue();
                String operator = (String) cond.get("thresholdOperator");
                // QA D1394: the one reading of a value; a comparator meets a threshold
                // only when its bound settles it (">12" GT 11 does, ">1" GT 11 does not).
                return LabResultValueRules.numericValue(result.getResultValue())
                    .map(parsed -> meetsThreshold(parsed, operator, threshold))
                    .orElse(false);
            }
        } catch (Exception e) {
            LOG.warn("Failed to evaluate reflex condition '{}' for result {}: {}",
                conditionJson, result.getId(), e.getMessage());
        }
        return false;
    }

    /** QA D1092 / D1394: the test has ranges and none graded this value; a person reads it. */
    private boolean notGradedByAnyRange(LabResult result) {
        return labResultMapper.isUngradedForUnitMismatch(result) || labResultMapper.isGradeUnknown(result);
    }

    private static boolean meetsThreshold(LabResultValueRules.NumericValue parsed, String operator, double threshold) {
        double value = parsed.number();
        String op = operator.toUpperCase(java.util.Locale.ROOT);
        return switch (parsed.bound()) {
            case EXACT -> switch (op) {
                case "GT" -> value > threshold;
                case "GTE" -> value >= threshold;
                case "LT" -> value < threshold;
                case "LTE" -> value <= threshold;
                default -> false;
            };
            case ABOVE -> ("GT".equals(op) || "GTE".equals(op)) && value >= threshold;
            case BELOW -> ("LT".equals(op) || "LTE".equals(op)) && value <= threshold;
        };
    }

    /** A test shared by the platform (no hospital), or one defined at {@code hospitalId}. */
    private static boolean definedHereOrShared(UUID definitionHospitalId, UUID hospitalId) {
        return definitionHospitalId == null || definitionHospitalId.equals(hospitalId);
    }

    private void createReflexChildOrder(LabReflexRule rule, LabOrder parent, LabResult result) {
        LabTestDefinition reflexDef = labTestDefinitionRepository
            .findById(rule.getReflexTestDefinition().getId()).orElse(null);
        if (reflexDef == null) {
            LOG.warn("Reflex rule {} references unknown test definition {}",
                rule.getId(), rule.getReflexTestDefinition().getId());
            return;
        }
        if (!reflexDef.isOrderable()) {
            LOG.warn("Reflex rule {} references an unavailable or unapproved test definition; no new order created", rule.getId());
            return;
        }
        // A rule orders a shared test, or one defined at its trigger test's hospital: a row
        // written before that was checked never orders another hospital's test.
        UUID orderedHospitalId = reflexDef.getHospital() != null ? reflexDef.getHospital().getId() : null;
        LabTestDefinition trigger = rule.getTriggerTestDefinition();
        UUID triggerHospitalId = trigger != null && trigger.getHospital() != null ? trigger.getHospital().getId() : null;
        if (orderedHospitalId != null && !orderedHospitalId.equals(triggerHospitalId)) {
            LOG.warn("Reflex rule {} orders a test defined outside its trigger test's hospital; no new order created", rule.getId());
            return;
        }
        // ...and every hospital-defined test the rule names belongs to the order's own
        // hospital: an order placed before test ownership was checked may carry another
        // hospital's test, and its rules never order that hospital's tests here.
        UUID orderHospitalId = parent.getHospital() != null ? parent.getHospital().getId() : null;
        if (!definedHereOrShared(triggerHospitalId, orderHospitalId)
            || !definedHereOrShared(orderedHospitalId, orderHospitalId)) {
            LOG.warn("Reflex rule {} names a test defined outside order {}'s hospital; no new order created",
                rule.getId(), parent.getId());
            return;
        }
        LabOrder child = LabOrder.builder()
            .patient(parent.getPatient())
            .orderingStaff(parent.getOrderingStaff())
            .encounter(parent.getEncounter())
            .labTestDefinition(reflexDef)
            .hospital(parent.getHospital())
            .performingHospital(parent.getPerformingHospital())
            .assignment(parent.getAssignment())
            .orderDatetime(LocalDateTime.now())
            .status(LabOrderStatus.ORDERED)
            .priority(parent.getPriority())
            // R116-P2-02: the parent's indication and necessity (the clinician's own words, which the reflex
            // test continues), never an English sentence with an id. Where it came from is data: the parent
            // order, its number and the rule, which the portal labels in the reader's language.
            .clinicalIndication(reflexIndication(parent))
            .medicalNecessityNote(parent.getMedicalNecessityNote())
            .reflexParentOrderId(parent.getId())
            .reflexParentOrderNumber(parent.getOrderNumber())
            .reflexRuleId(rule.getId())
            .reflexAfterValidation(Boolean.TRUE)
            .orderChannel(parent.getOrderChannel())
            .orderChannelOther(parent.getOrderChannelOther())
            // A reflex order is the parent order continued (B12): the same
            // medical necessity, the same provider, the same documentation.
            // createLabOrder mandates these; the child used to carry none.
            // NOT copied: providerSignatureDigest / signedAt / signedByUserId.
            // The provider attested to the PARENT test; copying their
            // e-signature onto a test the rule ordered would fabricate an
            // attestation. The entity persists without one (only the REST
            // create path demands a signature), so the child records
            // truthfully that no provider signed it.
            .primaryDiagnosisCode(parent.getPrimaryDiagnosisCode())
            .additionalDiagnosisCodes(new ArrayList<>(parent.getAdditionalDiagnosisCodes() != null
                ? parent.getAdditionalDiagnosisCodes() : List.of()))
            .orderingProviderNpi(parent.getOrderingProviderNpi())
            .documentationSharedWithLab(parent.isDocumentationSharedWithLab())
            .documentationReference(parent.getDocumentationReference())
            .build();
        // The duplicate warning, as on every new order: a reflex order of a
        // test the patient already has active here is still placed (a rule,
        // not a person, ordered it; nobody to warn), and is recorded as an
        // unacknowledged duplicate on its audit trail.
        List<LabOrder> duplicates = labOrderDuplicateCheck.find(child);
        LabOrder saved = labOrderRepository.save(child);
        // The readable number is generated by the database on insert, as in createLabOrder: without the flush the
        // notices below named the order by its id.
        labOrderRepository.flush();
        labOrderDuplicateCheck.report(saved, duplicates, false, null, null);
        if (urgentOrderNotices == null || !urgentOrderNotices.labOrderSaved(saved, null)) {
            routingNotifier.notifyPerformingLab(saved);
            routingNotifier.notifyReflexOrderAdded(saved);
        }
        // R116-P2-02: the clinician the order is filed under is told a test was added in their name.
        if (releaseNotifier != null) {
            releaseNotifier.prescriberReflexOrderAdded(saved);
        }
        LOG.info("Created reflex child order {} (test: {}) triggered by result {}",
            saved.getId(), reflexDef.getTestCode(), result.getId());
    }

    /**
     * The parent's clinical indication; for a parent without one (a row from before it was required), the
     * reflex indication in the request's language, naming the parent by number.
     */
    private static String reflexIndication(LabOrder parent) {
        String indication = parent.getClinicalIndication();
        if (indication != null && !indication.isBlank()) {
            return indication;
        }
        String number = parent.getOrderNumber();
        return com.example.hms.utility.MessageUtil.resolve("lab.order.reflexIndication",
            number == null || number.isBlank() ? "—" : number);
    }

    private void validateLabResultAuthor(UUID userId, UUID hospitalId) {
        // A real super-admin is unscoped by design across this product, and the
        // edge matcher admits them to POST /lab-results (B8). Without the same
        // bypass validateReleasePermissions has, they reached this check with
        // no per-hospital assignment and got a 400 from their own endpoint.
        if (authService.hasRole(ROLE_SUPER_ADMIN)) {
            return;
        }
        if (!holdsLabResultAuthorRole(userId, hospitalId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException("lab.result.noRoleHere");
        }
    }

    /** A live lab or clinical role at this hospital, asked of the database; no super-admin bypass. */
    private boolean holdsLabResultAuthorRole(UUID userId, UUID hospitalId) {
        return roleValidator.hasRole(userId, hospitalId, "ROLE_LAB_SCIENTIST")
            || roleValidator.isMidwife(userId, hospitalId)
            || roleValidator.isSigningPhysician(userId, hospitalId)
            || roleValidator.isNurse(userId, hospitalId)
            || roleValidator.isLabTechnician(userId, hospitalId)
            || roleValidator.isLabManager(userId, hospitalId)
            || roleValidator.hasRole(userId, hospitalId, ROLE_LAB_DIRECTOR)
            || roleValidator.hasRole(userId, hospitalId, "ROLE_QUALITY_MANAGER");
    }

    /**
     * QA D709: the read-back answered 200 and marked acknowledged a result
     * whose GET was 404 because it was not released. Acting on a result is
     * reading it, so an unreleased result answers the same 404 here.
     */
    private static void requireReleasedForClinician(LabResult result) {
        if (!result.isReleased()) {
            throw new ResourceNotFoundException(LAB_RESULT_NOT_FOUND);
        }
    }

    private void acknowledgeResult(LabResult result, UUID userId) {
        if (result.isAcknowledged()) {
            LOG.debug("Lab result {} already acknowledged", result.getId());
            return;
        }
        // A critical result cannot be acknowledged without a read-back. Until
        // the 2026-08-21 reassessment this path silenced the escalation sweep
        // (which exits on acknowledged=false) with no read-back ever recorded —
        // the whole ceremony was optional for exactly the results it exists
        // for. The read-back path sets acknowledged itself on a match, so this
        // guard never blocks it.
        if (result.getCriticalNotifiedAt() != null && result.getCriticalReadBackAt() == null) {
            throw new BusinessException("lab.result.criticalNeedsReadBack");
        }
        result.setAcknowledged(true);
        result.setAcknowledgedAt(LocalDateTime.now());
        result.setAcknowledgedByUserId(userId);
        result.setAcknowledgedByDisplay(resolveDisplayName(result));
        labResultRepository.save(result);
    }

    /**
     * The readable trend around a result the caller already passed
     * {@code requireResultInActiveHospital} for, so a null scope here is a
     * verified super-admin in global view. Not accounted: the caller accounts
     * the result and its trend together.
     */
    private List<LabResult> readableTrendFor(LabResult source, boolean includeUnreleased) {
        LabOrder labOrder = source.getLabOrder();
        if (labOrder == null
            || labOrder.getPatient() == null
            || labOrder.getPatient().getId() == null
            || labOrder.getLabTestDefinition() == null
            || labOrder.getLabTestDefinition().getId() == null) {
            return List.of();
        }
        return readableTrendRows(labOrder.getPatient().getId(), labOrder.getLabTestDefinition().getId(),
            actingHospitalOrVerifiedGlobalView(LAB_RESULT_NOT_FOUND), includeUnreleased);
    }

    private List<LabResultTrendPointDTO> toTrendPoints(List<LabResult> rows) {
        return rows.stream()
            .map(labResultMapper::toTrendPointDTO)
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(LabResultTrendPointDTO::getResultDate, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
    }

    /**
     * A patient's newest results for one test, limited to what the acting
     * hospital may read.
     *
     * <p>Every trend read here used to call the unscoped
     * {@code findTop12ByLabOrder_Patient_IdAndLabOrder_LabTestDefinition_Id...} (now deleted)
     * finder: {@code GET /lab-results/patient/{patientId}/test/{id}/compare-
     * sequential} handed any clinician at any hospital another hospital's
     * patient's last twelve values with the patient's name, and the trend on
     * a result the caller legitimately holds carried the same patient's values
     * from hospitals the caller has no relationship with.
     *
     * <p>Readable means B1's predicate widened by the patient-read rule:
     * {@link LabOrder#isHandledBy} (ordering hospital OR performing
     * laboratory), or an order placed at a hospital
     * {@code RecordAccessPolicy.readableHospitalIds} opens on the treatment
     * relationship. The query narrows by the same rule; the predicate is
     * applied again to what comes back so the rule has one authoritative,
     * tested statement. A patient with nothing readable here yields the same
     * empty list as a patient who does not exist.
     *
     * <p>{@code actingHospitalId == null} is reached only by a verified
     * super-admin in global view (the callers gate it), who keeps the
     * cross-hospital trend the result itself is shown under. It goes through
     * the same query, with its {@code globalView} flag: there is no unscoped
     * trend finder left to call.
     */
    private List<LabResult> readableTrendRows(UUID patientId, UUID testDefinitionId, UUID actingHospitalId,
                                              boolean includeUnreleased) {
        org.springframework.data.domain.PageRequest window =
            org.springframework.data.domain.PageRequest.of(0, TREND_WINDOW);
        if (actingHospitalId == null) {
            // PostgreSQL rejects an empty IN list; the nil UUID names no hospital.
            List<LabResult> rows = labResultRepository.findTrendReadableAt(patientId, testDefinitionId,
                Set.of(NO_HOSPITAL), null, true, window);
            return includeUnreleased ? rows
                : ClinicalLabResultView.releasedAndCurrentAmongOrders(rows, labResultRepository::findByLabOrder_IdIn);
        }
        Set<UUID> readable = new java.util.HashSet<>(
            recordAccessPolicy.readableHospitalIds(currentPrincipalUserId(), patientId, actingHospitalId));
        readable.add(actingHospitalId);
        // A result follows the restriction of the visit its order was placed in.
        RestrictedVisitScope restricted = RestrictedVisitScope.of(
            recordAccessPolicy.withheldVisits(currentPrincipalUserId(), patientId, actingHospitalId));
        List<LabResult> readableRows = labResultRepository.findTrendReadableAt(patientId, testDefinitionId,
                readable, actingHospitalId, false, window)
            .stream()
            .filter(r -> isReadableAt(r, actingHospitalId, readable))
            .filter(restricted::admits)
            .toList();
        // QA D211: outside the laboratory an unreleased value is not a result
        // yet, in a trend any more than on its own. QA D741: nor is a released
        // value its correction or a newer duplicate replaced, judged against
        // every row of its order, not the row's own back-link.
        List<LabResult> shown = includeUnreleased ? readableRows
            : ClinicalLabResultView.releasedAndCurrentAmongOrders(readableRows, labResultRepository::findByLabOrder_IdIn);
        return shown.stream().limit(TREND_WINDOW).toList();
    }

    private static boolean isReadableAt(LabResult result, UUID actingHospitalId, Set<UUID> readableHospitalIds) {
        LabOrder order = result.getLabOrder();
        if (order == null) {
            return false;
        }
        UUID orderingHospitalId = com.example.hms.persistence.JpaProxyUtils.idOf(order.getHospital());
        return order.isHandledBy(actingHospitalId)
            || (orderingHospitalId != null && readableHospitalIds.contains(orderingHospitalId));
    }

    /**
     * Accounts everything one read surfaced, once: the result(s) the read is
     * about and the trend shown with them, deduplicated by id so the result a
     * trend hangs off is counted exactly once. Rows this laboratory performed
     * for another hospital go under the performing-laboratory description,
     * rows opened by the treatment relationship under the patient-read one -
     * one batch each, so one read is one disclosure per source and reason.
     *
     * <p>Never throws: accounting a read must not fail it.
     */
    private void recordReadReach(List<LabResult> shown, List<LabResult> trend) {
        // Everything inside the try, scope resolution included: accounting a
        // read that already passed its guard must never fail it.
        try {
            UUID actingHospitalId = roleValidator.requireActiveHospitalId();
            if (actingHospitalId == null) {
                return;
            }
            java.util.Map<UUID, LabResult> byId = new java.util.LinkedHashMap<>();
            java.util.stream.Stream.concat(shown.stream(), trend.stream())
                .filter(r -> r != null && r.getId() != null)
                .forEach(r -> byId.putIfAbsent(r.getId(), r));
            List<LabResult> surfaced = List.copyOf(byId.values());
            if (surfaced.isEmpty()) {
                return;
            }
            recordPerformedHereReach(surfaced);
            UUID patientId = surfaced.get(0).getLabOrder() != null && surfaced.get(0).getLabOrder().getPatient() != null
                ? surfaced.get(0).getLabOrder().getPatient().getId() : null;
            List<UUID> treatmentSources = surfaced.stream()
                .map(LabResult::getLabOrder)
                .filter(order -> order != null && !order.isHandledBy(actingHospitalId))
                .map(order -> com.example.hms.service.recordaccess.CrossHospitalReachRecorder.hospitalIdOf(order.getHospital()))
                .toList();
            reachRecorder.recordReach(patientId, actingHospitalId, currentPrincipalUserId(), null,
                com.example.hms.service.recordaccess.CrossHospitalReachRecorder.reachOf(treatmentSources, actingHospitalId),
                TREATMENT_REACH_DESCRIPTION);
        } catch (RuntimeException ex) {
            LOG.warn("Cross-hospital disclosure accounting failed for a lab result read: {}", ex.getMessage());
        }
    }

    /**
     * The reader's user id for the trend reads, from the HospitalContext as
     * {@code PatientLabResultServiceImpl} takes it. Not
     * {@code authService.getCurrentUserId()}: that throws for any principal
     * that is not a {@code CustomUserDetails} (an OIDC
     * {@code JwtAuthenticationToken}), which would turn every trend read by a
     * Keycloak-authenticated clinician into a 401.
     */
    private static UUID currentPrincipalUserId() {
        return com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
    }

    /**
     * A patient-subject read has no single-row owner to fall back on, so it
     * needs a hospital to be measured against, for everyone: the stance of
     * {@code PatientLabResultServiceImpl}, which refuses an unscoped staff read
     * rather than widen it. The refusal names no patient, so it is not an
     * oracle.
     */
    private UUID requireHospitalScopeForPatientRead() {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        return activeHospitalId;
    }

    private String resolveDisplayName(LabResult result) {
        if (result.getAssignment() != null && result.getAssignment().getUser() != null) {
            var user = result.getAssignment().getUser();
            String fullName = (nullToEmpty(user.getFirstName()) + " " + nullToEmpty(user.getLastName())).trim();
            if (!fullName.isEmpty()) {
                return fullName;
            }
            if (user.getEmail() != null) {
                return user.getEmail();
            }
        }
        return UNKNOWN_CLINICIAN;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    // ==================== Enhanced Trending Methods (Story #5) ====================

    @Override
    @Transactional(readOnly = true)
    public LabResultComparisonDTO compareLabResults(UUID currentResultId, Locale locale, boolean includeUnreleased) {
        LabResult current = labResultRepository.findById(currentResultId)
            // QA D741: outside the laboratory a superseded row or a legacy
            // duplicate is not the result, judged against its order's rows.
            .filter(r -> includeUnreleased || isCurrentForReader(r))
            .orElseThrow(() -> new ResourceNotFoundException(LAB_RESULT_NOT_FOUND));

        // Hospital scope enforcement: the shared single-row comparison, which
        // this used to copy inline, null-scope hole included.
        requireResultInActiveHospital(current);

        LabOrder labOrder = current.getLabOrder();
        if (labOrder == null || labOrder.getPatient() == null || labOrder.getLabTestDefinition() == null) {
            throw new BusinessException("lab.result.compareMissingData");
        }

        UUID patientId = labOrder.getPatient().getId();
        UUID testDefinitionId = labOrder.getLabTestDefinition().getId();

        List<LabResult> trendResults = readableTrendFor(current, includeUnreleased);
        // The compared result is returned with the patient's name, so it is
        // accounted with its trend - it used to be passed as "already
        // accounted" while nothing had accounted it.
        recordReadReach(List.of(current), trendResults);

        LabResult previous = trendResults.stream()
            .filter(r -> r.getResultDate().isBefore(current.getResultDate()))
            .findFirst()
            .orElse(null);

        List<LabResultTrendPointDTO> trendHistory = trendResults.stream()
            .map(labResultMapper::toTrendPointDTO)
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(LabResultTrendPointDTO::getResultDate, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();

        LabResultTrendPointDTO currentPoint = labResultMapper.toTrendPointDTO(current);
        LabResultTrendPointDTO previousPoint = previous != null ? labResultMapper.toTrendPointDTO(previous) : null;

        LabResultComparisonDTO.ComparisonMetadata comparison = calculateComparison(current, previous, trendHistory);

        return LabResultComparisonDTO.builder()
            .testCode(labOrder.getLabTestDefinition().getTestCode())
            .testName(labOrder.getLabTestDefinition().getName())
            .patientId(patientId.toString())
            .patientName(labOrder.getPatient().getFullName())
            .currentResult(currentPoint)
            .previousResult(previousPoint)
            .comparison(comparison)
            .trendHistory(trendHistory)
            .referenceRanges(extractReferenceRanges(labOrder))
            .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultComparisonDTO> compareSequentialResults(UUID patientId, UUID testDefinitionId, Locale locale,
                                                                 boolean includeUnreleased) {
        // This read had no tenant check at all: the unscoped finder, by the
        // patient id in the URL, returned any hospital's patient's last twelve
        // values with their name to any clinician anywhere.
        UUID actingHospitalId = requireHospitalScopeForPatientRead();
        List<LabResult> allResults = readableTrendRows(patientId, testDefinitionId, actingHospitalId, includeUnreleased);

        // Nothing readable here and no such patient are the same answer.
        if (allResults.isEmpty()) {
            return List.of();
        }
        recordReadReach(allResults, List.of());
        // Every row shares the patient and the test, so the trend each
        // comparison carries is this one list; it used to be re-queried once
        // per row, unscoped.
        List<LabResultTrendPointDTO> trendHistory = toTrendPoints(allResults);

        List<LabResultComparisonDTO> comparisons = new ArrayList<>();
        for (int i = 0; i < allResults.size(); i++) {
            LabResult current = allResults.get(i);
            LabResult previous = (i < allResults.size() - 1) ? allResults.get(i + 1) : null;

            LabResultTrendPointDTO currentPoint = labResultMapper.toTrendPointDTO(current);
            LabResultTrendPointDTO previousPoint = previous != null ? labResultMapper.toTrendPointDTO(previous) : null;

            LabResultComparisonDTO.ComparisonMetadata comparison = calculateComparison(current, previous, trendHistory);

            comparisons.add(LabResultComparisonDTO.builder()
                .testCode(current.getLabOrder().getLabTestDefinition().getTestCode())
                .testName(current.getLabOrder().getLabTestDefinition().getName())
                .patientId(patientId.toString())
                .patientName(current.getLabOrder().getPatient().getFullName())
                .currentResult(currentPoint)
                .previousResult(previousPoint)
                .comparison(comparison)
                .referenceRanges(extractReferenceRanges(current.getLabOrder()))
                .build());
        }

        return comparisons;
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultResponseDTO> getCriticalResults(UUID hospitalId, LocalDateTime since, Locale locale) {
        // Only a verified super-admin in global view may name the hospital in
        // the request; for anyone else a null scope is refused, not filled in
        // from the query string.
        UUID activeHospitalId = listScopeOrVerifiedGlobalView();
        UUID effectiveHospitalId = activeHospitalId != null ? activeHospitalId : hospitalId;
        // B1: a critical value is the running laboratory's to see and chase —
        // it is the one that produced it. These two were the last lab-side
        // reads still asking only who ordered.
        List<LabResult> candidates = labResultRepository.findHandledByHospitals(List.of(effectiveHospitalId));
        return surfaceCritical(candidates,
            r -> r.getResultDate() != null && r.getResultDate().isAfter(since));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultResponseDTO> getCriticalResultsRequiringAcknowledgment(UUID hospitalId, Locale locale) {
        // Only a verified super-admin in global view may name the hospital in
        // the request; for anyone else a null scope is refused, not filled in
        // from the query string.
        UUID activeHospitalId = listScopeOrVerifiedGlobalView();
        UUID effectiveHospitalId = activeHospitalId != null ? activeHospitalId : hospitalId;
        List<LabResult> candidates = labResultRepository.findHandledByHospitals(List.of(effectiveHospitalId));
        return surfaceCritical(candidates, r -> !r.isAcknowledged());
    }

    /**
     * The critical rows a caller actually gets, accounted for exactly.
     *
     * <p>Both critical-value endpoints read every result the hospital handles
     * and then filter hard — by date or acknowledgement, then by severity —
     * so accounting the query result rather than the answer wrote disclosures
     * for patients who were never surfaced, inflated every surfaced count,
     * and let a polled dashboard write without bound. The filtering happens
     * first now and only the survivors are accounted.
     *
     * <p>QA D2951 (r66): only a RELEASED result is listed. Before release the
     * row is the laboratory's draft: nobody is paged for it (QA D709), its GET,
     * acknowledge and read-back answer 404, yet both lists showed its value
     * hospital-wide and told the reader to have it read back. An unreleased
     * critical is chased from the release worklist, which only the laboratory
     * reads. {@code ClinicalLabResultReadPathGuardTest} keeps both lists on
     * this method.
     */
    private List<LabResultResponseDTO> surfaceCritical(List<LabResult> candidates,
                                                       java.util.function.Predicate<LabResult> queueFilter) {
        List<LabResult> surfaced = new ArrayList<>();
        List<LabResultResponseDTO> answer = new ArrayList<>();
        for (LabResult result : candidates) {
            if (ClinicalLabResultView.showsValue(result) && queueFilter.test(result)) {
                LabResultResponseDTO dto = labResultMapper.toResponseDTO(result);
                if (dto != null && labResultMapper.raisesCriticalAlert(dto.getSeverityFlag())) {
                    surfaced.add(result);
                    answer.add(dto);
                }
            }
        }
        recordPerformedHereReach(surfaced);
        return answer.stream()
            .sorted(Comparator.comparing(LabResultResponseDTO::getResultDate,
                Comparator.nullsLast(Comparator.naturalOrder())).reversed())
            .toList();
    }

    private LabResultComparisonDTO.ComparisonMetadata calculateComparison(LabResult current, LabResult previous, List<LabResultTrendPointDTO> trendHistory) {
        if (previous == null) {
            return LabResultComparisonDTO.ComparisonMetadata.builder()
                .trendDirection(LabResultComparisonDTO.TrendDirection.INSUFFICIENT_DATA)
                .significanceLevel("BASELINE")
                .interpretation(com.example.hms.utility.MessageUtil.resolve("lab.comparison.baseline"))
                .build();
        }

        String currentVal = current.getResultValue();
        String previousVal = previous.getResultValue();
        long daysBetween = ElapsedTime.daysBetween(previous.getResultDate(), current.getResultDate());

        // Attempt numeric comparison
        try {
            double currentNum = Double.parseDouble(currentVal);
            double previousNum = Double.parseDouble(previousVal);
            double absoluteChange = currentNum - previousNum;
            double percentageChange = ((currentNum - previousNum) / previousNum) * 100;

            LabResultComparisonDTO.TrendDirection direction = determineTrendDirection(trendHistory);
            String significance = determineSignificance(percentageChange);
            String interpretation = generateInterpretation(currentNum, previousNum, absoluteChange, percentageChange, daysBetween, LabResultMapper.unitOf(current));

            return LabResultComparisonDTO.ComparisonMetadata.builder()
                .absoluteChange((com.example.hms.utility.DisplayNumbers.decimal(absoluteChange, 2,
                    com.example.hms.utility.DisplayNumbers.requestLocale()) + " "
                    + (LabResultMapper.unitOf(current) != null ? LabResultMapper.unitOf(current) : "")).trim())
                .percentageChange(percentageChange)
                .trendDirection(direction)
                .daysBetween(daysBetween)
                .significanceLevel(significance)
                .crossedThreshold(false) // Future: Implement reference range boundary checking
                .interpretation(interpretation)
                .build();
        } catch (NumberFormatException e) {
            // Non-numeric comparison
            boolean changed = !currentVal.equalsIgnoreCase(previousVal);
            return LabResultComparisonDTO.ComparisonMetadata.builder()
                .absoluteChange(changed
                    ? com.example.hms.utility.MessageUtil.resolve("lab.comparison.changedFromTo", previousVal, currentVal)
                    : com.example.hms.utility.MessageUtil.resolve("lab.comparison.noChange"))
                .trendDirection(changed ? LabResultComparisonDTO.TrendDirection.FLUCTUATING : LabResultComparisonDTO.TrendDirection.STABLE)
                .daysBetween(daysBetween)
                .significanceLevel(changed ? "SIGNIFICANT" : "STABLE")
                .interpretation(com.example.hms.utility.MessageUtil.resolve(
                    changed ? "lab.comparison.qualitativeChange" : "lab.comparison.unchanged"))
                .build();
        }
    }

    private LabResultComparisonDTO.TrendDirection determineTrendDirection(List<LabResultTrendPointDTO> trendHistory) {
        if (trendHistory.size() < 2) {
            return LabResultComparisonDTO.TrendDirection.INSUFFICIENT_DATA;
        }

        List<Double> numericValues = trendHistory.stream()
            .map(point -> {
                try {
                    return Double.parseDouble(point.getResultValue());
                } catch (NumberFormatException e) {
                    return null;
                }
            })
            .filter(Objects::nonNull)
            .toList();

        if (numericValues.size() < 2) {
            return LabResultComparisonDTO.TrendDirection.INSUFFICIENT_DATA;
        }

        // Simple trend analysis: compare first half to second half
        int midpoint = numericValues.size() / 2;
        double firstHalfAvg = numericValues.subList(0, midpoint).stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double secondHalfAvg = numericValues.subList(midpoint, numericValues.size()).stream().mapToDouble(Double::doubleValue).average().orElse(0);

        double changePercent = Math.abs((secondHalfAvg - firstHalfAvg) / firstHalfAvg) * 100;

        if (changePercent < 5) {
            return LabResultComparisonDTO.TrendDirection.STABLE;
        } else if (secondHalfAvg > firstHalfAvg) {
            return LabResultComparisonDTO.TrendDirection.INCREASING;
        } else {
            return LabResultComparisonDTO.TrendDirection.DECREASING;
        }
    }

    private String determineSignificance(double percentageChange) {
        double absPercent = Math.abs(percentageChange);

        if (absPercent > 50) {
            return CRITICAL_FLAG;
        } else if (absPercent > 25) {
            return "SIGNIFICANT";
        } else if (absPercent > 10) {
            return "MINOR";
        } else {
            return "STABLE";
        }
    }

    private String generateInterpretation(double current, double previous, double absoluteChange, double percentageChange, long daysBetween, String unit) {
        // QA D226: the portal shows this sentence as is, so it is composed in the
        // request locale; numbers are pre-formatted so MessageFormat adds no grouping.
        String key = absoluteChange > 0 ? "lab.comparison.increased" : "lab.comparison.decreased";
        String unitStr = unit != null ? " " + unit : "";
        java.util.Locale locale = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        return com.example.hms.utility.MessageUtil.resolve(key,
            com.example.hms.utility.DisplayNumbers.decimal(Math.abs(absoluteChange), 2, locale), unitStr,
            com.example.hms.utility.DisplayNumbers.decimal(Math.abs(percentageChange), 1, locale), String.valueOf(daysBetween),
            com.example.hms.utility.DisplayNumbers.decimal(previous, 2, locale),
            com.example.hms.utility.DisplayNumbers.decimal(current, 2, locale));
    }

    private List<LabResultReferenceRangeDTO> extractReferenceRanges(LabOrder labOrder) {
        if (labOrder == null || labOrder.getLabTestDefinition() == null) {
            return List.of();
        }

        return labOrder.getLabTestDefinition().getReferenceRanges().stream()
            .filter(java.util.Objects::nonNull)
            .map(LabResultMapper::toReferenceRangeDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabResultResponseDTO> myCorrections() {
        UUID hospital = roleValidator.requireActiveHospitalId();
        UUID actor = authService.getCurrentUserId();
        if (hospital == null || actor == null) throw new BusinessException("lab.result.releaseScopeRequired");
        List<LabResult> visible = ClinicalLabResultView.correctionsForAuthor(
            labResultRepository.findMyCorrections(actor, hospital), actor, hospital,
            row -> mayCorrect(row, actor, hospital));
        recordPerformedHereReach(visible);
        return visible.stream().map(labResultMapper::toResponseDTO).toList();
    }

    private boolean mayCorrect(LabResult row, UUID actor, UUID hospital) {
        if (hospital == null || actor == null || !row.getLabOrder().isHandledBy(hospital)
                || row.getLabOrder().getPatient() == null) return false;
        UUID patient = row.getLabOrder().getPatient().getId();
        var decision = recordAccessPolicy.decide(actor, patient, hospital);
        return decision != null && decision.permitted() && RestrictedVisitScope.of(
            recordAccessPolicy.withheldVisits(actor, patient, hospital)).admits(row);
    }

}
