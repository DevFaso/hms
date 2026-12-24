package com.example.hms.service;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.enums.SignatureStatus;
import com.example.hms.mapper.LabResultMapper;
import com.example.hms.model.ChatMessage;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.ClinicalInboxItemDTO;
import com.example.hms.payload.dto.clinical.DoctorResultQueueItemDTO;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.DigitalSignatureRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.service.lab.ClinicalLabResultView;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.StaffRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ResultReviewServiceImpl implements ResultReviewService {

    /**
     * QA D6001 (r94): the ONE rule of a critical result still waiting on its physician. The dashboard's
     * « Résultats critiques » tile counted the rows {@code LabResultRepository.countUnacknowledgedCriticalForOrderingStaff}
     * matched (every hospital, the analyzer flag or a paging stamp, 30 days) and read 0 above a review panel listing
     * ten critical values graded from the reference ranges at the acting hospital. Both now read this queue and
     * this predicate: not yet acknowledged, and either graded CRITICAL here or paged as critical with its
     * read-back still owed ({@code readBackRequired}). The paging path (CriticalValueNotificationService) also
     * pages a range-HIGH value and an analyser CRITICAL flag that this queue grades ABNORMAL; such a result
     * still needs its physician, so it counts. The queue has no recency floor: an unacknowledged critical
     * stays counted until someone acknowledges it.
     */
    public static boolean criticalAwaitingReview(DoctorResultQueueItemDTO item) {
        return item != null && !item.isAcknowledged()
            && (item.isReadBackRequired() || AbnormalFlag.CRITICAL.name().equals(item.getAbnormalFlag()));
    }

    private static final String URGENCY_NORMAL = "NORMAL";
    /** Inbox action for an item the clinician opens and reads. */
    private static final String ACTION_REVIEW = "REVIEW";

    /** Inbox category for a pharmacy outcome on the prescriber's own order (gap G6). */
    static final String CATEGORY_PHARMACY_EVENT = "PHARMACY_EVENT";
    /** {@code Notification.type} written by PrescriberPharmacyNotificationWriter. */
    static final String PHARMACY_EVENT_NOTIFICATION_TYPE = "PHARMACY_EVENT";

    // Sonar S1192 (Pattern 5 of docs/SonarQubeInstructions.md): the
    // severity / urgency string SEVERITY_CRITICAL appears 3x in this file.
    // Naming follows the existing URGENCY_NORMAL sibling above.
    private static final String SEVERITY_CRITICAL = "CRITICAL";

    /**
     * Order states whose released results belong on a doctor's review queue.
     *
     * <p>COMPLETED alone was wrong once orders could move again: a late or
     * corrected result re-opens a COMPLETED order to RESULTED
     * ({@code LabOrderLifecycle.statusAfterNewResult}), and every result of that
     * order — including the ones released days ago — dropped out of the queue
     * until the new one was released. An order with at least one released
     * result is reviewable whatever stage it is at; the released-only filter
     * below is what decides which of its results the doctor sees.
     */
    private static final java.util.Set<LabOrderStatus> REVIEWABLE_ORDER_STATUSES =
            java.util.EnumSet.of(
                    LabOrderStatus.RESULTED,
                    LabOrderStatus.VERIFIED,
                    LabOrderStatus.COMPLETED);

    private final StaffRepository staffRepository;
    private final LabOrderRepository labOrderRepository;
    private final LabResultRepository labResultRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final ConsultationRepository consultationRepository;
    private final RefillRequestRepository refillRequestRepository;
    private final DigitalSignatureRepository digitalSignatureRepository;
    private final EncounterRepository encounterRepository;
    private final com.example.hms.repository.EncounterNoteRepository encounterNoteRepository;
    private final PrescriptionRepository prescriptionRepository;
    private final com.example.hms.repository.NotificationRepository notificationRepository;
    private final MessageSource messageSource;
    /** QA D178: grades a result exactly as the lab-results screen does. */
    private final com.example.hms.mapper.LabResultMapper labResultMapper;
    /** QA D1286: inbox items from notifications are rendered in the reader's language. */
    private final com.example.hms.service.i18n.NotificationLocalizer notificationLocalizer;

    /**
     * Resolvable message key, not a sentence, and the key this codebase already
     * throws for a staff id it will not resolve — so a refusal is
     * indistinguishable from one.
     */
    private static final String MSG_STAFF_NOT_FOUND = "staff.notfound";

    @Override
    public List<DoctorResultQueueItemDTO> getResultReviewQueue(UUID userId, UUID hospitalId) {
        log.info("Building result review queue for user: {}", userId);

        // Any record of theirs names the person; the read itself is kept to hospitalId. Someone whose record moved away
        // still answers for the results of what they ordered here (review of #1788).
        Optional<Staff> staffOpt = com.example.hms.service.support.StaffRecords.acting(staffRepository, userId);
        if (staffOpt.isEmpty()) {
            return Collections.emptyList();
        }
        Staff staff = staffOpt.get();
        UUID staffId = staff.getId();
        // The queue is built for the physician making the request.
        Locale locale = LocaleContextHolder.getLocale();

        // The queue is one clinician's order history, and it was read with no
        // hospital scope at all: findByOrderingStaff_Id returns every hospital's
        // orders for this staff id, and with them every patient name, id and
        // released value on them.
        //
        // That it leaks is not obvious, so it is worth writing down. A person
        // has one staff row per hospital (V743), but had one in all before
        // that, and a row can move: orders of several hospitals can hang on
        // one row, including a hospital whose assignment has since been
        // revoked, because the staff row outlives the assignment. The other
        // way round, orders placed here can hang on a row that has moved
        // away, so the finder reads the person's orders, under any row.
        //
        // Scoped to the acting hospital instead. Scope is a property of the
        // CALLER: deriving it from staff.getHospital() would pin the queue to
        // the clinician's home hospital whatever they are acting as, which is
        // neither what they asked for nor something any disclosure could be
        // accounted against.
        if (hospitalId == null) {
            // The scope MeController resolved for the whole request, not a
            // second resolution taken here. RoleValidator.requireActiveHospitalId
            // would have been the obvious call. It is not wrong in the common
            // case — for a non-super-admin, MeController's pinnedHospitalId()
            // returns ctx.activeHospitalId and requireActiveHospitalId's step 2
            // returns the same field, so whenever that field is set the two
            // agree exactly. They diverge only where it is NOT set, and in two
            // ways that both matter:
            //
            //  - a clinician with more than one active assignment and nothing
            //    pinned: MeController falls back to the FIRST active assignment
            //    and answers, while requireActiveHospitalId's fallback demands
            //    exactly one and otherwise throws BusinessException — a 400 on
            //    a results worklist where every sibling /me endpoint still
            //    answers;
            //  - a super-admin with no X-Hospital-Id who nonetheless holds an
            //    assignment: MeController resolves that assignment's hospital,
            //    requireActiveHospitalId returns null. Taking the parameter is
            //    what keeps this queue and the patient snapshot on the same page
            //    answering for the same principal instead of one serving and the
            //    other refusing.
            //
            // So: one resolution per request, in the controller, because a
            // second one can only ever agree or be worse.
            //
            // Null therefore means what it means everywhere else in this
            // controller, and it is narrower than "a super-admin in global view":
            // MeController's step 2 falls back to the caller's NEWEST active
            // assignment and does so for a super-admin as well, so a platform
            // admin who also holds a clinical assignment is silently scoped to it
            // and never arrives here. What arrives is a caller with a staff row
            // for whom NEITHER an X-Hospital-Id nor any active assignment
            // resolves: a super-admin with no assignment at all, or an ordinary
            // clinician whose scope failed — a JWT outliving the assignment it was
            // minted from, an assignment with no hospital, a principal the
            // username lookup misses. RoleExpansion is what lets a super-admin
            // past the @PreAuthorize on GET /me/results/review-queue in the first
            // place.
            //
            // Refused rather than served unscoped, the same line #739 (open at
            // the time of writing, not merged) draws on getLabOrdersByStaffId,
            // which is this same read by another name: a
            // queue filtered to one person is that person's record, not a
            // worklist, and there is no acting hospital for a RECORD_SHARE row
            // to name. A caller who wants this queue picks a hospital first.
            //
            // After the staff lookup on purpose: that lookup is on the CALLER's
            // own user id and discloses nothing, and leaving it first keeps the
            // ordinary case — a super-admin with no staff row, who has no
            // clinical queue at all — answering [] exactly as before, so only
            // the leaking shape changes.
            //
            // And a refusal rather than an empty list, although the line above
            // returns []. Those are different answers to different questions: no
            // staff row means this caller has placed no orders, which [] states
            // truthfully, whereas an unresolved scope means we cannot decide
            // WHICH of their orders to show. dashboard.service.ts settled that
            // for this exact endpoint when it deleted its catchError — "a 403 or
            // an outage rendered as an empty queue is indistinguishable from
            // nothing to review, which is exactly how a released result reaches
            // nobody". An error a caller clears by picking a hospital beats a
            // queue that silently claims there is nothing to review.
            log.warn("Result review queue refused: no hospital scope resolved for staff {}", staffId);
            throw new com.example.hms.exception.ResourceNotFoundException(MSG_STAFF_NOT_FOUND, staffId);
        }

        // Lab orders this physician placed AT THE HOSPITAL THEY ARE ACTING AT,
        // whose results are available. Their results are read in ONE query
        // (queueRows), not one per order.
        List<DoctorResultQueueItemDTO> queue = queueRows(
                labOrderRepository.findByOrderingStaff_IdAndHospital_Id(staffId, hospitalId), locale);

        // Sort: CRITICAL → ABNORMAL → NORMAL, then by date desc
        queue.sort(Comparator
                .comparingInt((DoctorResultQueueItemDTO r) -> abnormalityRank(r.getAbnormalFlag())).reversed()
                .thenComparing(r -> r.getResultedAt() != null ? r.getResultedAt() : LocalDateTime.MIN, Comparator.reverseOrder()));

        return queue;
    }

    /**
     * QA D6001 (r94): the critical tile's count, by {@link #criticalAwaitingReview} over the rows the review queue
     * would show for the same orders. Only the orders that still hold an unacknowledged result are read (one query
     * for their ids, one for their orders, one for their results), so the tile does not rebuild the physician's
     * whole history on every dashboard load. A row the predicate counts is unacknowledged by definition, so no
     * counted row lives on another order.
     */
    @Override
    public long countCriticalAwaitingReview(UUID userId, UUID hospitalId) {
        if (hospitalId == null) {
            return 0;
        }
        // Any record of theirs names the person; the read itself is kept to hospitalId. Someone whose record moved away
        Optional<Staff> staffOpt = com.example.hms.service.support.StaffRecords.acting(staffRepository, userId);
        if (staffOpt.isEmpty()) {
            return 0;
        }
        List<UUID> orderIds = labResultRepository.findOrderIdsAwaitingAcknowledgement(
                staffOpt.get().getId(), hospitalId, REVIEWABLE_ORDER_STATUSES);
        if (orderIds.isEmpty()) {
            return 0;
        }
        return queueRows(labOrderRepository.findAllById(orderIds), LocaleContextHolder.getLocale()).stream()
                .filter(ResultReviewServiceImpl::criticalAwaitingReview)
                .count();
    }

    /**
     * The review queue's rows for {@code orders}: the reviewable orders with a patient, each with its released,
     * current results (QA D741). The results of every order are read in one query and judged per order.
     */
    private List<DoctorResultQueueItemDTO> queueRows(List<LabOrder> orders, Locale locale) {
        List<LabOrder> reviewable = orders.stream()
                .filter(order -> REVIEWABLE_ORDER_STATUSES.contains(order.getStatus()))
                .filter(order -> order.getPatient() != null)
                .toList();
        List<DoctorResultQueueItemDTO> rows = new ArrayList<>();
        if (reviewable.isEmpty()) {
            return rows;
        }
        java.util.Map<UUID, List<LabResult>> byOrder = new java.util.HashMap<>();
        for (Object[] pair : labResultRepository.findWithOrderIdByLabOrderIds(
                reviewable.stream().map(LabOrder::getId).toList())) {
            byOrder.computeIfAbsent((UUID) pair[0], id -> new ArrayList<>()).add((LabResult) pair[1]);
        }
        // Only what the laboratory has released is the doctor's to review: a result entered on an order that had
        // already completed is not on the chart yet. QA D741: nor is a released value its correction replaced, or
        // a legacy duplicate of the order's current result.
        for (LabOrder order : reviewable) {
            ClinicalLabResultView.releasedAndCurrent(byOrder.getOrDefault(order.getId(), List.of()))
                    .forEach(result -> rows.add(toQueueItem(order, result, locale)));
        }
        return rows;
    }

    @Override
    public List<ClinicalInboxItemDTO> getInboxItems(UUID userId) {
        log.info("Building clinical inbox items for user: {}", userId);

        Optional<com.example.hms.service.support.StaffRecords.Work> workOpt = com.example.hms.service.support.StaffRecords.work(staffRepository, userId);
        if (workOpt.isEmpty()) {
            return Collections.emptyList();
        }
        UUID staffId = workOpt.get().staffId();
        UUID workHospitalId = workOpt.get().hospitalId();
        // Their record here: null when it moved to another hospital. The co-signature queue is the hospital's, not theirs.
        Staff staffHere = com.example.hms.service.support.StaffRecords.here(staffRepository, userId).orElse(null);
        List<ClinicalInboxItemDTO> items = new ArrayList<>();
        // The inbox is rendered for the clinician making the request, so
        // every label below follows the request locale.
        Locale locale = LocaleContextHolder.getLocale();

        // 1. Unread messages — count only (no list query available)
        try {
            long unreadCount = chatMessageRepository.countByRecipient_IdAndReadFalse(userId);
            if (unreadCount > 0) {
                items.add(ClinicalInboxItemDTO.builder()
                        .id(UUID.randomUUID())
                        .category("MESSAGE")
                        .source(text("inbox.source.chat", locale))
                        .subject(text("inbox.messages.unread", locale, unreadCount))
                        .urgency(URGENCY_NORMAL)
                        .timestamp(LocalDateTime.now())
                        .actionType("REPLY")
                        .build());
            }
        } catch (Exception e) {
            log.debug("Chat message inbox query error: {}", e.getMessage());
        }

        // 2. Pending consult requests (where this doctor is consultant)
        try {
            consultationRepository.findByConsultant_IdAndStatusOrderByRequestedAtDesc(staffId, workHospitalId, ConsultationStatus.REQUESTED)
                    .forEach(consult -> {
                        items.add(ClinicalInboxItemDTO.builder()
                                .id(consult.getId())
                                .category("CONSULT_REQUEST")
                                .source(consult.getRequestingProvider() != null
                                        ? consult.getRequestingProvider().getFullName()
                                        : text("inbox.source.unknown", locale))
                                .patientName(consult.getPatient() != null ? consult.getPatient().getFullName() : null)
                                .patientId(consult.getPatient() != null ? consult.getPatient().getId() : null)
                                .subject(consult.getReasonForConsult() != null
                                        ? truncate(consult.getReasonForConsult(), 80)
                                        : text("inbox.consult.defaultSubject", locale))
                                .urgency(consult.getUrgency() != null ? mapConsultUrgency(consult.getUrgency().name()) : URGENCY_NORMAL)
                                .timestamp(consult.getRequestedAt())
                                .actionType("ACCEPT")
                                .build());
                    });
        } catch (Exception e) {
            log.debug("Consultation inbox query error: {}", e.getMessage());
        }

        // 3. Documents to sign — one inbox item per pending signature with document-type label
        try {
            digitalSignatureRepository.findBySignedBy_IdAndStatusOrderBySignatureDateTimeDesc(staffId, workHospitalId, SignatureStatus.PENDING)
                    .forEach(sig -> {
                        String docLabel = formatSignatureType(sig.getReportType(), locale);
                        items.add(ClinicalInboxItemDTO.builder()
                                .id(sig.getId())
                                .category("DOCUMENT_TO_SIGN")
                                .source(text("inbox.source.system", locale))
                                .subject(text("inbox.signature.awaiting", locale, docLabel))
                                .urgency(URGENCY_NORMAL)
                                .timestamp(sig.getCreatedAt())
                                .actionType("SIGN")
                                .build());
                    });
        } catch (Exception e) {
            log.debug("Signature inbox query error: {}", e.getMessage());
        }

        // 3b. Encounter notes awaiting an attending co-signature (P3 #20).
        // Role-based queue: no staff-to-staff supervision relation exists, so
        // every clinician at the hospital sees the pending notes, minus their
        // own (self-cosign is refused by the ceremony anyway).
        try {
            UUID hospitalId = staffHere != null && staffHere.getHospital() != null ? staffHere.getHospital().getId() : null;
            if (hospitalId != null) {
                encounterNoteRepository
                        .findByHospital_IdAndRequiresCosignTrueAndCosignedAtIsNullAndSignedAtIsNotNullOrderBySignedAtAsc(hospitalId)
                        .stream()
                        .filter(note -> note.getAuthor() == null || !userId.equals(note.getAuthor().getId()))
                        .forEach(note -> items.add(ClinicalInboxItemDTO.builder()
                                .id(note.getId())
                                .category("DOCUMENT_TO_SIGN")
                                .source(note.getAuthorName() != null
                                        ? note.getAuthorName()
                                        : text("inbox.source.encounterNote", locale))
                                .patientName(note.getPatient() != null
                                        ? note.getPatient().getFullName()
                                        : null)
                                .patientId(note.getPatient() != null ? note.getPatient().getId() : null)
                                .subject(text("inbox.note.awaitingCosign", locale))
                                .urgency(URGENCY_NORMAL)
                                .timestamp(note.getSignedAt())
                                .actionType("SIGN")
                                .build()));
            }
        } catch (Exception e) {
            log.debug("Note co-sign inbox query error: {}", e.getMessage());
        }

        // 4. Active encounters as tasks
        encounterRepository.findByStaff_IdAndStatus(staffId, workHospitalId, EncounterStatus.IN_PROGRESS).forEach(enc -> {
            items.add(ClinicalInboxItemDTO.builder()
                    .id(enc.getId())
                    .category("TASK")
                    .source(text("inbox.source.encounter", locale))
                    .patientName(enc.getPatient() != null ? enc.getPatient().getFullName() : null)
                    .patientId(enc.getPatient() != null ? enc.getPatient().getId() : null)
                    .subject(text("inbox.encounter.active", locale))
                    .urgency(URGENCY_NORMAL)
                    .timestamp(enc.getEncounterDate())
                    .actionType("OPEN_CHART")
                    .build());
        });

        // 5. Pharmacy clarification requests — prescriptions awaiting physician response
        try {
            long clarificationCount = prescriptionRepository.countByStaff_IdAndStatus(staffId, workHospitalId, PrescriptionStatus.PENDING_CLARIFICATION);
            if (clarificationCount > 0) {
                items.add(ClinicalInboxItemDTO.builder()
                        .id(UUID.randomUUID())
                        .category("PHARMACY_CLARIFICATION")
                        .source(text("inbox.source.pharmacy", locale))
                        .subject(text("inbox.pharmacy.clarification", locale, clarificationCount))
                        .urgency("HIGH")
                        .timestamp(LocalDateTime.now())
                        .actionType(ACTION_REVIEW)
                        .build());
            }
        } catch (Exception e) {
            log.debug("Pharmacy clarification inbox query error: {}", e.getMessage());
        }

        // 5b. Pharmacy outcomes on this prescriber's orders (gap G6): the
        //     unread PHARMACY_EVENT notifications, one item each, so a fill,
        //     a back order or a partner's refusal reaches the inbox and not
        //     only the bell. The portal groups on the category, so this is
        //     a new category rather than a second PHARMACY_CLARIFICATION
        //     count; the portal lists it in its category order.
        try {
            String username = com.example.hms.service.support.StaffRecords.acting(staffRepository, userId)
                    .map(Staff::getUser).map(com.example.hms.model.User::getUsername).orElse(null);
            if (username != null) {
                notificationRepository
                        .findByRecipientUsernameAndTypeAndReadFalseOrderByCreatedAtDesc(
                                username, PHARMACY_EVENT_NOTIFICATION_TYPE)
                        .stream()
                        // QA D1286: rendered from its key in the reader's language,
                        // not the staff-language copy stored with the row.
                        .map(row -> notificationLocalizer.localized(row, locale))
                        .forEach(n -> items.add(ClinicalInboxItemDTO.builder()
                                .id(n.getId())
                                .category(CATEGORY_PHARMACY_EVENT)
                                .source(text("inbox.source.pharmacy", locale))
                                .subject(n.getMessage() != null ? truncate(n.getMessage(), 160) : null)
                                .urgency(URGENCY_NORMAL)
                                .timestamp(n.getCreatedAt())
                                .actionType(ACTION_REVIEW)
                                .build()));
            }
        } catch (Exception e) {
            log.debug("Pharmacy event inbox query error: {}", e.getMessage());
        }

        // 6. Patient-initiated medication refill requests awaiting this prescriber's decision.
        //    PAUSED requests are deliberately excluded — the prescriber has already
        //    triaged those, so re-listing them would make the inbox un-clearable.
        try {
            refillRequestRepository
                    .findByPrescription_Staff_IdAndStatusOrderByCreatedAtDesc(staffId, workHospitalId, RefillStatus.REQUESTED)
                    .forEach(refill -> {
                        String medication = refill.getPrescription() != null
                                && refill.getPrescription().getMedicationName() != null
                                ? refill.getPrescription().getMedicationName()
                                : text("inbox.refill.medicationFallback", locale);
                        Patient patient = refill.getPatient();
                        items.add(ClinicalInboxItemDTO.builder()
                                .id(refill.getId())
                                .category("REFILL_REQUEST")
                                .source(text("inbox.source.patientPortal", locale))
                                .patientName(patient != null
                                        ? patient.getFullName() : null)
                                .patientId(patient != null ? patient.getId() : null)
                                .subject(text("inbox.refill.requested", locale, truncate(medication, 80)))
                                .urgency(URGENCY_NORMAL)
                                .timestamp(refill.getCreatedAt())
                                .actionType(ACTION_REVIEW)
                                .build());
                    });
        } catch (Exception e) {
            log.debug("Refill request inbox query error: {}", e.getMessage());
        }

        // Sort by urgency desc then timestamp desc
        items.sort(Comparator
                .comparingInt((ClinicalInboxItemDTO i) -> inboxUrgencyRank(i.getUrgency())).reversed()
                .thenComparing(i -> i.getTimestamp() != null ? i.getTimestamp() : LocalDateTime.MIN, Comparator.reverseOrder()));

        return items;
    }

    private String text(String key, Locale locale, Object... args) {
        return messageSource.getMessage(key, args, locale);
    }

    private DoctorResultQueueItemDTO toQueueItem(LabOrder order, LabResult result, Locale locale) {
        String testName = order.getLabTestDefinition() != null
                ? order.getLabTestDefinition().getName()
                // QA D648: the same "deleted test" label as every other lab screen.
                : text(com.example.hms.mapper.LabOrderMapper.DELETED_TEST_LABEL, locale);
        // The queue exposes the three-value family: the portal buckets on
        // the exact strings NORMAL/ABNORMAL/CRITICAL, direction lives on the row.
        //
        // QA D178: graded from the reference range first, as the lab-results
        // screen grades it, so the two screens agree. The row's stored flag
        // (an analyzer's) is the fallback when no range applies. A row with
        // neither used to read ABNORMAL, so a normal glucose and an ungraded
        // count both showed "Anormal" here and NORMAL / NON EVALUE there.
        String rangeFlag = labResultMapper != null ? labResultMapper.severityFlagOf(result) : null;
        if (rangeFlag == null) {
            rangeFlag = LabResultMapper.FLAG_UNSPECIFIED;
        }
        String abnormalFlag;
        com.example.hms.enums.AbnormalDirection direction;
        switch (rangeFlag) {
            case LabResultMapper.FLAG_CRITICAL -> {
                abnormalFlag = AbnormalFlag.CRITICAL.name();
                direction = null;
            }
            case "LOW", "HIGH" -> {
                abnormalFlag = AbnormalFlag.ABNORMAL.name();
                direction = com.example.hms.enums.AbnormalDirection.valueOf(rangeFlag);
            }
            case LabResultMapper.FLAG_ABNORMAL -> {
                // QA D286: a qualitative answer that reads positive.
                abnormalFlag = AbnormalFlag.ABNORMAL.name();
                direction = null;
            }
            case URGENCY_NORMAL -> {
                abnormalFlag = AbnormalFlag.NORMAL.name();
                direction = null;
            }
            default -> {
                // QA D1394: an analyser's NORMAL does not grade a value the hospital's ranges could not.
                boolean ungraded = labResultMapper != null && labResultMapper.isUngraded(result);
                abnormalFlag = result.getAbnormalFlag() != null && !ungraded
                        ? result.getAbnormalFlag().severity().name() : LabResultMapper.FLAG_UNSPECIFIED;
                direction = result.getAbnormalFlag() != null && !ungraded ? result.getAbnormalFlag().direction() : null;
            }
        }
        return DoctorResultQueueItemDTO.builder()
                .id(result.getId())
                .abnormalDirection(direction)
                .patientName(order.getPatient().getFullName())
                .patientId(order.getPatient().getId())
                .testName(testName)
                .resultValue(result.getResultValue())
                .resultUnit(com.example.hms.mapper.LabResultMapper.unitOf(result))
                .abnormalFlag(abnormalFlag)
                .resultedAt(result.getResultDate())
                .orderingContext(order.getClinicalIndication())
                .corrected(com.example.hms.service.lab.LabResultCorrections.isCorrection(result))
                // QA D2263: what the in-basket needs to act on the row and to say where it stands.
                .labOrderId(order.getId())
                .acknowledged(result.isAcknowledged())
                .readBackRequired(result.getCriticalNotifiedAt() != null && result.getCriticalReadBackAt() == null)
                .readBackAt(result.getCriticalReadBackAt())
                .build();
    }

    private int abnormalityRank(String flag) {
        if (flag == null) return 0;
        return switch (flag.toUpperCase()) {
            case SEVERITY_CRITICAL -> 4;
            case "ABNORMAL" -> 3;
            case URGENCY_NORMAL -> 1;
            // QA D178: ungraded sits above NORMAL, as the portal's buckets draw it.
            default -> 2;
        };
    }

    private int inboxUrgencyRank(String urgency) {
        if (urgency == null) return 0;
        return switch (urgency.toUpperCase()) {
            case SEVERITY_CRITICAL -> 4;
            case "HIGH" -> 3;
            case URGENCY_NORMAL -> 2;
            case "LOW" -> 1;
            default -> 0;
        };
    }

    private String mapConsultUrgency(String consultUrgency) {
        return switch (consultUrgency) {
            case "STAT", "EMERGENCY" -> SEVERITY_CRITICAL;
            case "URGENT" -> "HIGH";
            default -> URGENCY_NORMAL;
        };
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }

    /**
     * Label for a document type. Types without a {@code signature.type.*}
     * entry fall back to the enum name, as before.
     */
    private String formatSignatureType(com.example.hms.enums.SignatureType type, Locale locale) {
        if (type == null) {
            return text("signature.type.document", locale);
        }
        return messageSource.getMessage(
                "signature.type." + type.name(), null, type.name().replace('_', ' '), locale);
    }
}
