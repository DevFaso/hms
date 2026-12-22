package com.example.hms.service.integration.impl;

import com.example.hms.enums.AbnormalFlag;
import com.example.hms.enums.ActorType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabSpecimen;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.repository.LabSpecimenRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.integration.MllpInboundLabService;
import com.example.hms.service.integration.MllpInboundOutcome;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import com.example.hms.service.integration.message.MllpRecordingContext;
import com.example.hms.utility.Hl7FieldBounds;
import com.example.hms.utility.Hl7SenderText;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedObservation;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class MllpInboundLabServiceImpl implements MllpInboundLabService {

    /** Same display the manual path writes, so a released-by column reads the same either way. */
    static final String AUTO_RELEASE_DISPLAY = "Autoverification";

    private final LabSpecimenRepository specimenRepository;
    private final LabResultRepository labResultRepository;
    private final com.example.hms.repository.LabOrderRepository labOrderRepository;
    private final IntegrationMessageRecorder messageRecorder;
    private final AuditEventLogService auditEventLogService;
    // Last so existing positional constructor calls in tests only append.
    private final com.example.hms.service.CriticalValueNotificationService criticalValueNotificationService;
    /** The one unit-matching rule, so a result in no configured unit is never auto-released. */
    private final com.example.hms.mapper.LabResultMapper labResultMapper;
    /** r63 D2304: an analyzer's explicit normal is not auto-released while QC is rejected. */
    private final com.example.hms.service.LabQcReleaseGate qcReleaseGate;

    /**
     * QA D938: an observation auto-released here tells the patient, as a
     * release from the worklist does. Setter-injected (optional), so the
     * positional constructor calls in the tests stay as they are.
     */
    private com.example.hms.service.lab.LabResultReleaseNotifier releaseNotifier;

    /**
     * Review of #975: the patient notice alone left the ordering clinician's
     * in-basket empty for an analyzer-released result (D178), while a worklist
     * release filed it. The service's announce is the one choke point; when it
     * is wired (it is not in the positional-constructor unit tests) it does
     * everything, the notifier field above being its fallback.
     */
    private com.example.hms.service.LabResultService labResultService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReleaseNotifier(com.example.hms.service.lab.LabResultReleaseNotifier releaseNotifier) {
        this.releaseNotifier = releaseNotifier;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLabResultService(com.example.hms.service.LabResultService labResultService) {
        this.labResultService = labResultService;
    }

    /**
     * B14 — the switch PR #716 introduces for manual entry
     * ({@code hms.lab.auto-verification.enabled}, declared once in its
     * application.properties; read here by the same key so the merge is
     * a no-op): when on, an observation the analyzer explicitly flagged
     * normal is released at once; when off (the default) it waits on
     * the lab worklist
     * ({@code LabResultRepository.findPendingReleaseHandledBy})
     * like every other unreleased row. Field-injected so the positional
     * constructor the tests use stays as it is.
     */
    @Value("${hms.lab.auto-verification.enabled:false}")
    private boolean autoReleaseEnabled;

    @Override
    @Transactional
    public MllpInboundOutcome processOruR01(List<ParsedObservation> observations,
                                            Hospital receivingHospital,
                                            String sendingApplication,
                                            String sendingFacility,
                                            String messageControlId,
                                            String rawMessageBody) {
        UUID hospitalId = receivingHospital != null ? receivingHospital.getId() : null;
        UUID organizationId = (receivingHospital != null && receivingHospital.getOrganization() != null)
            ? receivingHospital.getOrganization().getId() : null;
        String integrationId = buildIntegrationId(sendingApplication, sendingFacility);

        if (observations == null || observations.isEmpty()) {
            log.warn("MLLP ORU^R01 rejected — no OBX segments (sender={}/{} hospital={})",
                sendingApplication, sendingFacility, hospitalId);
            recordInboundMessage(integrationId, organizationId, rawMessageBody,
                IntegrationMessageStatus.FAILED, "no OBX segments");
            return MllpInboundOutcome.REJECTED_INVALID;
        }
        // All-or-nothing: one malformed OBX rejects the whole message so
        // the analyzer resends a corrected one — a partial persist would
        // poison the replay check (any surviving row for the triple
        // reads as "message already landed").
        String malformed = firstMalformedObservation(observations);
        if (malformed != null) {
            log.warn("MLLP ORU^R01 rejected — {} (sender={}/{} hospital={})",
                malformed, sendingApplication, sendingFacility, hospitalId);
            recordInboundMessage(integrationId, organizationId, rawMessageBody,
                IntegrationMessageStatus.FAILED, malformed);
            return MllpInboundOutcome.REJECTED_INVALID;
        }
        if (receivingHospital == null || hospitalId == null) {
            log.warn("MLLP ORU^R01 rejected — no resolved hospital (sender={}/{})",
                sendingApplication, sendingFacility);
            recordInboundMessage(integrationId, organizationId, rawMessageBody,
                IntegrationMessageStatus.FAILED, "no resolved hospital");
            return MllpInboundOutcome.REJECTED_INVALID;
        }

        // Idempotency: identical (sendingApp, sendingFacility, MSH-10)
        // means the analyzer retransmitted (lost ACK, TCP timeout,
        // restart). Scope by sender — HL7 v2 only guarantees MSH-10
        // uniqueness within a sending system, so two different
        // analyzers can legitimately emit the same control id and we
        // must NOT collapse those. Because the message persists
        // atomically, ANY row for the triple implies the whole message
        // landed — replaying is safe. The composite partial unique
        // index (V98, widened by V131 with the OBX set id) enforces
        // the same invariant at the DB layer.
        //
        // The key is MSH-10 exactly as bounded (spaces aside), not trim()med:
        // trim() made ABC and ABC+BEL one key, so the second was acknowledged
        // as a replay and never stored. The sender pair is upper-cased the
        // way the allowlist matches it: one sender is one key in any casing.
        // See MllpRecordingContext.messageControlIdKey / senderKey.
        String controlId = MllpRecordingContext.messageControlIdKey(messageControlId);
        String senderApp = MllpRecordingContext.senderKey(sendingApplication);
        String senderFac = MllpRecordingContext.senderKey(sendingFacility);
        // MSH-10 as every log line below shows it: quoted and escaped, so a
        // sender cannot forge or break a log line with it.
        String loggedControlId = MllpRecordingContext.quotedControlId(controlId);
        if (controlId != null && senderApp != null && senderFac != null) {
            List<LabResult> existing = labResultRepository
                .findAllBySourceSendingApplicationAndSourceSendingFacilityAndSourceMessageControlId(
                    senderApp, senderFac, controlId);
            if (!existing.isEmpty()) {
                if (existing.stream().anyMatch(row -> row.getLabOrder() == null
                        || !row.getLabOrder().isHandledBy(hospitalId))) {
                    recordInboundMessage(integrationId, organizationId, null,
                        IntegrationMessageStatus.FAILED, "cross-tenant rejection");
                    return MllpInboundOutcome.REJECTED_NOT_FOUND;
                }
                recordAccepted(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.REPLAYED, existing);
                return MllpInboundOutcome.ACCEPTED;
            }
        }

        // Resolve each distinct placer once; every one must resolve to a
        // hospital-scoped order in the receiving hospital or the whole
        // message is rejected.
        Map<String, LabOrder> ordersByPlacer = new LinkedHashMap<>();
        Map<String, java.util.UUID> specimenIdByPlacer = new java.util.HashMap<>();
        for (ParsedObservation observation : observations) {
            String placer = observation.placerOrderNumber().trim();
            if (ordersByPlacer.containsKey(placer)) {
                continue;
            }
            Optional<LabSpecimen> specimen = specimenRepository.findByAccessionNumber(placer);
            // OBR-2 is the sender's text: quoted wherever it is shown, so it
            // cannot end its slot in the reason an operator reads as ours.
            String quotedPlacer = Hl7SenderText.quote(placer);
            if (specimen.isEmpty()) {
                log.warn("MLLP ORU^R01 placer={} unknown — sender={}/{} hospital={}",
                    quotedPlacer, sendingApplication, sendingFacility, hospitalId);
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "accession " + quotedPlacer + " not found");
                return MllpInboundOutcome.REJECTED_NOT_FOUND;
            }
            LabOrder order = specimen.get().getLabOrder();
            if (order == null || order.getHospital() == null || order.getHospital().getId() == null) {
                log.warn("MLLP ORU^R01 placer={} maps to a specimen without a hospital-scoped order",
                    quotedPlacer);
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "specimen without hospital-scoped order");
                return MllpInboundOutcome.REJECTED_INVALID;
            }
            if (!order.isHandledBy(hospitalId)) {
                // B13 — cross-tenant: the analyzer's allowlisted hospital
                // does not own this order. Internally (log + integration
                // message row) this is kept apart from "unknown accession"
                // so an operator can spot a misconfigured sender, but the
                // outcome — and so the ACK the sender reads — is the SAME
                // as for an unknown placer. Answering AR here and AE there
                // let any allowlisted sender probe whether an accession
                // number exists in another hospital.
                //
                // B1: "own" means the ordering hospital OR the laboratory the
                // order was routed to — the performing lab's analyser is a
                // legitimate sender, and comparing on the ordering hospital
                // alone meant an outsourced order could never be resulted.
                log.warn("MLLP ORU^R01 cross-tenant: order hospital={} but sender hospital={} (sender={}/{}, placer={})",
                    order.getHospital().getId(), hospitalId,
                    sendingApplication, sendingFacility, quotedPlacer);
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "cross-tenant rejection");
                return MllpInboundOutcome.REJECTED_NOT_FOUND;
            }
            if (order.getStatus() == com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR) {
                // QA D820: a voided order takes no result. Its own hospital's
                // sender is told so (AE), as for any invalid order.
                log.warn("MLLP ORU^R01 placer={} maps to an order voided as entered in error", quotedPlacer);
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "order entered in error");
                return MllpInboundOutcome.REJECTED_INVALID;
            }
            if (specimen.get().getStatus() == com.example.hms.enums.LabSpecimenStatus.REJECTED) {
                // QA D962 (review of #975): the lab refused this tube and the
                // order went back to collection; the analyser that still ran it
                // is told so (AE) instead of resulting - and releasing to the
                // patient - a value from a sample nobody accepted.
                log.warn("MLLP ORU^R01 placer={} maps to a rejected specimen", quotedPlacer);
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "specimen rejected");
                return MllpInboundOutcome.REJECTED_INVALID;
            }
            ordersByPlacer.put(placer, order);
            specimenIdByPlacer.put(placer, specimen.get().getId());
        }
        // Review of #975: the rejection above was judged on the specimen as
        // loaded; a rejection that committed since is seen here, under the
        // order lock every specimen writer takes, before any result is saved.
        // Locked in order-id order, so two messages naming the same orders in
        // a different order cannot deadlock each other.
        List<Map.Entry<String, LabOrder>> byOrderId = new ArrayList<>(ordersByPlacer.entrySet());
        byOrderId.sort(Map.Entry.comparingByValue(java.util.Comparator.comparing(LabOrder::getId)));
        for (Map.Entry<String, LabOrder> entry : byOrderId) {
            labOrderRepository.findWithLockById(entry.getValue().getId());
            if (specimenRepository.findStatusById(specimenIdByPlacer.get(entry.getKey()))
                    == com.example.hms.enums.LabSpecimenStatus.REJECTED) {
                log.warn("MLLP ORU^R01 placer={} maps to a specimen rejected while the message was read",
                    Hl7SenderText.quote(entry.getKey()));
                recordInboundMessage(integrationId, organizationId, rawMessageBody,
                    IntegrationMessageStatus.FAILED, "specimen rejected");
                return MllpInboundOutcome.REJECTED_INVALID;
            }
        }

        List<String> setIds = normalizedSetIds(observations);
        List<LabResult> saved = new ArrayList<>(observations.size());
        for (int i = 0; i < observations.size(); i++) {
            ParsedObservation observation = observations.get(i);
            LabOrder order = ordersByPlacer.get(observation.placerOrderNumber().trim());
            LabResult result = LabResult.builder()
                .labOrder(order)
                .assignment(null)
                .actorType(ActorType.SYSTEM)
                .actorLabel(buildActorLabel(sendingApplication, sendingFacility))
                .resultValue(observation.resultValue().trim())
                .resultUnit(trimToNull(observation.resultUnit(), 50))
                .resultDate(observedAt(observation, order))
                .abnormalFlag(toAbnormalFlag(observation.abnormalFlag()))
                .sourceSendingApplication(senderApp)
                .sourceSendingFacility(senderFac)
                .sourceMessageControlId(controlId)
                .sourceObservationSetId(setIds.get(i))
                // OBX-11 verbatim: what the analyzer says this result IS.
                // The read paths hide a preliminary behind its final, and
                // that decision belongs to the sender, not to a guess.
                .observationResultStatus(trimToNull(observation.resultStatus(), 16))
                .testCode(trimToNull(observation.testCode(), 255))
                .referenceRange(trimToNull(observation.referenceRange(), 255))
                .build();
            boolean finalOrCorrected = isFinalOrCorrected(observation.resultStatus());
            autoReleaseIfExplicitlyNormal(result, observation.abnormalFlag(), finalOrCorrected);
            saved.add(labResultRepository.save(result));
            if (finalOrCorrected) {
                advanceToResulted(order);
            }
        }
        log.info("MLLP ORU^R01 persisted {} observation(s) — orders={} sender={}/{} hospital={} msgCtrlId={}",
            saved.size(), ordersByPlacer.keySet(),
            sendingApplication, sendingFacility, hospitalId, loggedControlId);
        recordAccepted(integrationId, organizationId, rawMessageBody, IntegrationMessageStatus.RECEIVED,
            saved);
        for (LabResult savedResult : saved) {
            emitAudit(savedResult, hospitalId, integrationId, controlId);
            if (savedResult.isReleased()) {
                emitAutoReleaseAudit(savedResult, hospitalId, integrationId, controlId);
            }
            // P0 #5 — analyzer-reported criticals (HL7 abnormal flag) notify
            // the ordering provider. Per row: a critical hemoglobin on OBX-2
            // of a CBC must fire even though OBX-1 was normal.
            //
            // This DOES roll the ingest back if it fails, and the comment
            // that used to promise otherwise was wrong twice over. The alert
            // row and the criticalNotifiedAt stamp are written in this
            // transaction, so a failure writing them marks it rollback-only
            // whatever anyone catches — a catch here would restore the
            // promise's wording without restoring its truth. And rolling back
            // is the right answer for this transport: nothing is left half
            // recorded, the analyzer gets an AR and retransmits, and the
            // replay guard recognises the retransmission rather than
            // doubling the batch.
            criticalValueNotificationService.notifyIfCritical(savedResult);
            if (savedResult.isReleased()) {
                if (labResultService != null) {
                    labResultService.announceReleasedResult(savedResult);
                } else if (releaseNotifier != null) {
                    releaseNotifier.patientResultReleased(savedResult);
                }
            }
        }
        return MllpInboundOutcome.ACCEPTED;
    }

    /**
     * Why this message cannot be stored as sent - the first observation missing
     * its OBR-2 or its value, or carrying one wider than where it goes - as a
     * dead-letter reason naming the field and the limit, never the value; or
     * null when every observation is well formed. Decided on the message alone,
     * before anything is looked up, so it reveals nothing about any tenant.
     *
     * <p>OBR-2 is matched, trimmed, against {@code lab_specimens.accession_number},
     * so one wider than that column can never match and is refused here -
     * before the placer reaches the log lines and reason strings - rather than
     * cut short, which could match someone else's specimen. Checked here and
     * not in {@code Hl7v2MessageBuilder.parseOruR01} because that parser also
     * serves the HTTP ingest and the instrument preview, where OBR-2 is not an
     * accession and any width works.
     *
     * <p>OBX-5 is held to {@code lab_results.result_value} as it is written,
     * trimmed. Refused, not truncated: a cut result is a different result.
     * Unbounded, an over-width value failed at flush as a server error with no
     * dead letter and - the RECEIVED row being written in its own transaction
     * first - a RECEIVED row for a message that was then rolled back.
     */
    private static String firstMalformedObservation(List<ParsedObservation> observations) {
        for (ParsedObservation observation : observations) {
            if (observation == null
                || !StringUtils.hasText(observation.placerOrderNumber())
                || !StringUtils.hasText(observation.resultValue())) {
                return "missing OBR-2 placer or OBX value";
            }
            if (!Hl7FieldBounds.fits(observation.placerOrderNumber().trim(),
                    Hl7FieldBounds.PLACER_ORDER_NUMBER_MAX)) {
                return "OBR-2 placer exceeds " + Hl7FieldBounds.PLACER_ORDER_NUMBER_MAX + " characters";
            }
            if (!Hl7FieldBounds.fits(observation.resultValue().trim(), Hl7FieldBounds.RESULT_VALUE_MAX)) {
                return "OBX-5 exceeds " + Hl7FieldBounds.RESULT_VALUE_MAX + " characters";
            }
        }
        return null;
    }

    /**
     * B14 — mirrors {@code LabResultServiceImpl.performAutoVerification}
     * for analyzer results: only a FINAL or CORRECTED observation
     * (OBX-11) that the analyzer itself flagged normal (an explicit
     * OBX-8 {@code N}) may be released without a person looking at it,
     * and only when the hospital has switched auto-verification on.
     * Releasing a preliminary value would publish as final the very
     * number the bench has not finished with — and the order stays
     * pre-RESULTED for exactly that reason, so the two gates are the
     * same gate. A blank OBX-8 is an UNGRADED value
     * (an analyzer with no on-instrument ranges sends K = 7.8 with no
     * flag at all) and an OBX-8 code this mapper does not know
     * ({@code W}, {@code R}, {@code S}, {@code I}, {@code U}, ...) is
     * unreadable; both are stored as NORMAL, exactly as before, but NOT
     * released: neither is "the analyzer said normal". Everything else
     * lands unreleased and waits on the worklist; the patient sees
     * "pending", never the value.
     *
     * <p>An explicit {@code N} is still not enough when the test has
     * reference ranges and none is in this observation's unit
     * ({@link com.example.hms.mapper.LabResultMapper#isUngradedForUnitMismatch}):
     * the hospital's own ranges could not grade it, so a person reviews it on
     * the worklist. The analyser's flag itself is stored as sent.
     */
    private void autoReleaseIfExplicitlyNormal(LabResult result, String hl7Flag, boolean finalOrCorrected) {
        if (!autoReleaseEnabled || result.isReleased() || !finalOrCorrected || !isExplicitlyNormal(hl7Flag)) {
            return;
        }
        // The order comes off the specimen and its test definition is lazy;
        // the mapper reads ranges only from a loaded definition.
        LabOrder order = result.getLabOrder();
        if (order != null && order.getLabTestDefinition() != null) {
            org.hibernate.Hibernate.initialize(order.getLabTestDefinition());
        }
        // QA D1394: nor when a comparator's bound leaves the grade unknown.
        if (labResultMapper.isUngradedForUnitMismatch(result) || labResultMapper.isGradeUnknown(result)) {
            return;
        }
        // r63 D2304: nor while the test's latest QC run is rejected; a person releases it, with a reason.
        if (qcReleaseGate.isBlocked(order)) {
            return;
        }
        result.setReleased(true);
        result.setReleasedAt(nowHere());
        result.setReleasedByDisplay(AUTO_RELEASE_DISPLAY);
    }

    /**
     * OBX-14, or the order's own datetime when the analyzer sent none.
     *
     * <p>Not the instant this message landed. Two messages about one
     * observation — the preliminary and its final — would then carry two
     * different timestamps and read as two separate draws, so they would never
     * be paired on the way out: the order would sit in RESULTED for ever and
     * the patient would keep a duplicate pending row. The order's datetime is
     * the same for every message about that order, so the pair still matches.
     * The consequence is stated in {@code SupersededLabResults}: an analyzer
     * that does not timestamp its observations cannot express a timed series.
     */
    private static LocalDateTime observedAt(ParsedObservation observation, LabOrder order) {
        if (observation.resultDate() != null) {
            return observation.resultDate();
        }
        return order != null && order.getOrderDatetime() != null ? order.getOrderDatetime() : nowHere();
    }

    /**
     * The hospital's own clock, stated rather than assumed: an observation time
     * and a release time are read by people standing in the laboratory.
     */
    private static LocalDateTime nowHere() {
        return LocalDateTime.now(ZoneId.systemDefault());
    }

    private static boolean isExplicitlyNormal(String hl7Flag) {
        return StringUtils.hasText(hl7Flag) && "N".equals(hl7Flag.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * OBX-11 (HL7 table 0085): only a final ({@code F}) or corrected
     * ({@code C}) observation is the event that results an order. A
     * preliminary, pending or partial one ({@code P}, {@code I},
     * {@code S}) — or no status at all — is stored, unreleased, and
     * leaves the order where the bench has it, so the later COLLECTED /
     * RECEIVED / IN_PROGRESS steps are not refused.
     */
    private static boolean isFinalOrCorrected(String obx11) {
        if (!StringUtils.hasText(obx11)) {
            return false;
        }
        String status = obx11.trim().toUpperCase(Locale.ROOT);
        return "F".equals(status) || "C".equals(status);
    }

    /**
     * B14 — an order that has just received a FINAL or CORRECTED analyzer
     * observation is RESULTED. Forward-only, event-based: the ordinal only ever moves
     * up (a state at or past RESULTED is never wound back), never out of
     * CANCELLED, never into CANCELLED. This deliberately does not walk
     * {@code LabOrderServiceImpl.ALLOWED_TRANSITIONS}: those guard a
     * person's manual step, and an analyzer answering an order IS the
     * event that makes it resulted whatever bench step was skipped. PR
     * #716 ships the same rule for the manual path as
     * {@code service/lab/LabOrderLifecycle.statusAfterForwardStep}; once
     * both merge this private method becomes a call to it.
     * No state yet (never persisted) counts as pre-result. The order is
     * the managed entity off the specimen, so the change flushes with
     * the surrounding transaction.
     */
    private void advanceToResulted(LabOrder order) {
        if (order == null || order.getId() == null) {
            return;
        }
        // By statement, like every other path: the order instance here comes
        // off the specimen and carries whatever snapshot that load saw, so
        // writing status through it either flushes nothing or flushes the
        // whole row back over another transaction's column. Under the row
        // lock, for the same reason the result-entry path holds it: an
        // unlocked read leaves a window where a concurrent move makes the
        // compare-and-set match nothing and the order is left short of
        // RESULTED with only a debug line to show for it.
        labOrderRepository.findWithLockById(order.getId());
        LabOrderStatus committedStatus = labOrderRepository.findStatusById(order.getId());
        LabOrderStatus target =
            com.example.hms.service.lab.LabOrderLifecycle.statusAfterForwardStep(
                committedStatus, LabOrderStatus.RESULTED);
        if (target == null) {
            return;
        }
        if (labOrderRepository.updateStatusFrom(order.getId(), committedStatus, target) == 0) {
            log.debug("Lab order {} moved from {} while an ORU was being recorded; status left alone",
                order.getId(), committedStatus);
        }
    }

    /**
     * Per-message-unique, retransmit-stable discriminators for the V131
     * unique index. Uses OBX-1 as transmitted when every segment carries
     * a distinct, non-blank value (after truncation to the 16-char
     * column); otherwise falls back to the 1-based segment position for
     * ALL rows — deterministic across retransmissions, which is what
     * keeps the replay short-circuit and the DB index in agreement.
     */
    private static List<String> normalizedSetIds(List<ParsedObservation> observations) {
        List<String> raw = new ArrayList<>(observations.size());
        Set<String> seen = new HashSet<>();
        boolean usable = true;
        for (ParsedObservation observation : observations) {
            String setId = observation.setId() == null ? "" : observation.setId().trim();
            if (setId.length() > 16) {
                setId = setId.substring(0, 16);
            }
            if (setId.isEmpty() || !seen.add(setId)) {
                usable = false;
                break;
            }
            raw.add(setId);
        }
        if (usable) {
            return raw;
        }
        List<String> positional = new ArrayList<>(observations.size());
        for (int i = 1; i <= observations.size(); i++) {
            positional.add(String.valueOf(i));
        }
        return positional;
    }

    private static String trimToNull(String value, int maxLength) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > maxLength ? trimmed.substring(0, maxLength) : trimmed;
    }

    /**
     * Best-effort audit emission. Failure to write the audit row must
     * NOT roll back the LabResult save — the clinical write is the
     * load-bearing operation; audit is observation. Written once the ingest
     * commits: a message rolled back ingested nothing.
     */
    private void emitAudit(LabResult saved, UUID hospitalId, String integrationId, String controlId) {
        try {
            AuditEventRequestDTO request = AuditEventRequestDTO.builder()
                .eventType(AuditEventType.LAB_RESULT_INGESTED)
                .status(AuditStatus.SUCCESS)
                .eventDescription("ORU^R01 ingested via " + describedSource(integrationId, controlId))
                .entityType("LabResult")
                .resourceId(saved.getId() != null ? saved.getId().toString() : null)
                .hospitalId(hospitalId)
                .build();
            logAfterCommit(request, hospitalId, integrationId);
        } catch (RuntimeException ex) {
            log.warn("MLLP ORU^R01 audit emission failed for labResult={} hospital={} integration={}",
                saved.getId(), hospitalId, integrationId, ex);
        }
    }

    /** The request holds ids and text only: nothing of the closed session is read after the commit. */
    private void logAfterCommit(AuditEventRequestDTO request, UUID hospitalId, String integrationId) {
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(request);
            } catch (RuntimeException ex) {
                log.warn("MLLP ORU^R01 audit emission failed for labResult={} hospital={} integration={}",
                    request.getResourceId(), hospitalId, integrationId, ex);
            }
        });
    }

    /**
     * A release is a release whoever made it: the manual path's row is
     * recorded by the write-audit convention on its endpoint, so a
     * system auto-release must leave its own {@code LAB_RESULT_RELEASED}
     * row — SYSTEM actor (no user name: one would be looked up among the
     * accounts; the description names the source), no value, no patient, at the
     * hospital the sender is allowlisted for (S1753-6: without it the row
     * was counted for no hospital).
     * Best-effort and after commit, like {@link #emitAudit}.
     */
    private void emitAutoReleaseAudit(LabResult released, UUID hospitalId, String integrationId, String controlId) {
        try {
            AuditEventRequestDTO request = AuditEventRequestDTO.builder()
                .eventType(AuditEventType.LAB_RESULT_RELEASED)
                .status(AuditStatus.SUCCESS)
                .eventDescription(AUTO_RELEASE_DISPLAY + " on analyzer flag N via "
                    + describedSource(integrationId, controlId))
                .entityType("LabResult")
                .resourceId(released.getId() != null ? released.getId().toString() : null)
                .hospitalId(hospitalId)
                .build();
            logAfterCommit(request, hospitalId, integrationId);
        } catch (RuntimeException ex) {
            log.warn("MLLP ORU^R01 auto-release audit emission failed for labResult={} hospital={} integration={}",
                released.getId(), hospitalId, integrationId, ex);
        }
    }

    /**
     * Where an audited result came from, as the audit description shows it:
     * the integration id and MSH-10, each quoted and escaped. Both are the
     * sender's text (the id is its MSH-3/MSH-4), and this is persisted audit
     * text an operator reads as ours, so neither may end its slot or carry an
     * ANSI escape or a line separator into it.
     */
    private static String describedSource(String integrationId, String controlId) {
        String quotedControlId = MllpRecordingContext.quotedControlId(controlId);
        return Hl7SenderText.quote(integrationId)
            + (quotedControlId != null ? " (msgCtrlId=" + quotedControlId + ")" : "");
    }

    /**
     * Best-effort message recorder. {@link IntegrationMessageRecorder}
     * already runs in REQUIRES_NEW and swallows its own exceptions; the
     * extra try-catch here is belt-and-braces in case the bean is
     * unavailable (e.g. in narrow unit-test contexts).
     */
    private void recordInboundMessage(String integrationId, UUID organizationId,
                                      String rawBody, IntegrationMessageStatus status,
                                      String errorMessage) {
        if (messageRecorder == null) {
            return;
        }
        try {
            messageRecorder.recordMessage(
                integrationId,
                organizationId,
                IntegrationMessageDirection.INBOUND,
                "ORU^R01",
                rawBody,
                status,
                errorMessage);
        } catch (RuntimeException ex) {
            log.warn("MLLP ORU^R01 message recorder threw for integration={} status={}",
                integrationId, status, ex);
        }
    }

    /**
     * Upper-cased as well as trimmed, matching
     * {@code MllpRecordingContext.integrationId} and, behind it, the
     * case-insensitive match the allowlist itself does. An allowlisted sender
     * may legitimately present MSH-3/MSH-4 in any casing; if this door filed
     * its rows under one spelling and the dispatcher's under another, the
     * super-admin search - which compares {@code integrationId} for equality -
     * would show an operator half that feed's messages.
     *
     * <p>Still its own copy rather than a call to the shared helper: the
     * migration is a separate change owned by the lab stream, and
     * {@code MllpIntegrationIdSingleSourceTest} holds the exemption open with
     * a witness on this method's name so it cannot be forgotten.
     */
    private String buildIntegrationId(String app, String fac) {
        String safeApp = StringUtils.hasText(app) ? app.trim().toUpperCase(Locale.ROOT) : "?";
        String safeFac = StringUtils.hasText(fac) ? fac.trim().toUpperCase(Locale.ROOT) : "?";
        return "MLLP:" + safeApp + "/" + safeFac;
    }

    private String buildActorLabel(String app, String fac) {
        String safeApp = StringUtils.hasText(app) ? app.trim() : "?";
        String safeFac = StringUtils.hasText(fac) ? fac.trim() : "?";
        String label = "MLLP:" + safeApp + "/" + safeFac;
        return label.length() > 255 ? label.substring(0, 255) : label;
    }

    /**
     * Maps the HL7 v2 OBX-8 abnormal-flag code to the internal enum.
     * B18 — {@code L}/{@code H} keep their direction
     * ({@link AbnormalFlag#ABNORMAL_LOW}/{@link AbnormalFlag#ABNORMAL_HIGH});
     * the patient-facing status is built from it. {@code LL}/{@code HH}
     * collapse to {@link AbnormalFlag#CRITICAL}: the enum carries no
     * critical direction and every critical consumer (notification,
     * escalation sweep, worklist counts) keys on that one value.
     * A blank OBX-8, or a code outside the recognised set, is NO flag (null):
     * the analyzer asserted nothing, and recording NORMAL there reached the
     * patient as "normal" for a value nobody interpreted (D31). The result is
     * still stored and still waits on the release worklist; only an explicit
     * {@code N} records NORMAL.
     */
    private AbnormalFlag toAbnormalFlag(String hl7Flag) {
        if (!StringUtils.hasText(hl7Flag)) return null;
        return switch (hl7Flag.trim().toUpperCase(Locale.ROOT)) {
            case "N" -> AbnormalFlag.NORMAL;
            case "A" -> AbnormalFlag.ABNORMAL;
            case "L" -> AbnormalFlag.ABNORMAL_LOW;
            case "H" -> AbnormalFlag.ABNORMAL_HIGH;
            case "LL", "HH", "AA", ">", "<" -> AbnormalFlag.CRITICAL;
            default -> null;
        };
    }

    private void recordAccepted(String sender, UUID organization, String message,
                                IntegrationMessageStatus status, List<LabResult> panel) {
        if (messageRecorder == null) return;
        try {
            // The database can return a panel in any order. Use the same stable key on both paths.
            UUID resultId = panel.stream().map(LabResult::getId).filter(java.util.Objects::nonNull)
                .min(UUID::compareTo).orElse(null);
            String link = resultId == null ? null : "lab-result:" + resultId;
            messageRecorder.recordMessage(sender, organization, IntegrationMessageDirection.INBOUND,
                "ORU^R01", message, status, null, link);
        } catch (RuntimeException failure) {
            log.warn("MLLP result journal unavailable ({})", failure.getClass().getSimpleName());
        }
    }

}
