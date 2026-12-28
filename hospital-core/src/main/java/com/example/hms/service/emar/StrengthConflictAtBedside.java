package com.example.hms.service.emar;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.InBasketService;
import com.example.hms.service.clinicalrules.ClinicalOverrideReason;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.pharmacy.DispenseVerificationService;
import com.example.hms.service.pharmacy.DispenseVerificationService.OrderStrengthConflict;
import com.example.hms.service.pharmacy.ProductStrength;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.TransactionCallbacks;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Owner decision 2026-12-24: the strength conflict of an order (its name states one strength, its catalogue item
 * another) at the bedside. The comparison is the pharmacy gate's own ({@link DispenseVerificationService}); this
 * class only says what the eMAR does with it.
 *
 * <p>A nurse is never silently allowed to give such a medicine, and is never prevented from recording care:
 * <ul>
 *   <li>the MAR row and the bedside check show both strengths;</li>
 *   <li>a GIVEN dose is refused unless the request states the strength actually given and a documented reason
 *       (the minimum of {@link ClinicalOverrideReason}); it is then recorded with both on the dose, audited
 *       ({@link AuditEventType#MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT}) and the order's prescriber,
 *       signer and encounter clinician are told by an urgent in-basket notice;</li>
 *   <li>this rule asks a controlled medicine the same, in stronger words. It replaces nothing: a controlled or
 *       co-signed order is still given only once a pharmacist has verified it. An order not yet verified when
 *       its strengths conflict cannot be verified, and its dose waits for the prescriber to correct the order
 *       (the eMAR's refusal says so); an order verified before the conflict existed is given on the nurse's
 *       acknowledgement, as any other;</li>
 *   <li>HELD and REFUSED are never asked anything.</li>
 * </ul>
 */
@Slf4j
@Component
@ProvisionalRule(ClinicalRuleSetKey.ORDERED_STRENGTH_AGREEMENT)
public class StrengthConflictAtBedside {

    /** The request field of the documented reason; a refusal names it so the dialog asks for it. */
    public static final String REASON_FIELD = "strengthConflictReason";
    /** The request field of the strength actually given. */
    public static final String GIVEN_FIELD = "strengthGiven";
    /**
     * The request field of the pair the nurse was shown. A refusal that names it says the order no longer
     * states that pair: the screen reads the order again and asks again, with nothing kept of the answer.
     */
    public static final String SEEN_FIELD = "strengthSeenInName";
    /** The longest strength a nurse states ("500 mg", "120 mg/5 ml"). */
    public static final int GIVEN_MAX = 60;

    /**
     * The in-basket reference type of the prescriber's notice. Its reference id is the dose given (the MAR row),
     * not the order: the in-basket files one item per reference and recipient, and every dose given this way is
     * told.
     */
    public static final String NOTICE_REFERENCE_TYPE = "PRESCRIPTION_STRENGTH_CONFLICT_GIVEN";
    static final String NOTICE_TITLE_KEY = "nurse.mar.strengthConflict.notice.title";
    static final String NOTICE_BODY_KEY = "nurse.mar.strengthConflict.notice.body";

    private final DispenseVerificationService productCheck;
    private final AuditEventLogService audit;

    /** The prescriber's notice; absent in a pure-unit test. */
    private InBasketService notices;
    /** The audit rows, read for the dose history; absent in a pure-unit test. */
    private com.example.hms.repository.AuditEventLogRepository auditRows;

    @Autowired(required = false)
    public void setAuditRows(com.example.hms.repository.AuditEventLogRepository auditRows) {
        this.auditRows = auditRows;
    }

    @Autowired
    public StrengthConflictAtBedside(DispenseVerificationService productCheck, AuditEventLogService audit) {
        this.productCheck = productCheck;
        this.audit = audit;
    }

    @Autowired(required = false)
    public void setNotices(InBasketService notices) {
        this.notices = notices;
    }

    /** A dose given on the nurse's acknowledgement: the conflict, the strength given and the reason. */
    public record Acknowledgement(OrderStrengthConflict conflict, String strengthGiven, String reason) {
    }

    /**
     * What a request states about the conflict: the reason, the strength given, and the two strengths the nurse
     * was shown, written for no particular reader ({@link ProductStrength.Disagreement#namedPlain()}).
     */
    public record Stated(String reason, String strengthGiven, String seenInName, String seenOfCatalogItem) {

        /** Nothing stated at all: the request of a dose whose screen showed no conflict. */
        boolean nothing() {
            return blank(reason) && blank(strengthGiven) && blank(seenInName) && blank(seenOfCatalogItem);
        }

        /** Whether the pair shown is this one; a pair not sent is no pair. */
        boolean saw(ProductStrength.Disagreement now) {
            return !blank(seenInName) && !blank(seenOfCatalogItem)
                && seenInName.strip().equals(now.namedPlain()) && seenOfCatalogItem.strip().equals(now.ofItemPlain());
        }

        boolean sawAPair() {
            return !blank(seenInName) || !blank(seenOfCatalogItem);
        }

        private static boolean blank(String text) {
            return text == null || text.isBlank();
        }
    }

    /** The conflicts of a whole MAR, by order id, in the reader's language: one catalogue read per hospital. */
    public Map<UUID, ProductStrength.Disagreement> conflictsOf(Collection<Prescription> orders) {
        return productCheck.strengthConflictsOf(orders);
    }

    /** The conflict of one order, for the bedside check's answer. */
    public Optional<ProductStrength.Disagreement> conflictOf(Prescription rx) {
        return productCheck.strengthConflictOf(rx);
    }

    /**
     * The rule on a dose being recorded. Null when nothing is asked: the dose is not GIVEN, or the order's name
     * and item agree and the request states nothing of a conflict. Otherwise the acknowledgement to keep, or a
     * refusal naming the field that is missing.
     *
     * <p>The acknowledgement is of the pair the nurse was shown, and of no other. The order is read again here,
     * and it may have been corrected, or changed, since her screen read it: an answer to a pair the order no
     * longer states is refused ({@link #SEEN_FIELD}) and she reads the order again. Nothing is recorded against
     * a pair she did not see, and an answer is never dropped in silence.
     */
    public Acknowledgement requireAcknowledged(Prescription rx, MedicationAdministrationStatus status, Stated stated) {
        if (status != MedicationAdministrationStatus.GIVEN || rx == null) {
            return null;
        }
        Stated answer = stated == null ? new Stated(null, null, null, null) : stated;
        OrderStrengthConflict conflict = productCheck.strengthConflictDetailOf(rx).orElse(null);
        if (conflict == null) {
            if (!answer.nothing()) {
                // The order or its item was corrected after the nurse answered: she is told, and confirms again.
                throw new FieldBusinessException(SEEN_FIELD, "nurse.mar.strengthConflict.noLongerStated");
            }
            return null;
        }
        String named = conflict.strengths().named();
        String ofItem = conflict.strengths().ofItem();
        if (answer.sawAPair() && !answer.saw(conflict.strengths())) {
            throw new FieldBusinessException(SEEN_FIELD, "nurse.mar.strengthConflict.changed", named, ofItem);
        }
        String reason = answer.reason();
        String strengthGiven = answer.strengthGiven();
        // One line: the dose keeps the acknowledgement on one line of its notes, and a reason typed on several
        // lines is all of it.
        reason = onOneLine(reason);
        if (reason == null || reason.isBlank()) {
            // A controlled medicine is asked the same, in stronger words.
            throw new FieldBusinessException(REASON_FIELD, conflict.controlled()
                ? "nurse.mar.strengthConflict.controlled" : "nurse.mar.strengthConflict.reasonRequired", named, ofItem);
        }
        if (!ClinicalOverrideReason.isSufficient(reason)) {
            throw new FieldBusinessException(REASON_FIELD, "clinical.override.reasonMin");
        }
        String given = ClinicalOverrideReason.trim(strengthGiven);
        if (given == null || given.isEmpty()) {
            throw new FieldBusinessException(GIVEN_FIELD, "nurse.mar.strengthConflict.givenRequired", named, ofItem);
        }
        if (given.length() > GIVEN_MAX) {
            throw new FieldBusinessException(GIVEN_FIELD, "nurse.mar.strengthConflict.givenTooLong", GIVEN_MAX);
        }
        // A strength, read as the order's own is: an amount and its unit. What is kept is that reading, never
        // the text typed, so nothing else written in the field reaches the record, the notice or the audit.
        String read = DispenseVerificationService.strengthStated(given).orElseThrow(() ->
            new FieldBusinessException(GIVEN_FIELD, "nurse.mar.strengthConflict.givenUnreadable", named, ofItem));
        if (!answer.saw(conflict.strengths())) {
            // A full answer that does not say which pair it answers (the screen had not read the two strengths).
            throw new FieldBusinessException(SEEN_FIELD, "nurse.mar.strengthConflict.changed", named, ofItem);
        }
        return new Acknowledgement(conflict, read, ClinicalOverrideReason.trim(reason));
    }

    /** The dose's note with the acknowledgement's line first; an overflow is refused, never cut. */
    public static String withRecordLine(String note, Acknowledgement ack, int max, String noteField) {
        if (ack == null) {
            return note;
        }
        String line = MessageUtil.resolveOrRaw("nurse.mar.strengthConflict.recordLine",
            ack.conflict().strengths().named(), ack.conflict().strengths().ofItem(), ack.strengthGiven(),
            ack.reason());
        String joined = note == null || note.isBlank() ? line : line + "\n" + note;
        if (joined.length() > max) {
            throw new FieldBusinessException(noteField, MessageUtil.resolveOrRaw("nurse.mar.strengthConflict.noteTooLong", max));
        }
        return joined;
    }

    private static final java.util.regex.Pattern LINE_BREAKS = java.util.regex.Pattern.compile("[ \\t]*[\\r\\n\\u0085\\u2028\\u2029]+[ \\t]*");
    /** The entity type the audit row of a dose is written with, and read back with. */
    static final String AUDITED_ENTITY = "MEDICATION_ADMINISTRATION";

    private static String onOneLine(String text) {
        return text == null ? null : LINE_BREAKS.matcher(text.strip()).replaceAll(" ");
    }

    /**
     * Among these doses, those given on an acknowledgement at the hospital: the ones the audit recorded
     * ({@link AuditEventType#MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT}), in one statement for the whole
     * list. Never read from the text of a note: a nurse may write anything there, in any language.
     */
    public Set<UUID> acknowledgedAmong(Collection<UUID> administrationIds, UUID hospitalId) {
        if (auditRows == null || hospitalId == null || administrationIds == null || administrationIds.isEmpty()) {
            return Set.of();
        }
        Set<String> asked = new LinkedHashSet<>();
        administrationIds.forEach(id -> asked.add(id.toString()));
        Set<UUID> found = new LinkedHashSet<>();
        for (String id : auditRows.findResourceIdsOfEventAtHospital(
                AuditEventType.MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT, AUDITED_ENTITY, asked, hospitalId)) {
            if (asked.contains(id)) {
                found.add(UUID.fromString(id));
            }
        }
        return found;
    }

    /**
     * The acknowledgement's line of an acknowledged dose's notes ({@link #withRecordLine} writes it first, on
     * one line), for the dose history: the next nurse reads that another strength was given, and why. Only for
     * a dose {@link #acknowledgedAmong} names; the line is shown as it was written.
     */
    public static String recordLineOf(String notes) {
        if (notes == null || notes.isBlank()) {
            return null;
        }
        return notes.strip().lines().findFirst().orElse(null);
    }

    /** The notes after {@link #recordLineOf their first line}; null when there is nothing after it. */
    public static String afterRecordLine(String notes) {
        if (notes == null || notes.isBlank()) {
            return null;
        }
        String rest = notes.strip().lines().skip(1).collect(java.util.stream.Collectors.joining("\n")).strip();
        return rest.isEmpty() ? null : rest;
    }

    /**
     * After commit: the audit row and the prescriber's notice. The audit carries ids, both strengths as written
     * for no particular reader, the strength given and whether the medicine is controlled; never the nurse's
     * free-text reason (it stays on the dose's notes line) and never a name of the patient.
     */
    public void recordAfterCommit(Acknowledgement ack, Prescription rx, UUID actorUserId, UUID hospitalId,
                                  UUID administrationId) {
        if (ack == null || rx == null) {
            return;
        }
        UUID patientId = rx.getPatient() != null ? rx.getPatient().getId() : null;
        ProductStrength.Disagreement plain = ProductStrength
            .disagreement(rx.getMedicationName(), ack.conflict().item(), Locale.ROOT)
            .orElse(ack.conflict().strengths());
        String details = "{\"prescriptionId\":\"" + rx.getId() + "\",\"catalogItemId\":\"" + ack.conflict().item().getId()
            + "\",\"strengthInName\":\"" + json(plain.named()) + "\",\"strengthOfCatalogItem\":\"" + json(plain.ofItem())
            + "\",\"strengthGiven\":\"" + json(ack.strengthGiven()) + "\",\"controlled\":" + ack.conflict().controlled()
            + "}";
        Set<UUID> recipients = recipientsOf(rx);
        CreateInBasketItemRequest template = noticeFor(rx, ack, plain, hospitalId, administrationId);
        // The order's own hospital when the actor acts at none (as the notice): the dose history reads the
        // audit at the hospital of the dose, and a row with no hospital would never be found there.
        UUID auditedAt = hospitalId != null ? hospitalId
            : rx.getHospital() != null ? rx.getHospital().getId() : null;
        TransactionCallbacks.afterCommit(() -> {
            try {
                if (audit != null) {
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .eventType(AuditEventType.MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT)
                        .status(AuditStatus.SUCCESS)
                        .userId(actorUserId)
                        .hospitalId(auditedAt)
                        .patientId(patientId)
                        .eventDescription("Dose given despite a strength conflict between the name and the catalogue item")
                        .details(details)
                        .entityType(AUDITED_ENTITY)
                        .resourceId(administrationId != null ? administrationId.toString() : null)
                        .build());
                }
            } catch (RuntimeException ex) {
                log.warn("Strength conflict administration audit not written for {}: {}", administrationId,
                    ex.getClass().getSimpleName());
            }
            tell(recipients, template, rx.getId());
        });
    }

    /** One urgent notice per recipient; a failed one is logged by its type and the others are still sent. */
    private void tell(Set<UUID> recipients, CreateInBasketItemRequest template, UUID orderId) {
        InBasketService service = notices;
        if (service == null || template.getHospitalId() == null) {
            return;
        }
        for (UUID recipient : recipients) {
            try {
                CreateInBasketItemRequest item = copyFor(template, recipient);
                item.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, NOTICE_TITLE_KEY, item.getTitleArgs()));
                item.setBody(MessageUtil.resolve(NotificationLocales.STAFF, NOTICE_BODY_KEY, item.getBodyArgs()));
                service.createItemInNewTransaction(item);
            } catch (RuntimeException ex) {
                log.warn("Strength conflict notice not filed for prescription {}: {}", orderId,
                    ex.getClass().getSimpleName());
            }
        }
    }

    /** The order's prescriber, its signer and the encounter's clinician, once each (as the allergy review tells). */
    private static Set<UUID> recipientsOf(Prescription rx) {
        Set<UUID> recipients = new LinkedHashSet<>();
        for (Staff staff : Arrays.asList(rx.getStaff(), rx.getSignedBy(),
                rx.getEncounter() != null ? rx.getEncounter().getStaff() : null)) {
            // Told while they still work at the order's hospital.
            if (com.example.hms.service.support.ActivePractitionerGuard.stillAt(staff, rx.getHospital())
                    && staff.getUser() != null && staff.getUser().getId() != null) {
                recipients.add(staff.getUser().getId());
            }
        }
        return recipients;
    }

    private static CreateInBasketItemRequest noticeFor(Prescription rx, Acknowledgement ack,
                                                       ProductStrength.Disagreement plain, UUID actingHospitalId,
                                                       UUID administrationId) {
        String patientName = rx.getPatient() != null ? rx.getPatient().getFullName() : null;
        CreateInBasketItemRequest item = new CreateInBasketItemRequest();
        // The order's own hospital, as the allergy notice: the acting one may be absent, and the notice is not.
        item.setHospitalId(rx.getHospital() != null && rx.getHospital().getId() != null
            ? rx.getHospital().getId() : actingHospitalId);
        item.setItemType(InBasketItemType.TASK);
        item.setPriority(InBasketPriority.URGENT);
        // One notice per dose given: the in-basket keeps one item per reference and recipient.
        item.setReferenceId(administrationId != null ? administrationId : rx.getId());
        item.setReferenceType(NOTICE_REFERENCE_TYPE);
        item.setEncounterId(rx.getEncounter() != null ? rx.getEncounter().getId() : null);
        item.setPatientId(rx.getPatient() != null ? rx.getPatient().getId() : null);
        item.setPatientName(patientName);
        item.setTitleKey(NOTICE_TITLE_KEY);
        item.setBodyKey(NOTICE_BODY_KEY);
        item.setTitleArgs(new Object[] {rx.getMedicationName()});
        // Both strengths and the one given, never the nurse's free text: the reason is read on the dose's line.
        item.setBodyArgs(new Object[] {rx.getMedicationName(), patientName, plain.named(), plain.ofItem(),
            ack.strengthGiven()});
        return item;
    }

    private static CreateInBasketItemRequest copyFor(CreateInBasketItemRequest template, UUID recipient) {
        CreateInBasketItemRequest item = new CreateInBasketItemRequest();
        item.setRecipientUserId(recipient);
        item.setHospitalId(template.getHospitalId());
        item.setItemType(template.getItemType());
        item.setPriority(template.getPriority());
        item.setReferenceId(template.getReferenceId());
        item.setReferenceType(template.getReferenceType());
        item.setEncounterId(template.getEncounterId());
        item.setPatientId(template.getPatientId());
        item.setPatientName(template.getPatientName());
        item.setTitleKey(template.getTitleKey());
        item.setBodyKey(template.getBodyKey());
        item.setTitleArgs(template.getTitleArgs());
        item.setBodyArgs(template.getBodyArgs());
        return item;
    }

    /** A text inside a JSON string: the quote, the backslash and the control characters escaped. */
    private static String json(String text) {
        StringBuilder out = new StringBuilder();
        for (char ch : (text == null ? "" : text).toCharArray()) {
            if (ch == '"' || ch == '\\') {
                out.append('\\').append(ch);
            } else if (ch < 0x20) {
                out.append(String.format("\\u%04x", (int) ch));
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }
}
