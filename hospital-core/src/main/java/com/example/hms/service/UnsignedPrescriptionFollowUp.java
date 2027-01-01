package com.example.hms.service;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Encounter;
import com.example.hms.model.InBasketItem;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.support.ActivePractitionerGuard;
import com.example.hms.utility.DisplayDates;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * QA r129 A-01, the unsigned-note rule applied to orders (provisional platform rule, not a clinical sign-off): a
 * visit closes without waiting for the doctor, and every prescription of it still waiting for a signature goes to
 * the in-basket of the person who can sign it. Nothing here signs, cancels or changes an order.
 *
 * <ul>
 *   <li>{@link #fileForVisit}: called by {@link UnsignedNoteFollowUp} after the close commits, so every path that
 *       closes a visit files both ({@code UnsignedNoteHookGuardTest}). One "prescription to sign" item per
 *       order.</li>
 *   <li>{@link #settled}: the item goes when the order is signed, withdrawn or deleted.</li>
 *   <li>{@link #remindOverdue}: after {@link #REMINDER_AFTER} the same item becomes a reminder; an item whose
 *       order no longer waits for a signature is removed.</li>
 *   <li>{@link #waitingOf}: what the close screen warns about, and whether anybody was asked to sign.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
@ProvisionalRule(ClinicalRuleSetKey.UNSIGNED_NOTE_WORKFLOW)
public class UnsignedPrescriptionFollowUp {

    /** The reference of a "prescription to sign" item: the prescription's id. */
    public static final String REFERENCE_TYPE = "PRESCRIPTION_SIGNATURE";
    static final String TITLE_KEY = "prescription.toSign.title";
    static final String REMINDER_TITLE_KEY = "prescription.toSign.reminderTitle";
    static final String BODY_KEY = "prescription.toSign.body";
    public static final Duration REMINDER_AFTER = UnsignedNoteFollowUp.REMINDER_AFTER;

    /** Written, never signed: the two statuses {@link PrescriptionStatus#isProposal()} names. */
    static final Set<PrescriptionStatus> AWAITING_SIGNATURE =
        Set.of(PrescriptionStatus.DRAFT, PrescriptionStatus.PENDING_SIGNATURE);

    private final PrescriptionRepository prescriptions;
    private final InBasketService inBasket;
    private final InBasketItemRepository inBasketItemRepository;
    private final RoleValidator roleValidator;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    /**
     * What the close screen and the staff summary say: how many prescriptions of the visit still wait for a
     * signature, and for how many of them nobody was asked to sign.
     */
    public record Waiting(int total, int nobodyAsked) {
    }

    /**
     * Review of #1955: the screen must not promise a task that was never filed. An order counts as "asked" when
     * its "prescription to sign" item exists or, at the close itself ({@code closingNow}: the items are filed
     * right after it commits), when somebody can be asked. A nurse's or a midwife's draft on a visit with no
     * signing physician, an order whose prescriber left (nobody else may sign it, whoever ran the visit), and a
     * visit closed before this rule existed have nobody asked.
     */
    @Transactional(readOnly = true)
    public Waiting waitingOf(UUID encounterId, boolean closingNow) {
        if (encounterId == null) {
            return new Waiting(0, 0);
        }
        List<Prescription> waiting = prescriptions.findByEncounter_IdAndStatusIn(encounterId, AWAITING_SIGNATURE,
            PrescriptionRepository.EVERY_ORDER_OF_THE_VISIT).getContent();
        int nobodyAsked = 0;
        for (Prescription rx : waiting) {
            boolean asked = inBasketItemRepository.existsByReferenceIdAndReferenceType(rx.getId(), REFERENCE_TYPE)
                || (closingNow && signerOf(rx, hospitalOf(rx)) != null);
            if (!asked) {
                nobodyAsked++;
            }
        }
        return new Waiting(waiting.size(), nobodyAsked);
    }

    private static UUID hospitalOf(Prescription rx) {
        Encounter encounter = rx.getEncounter();
        return rx.getHospital() != null ? rx.getHospital().getId()
            : encounter != null && encounter.getHospital() != null ? encounter.getHospital().getId() : null;
    }

    /**
     * The closed visit's unsigned prescriptions, each to the person who can sign it. Called by
     * {@link UnsignedNoteFollowUp} after the close committed, outside any transaction.
     *
     * <p>Review of #1955: only the ids are listed, and each order is then read under its row lock in a
     * transaction of its own. An order loaded first and locked afterwards fails on its version when a signature
     * commits in between, and in one shared transaction that failure took every task of the visit with it. One
     * order that cannot be filed is logged and costs the others nothing.
     */
    public void fileForVisit(UUID encounterId) {
        if (encounterId == null) {
            return;
        }
        TransactionTemplate each = new TransactionTemplate(transactionManager);
        each.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (UUID id : prescriptions.findIdsByEncounterAndStatusIn(encounterId, AWAITING_SIGNATURE)) {
            try {
                each.executeWithoutResult(status -> fileUnderLock(id));
            } catch (RuntimeException ex) {
                log.warn("Prescription {} to sign not filed for encounter {}: {}", id, encounterId,
                    ex.getClass().getSimpleName());
            }
        }
    }

    /**
     * The row lock a signature waits for: either this read sees the signature and files nothing, or the
     * signature commits afterwards and removes the item.
     */
    private void fileUnderLock(UUID prescriptionId) {
        prescriptions.findByIdForUpdate(prescriptionId)
            .filter(rx -> rx.getStatus() != null && rx.getStatus().isProposal())
            .ifPresent(this::fileFor);
    }

    private void fileFor(Prescription rx) {
        Encounter encounter = rx.getEncounter();
        UUID hospitalId = hospitalOf(rx);
        UUID signer = signerOf(rx, hospitalId);
        if (signer == null || encounter == null) {
            log.warn("Unsigned prescription {} of a closed visit has nobody to sign it", rx.getId());
            return;
        }
        Patient patient = rx.getPatient() != null ? rx.getPatient() : encounter.getPatient();
        String patientName = patient != null ? patient.getFullName() : null;
        LocalDate visitDay = encounter.getEncounterDate() != null ? encounter.getEncounterDate().toLocalDate() : null;
        CreateInBasketItemRequest item = CreateInBasketItemRequest.builder()
            .recipientUserId(signer)
            .hospitalId(hospitalId)
            .itemType(InBasketItemType.TASK)
            .priority(InBasketPriority.NORMAL)
            .titleKey(TITLE_KEY)
            .titleArgs(new Object[] {patientName})
            .bodyKey(BODY_KEY)
            .bodyArgs(new Object[] {patientName, NotificationLocalizer.date(visitDay)})
            .title(MessageUtil.resolve(NotificationLocales.STAFF, TITLE_KEY, patientName))
            .body(MessageUtil.resolve(NotificationLocales.STAFF, BODY_KEY, patientName,
                DisplayDates.date(visitDay, NotificationLocales.STAFF)))
            .referenceId(rx.getId())
            .referenceType(REFERENCE_TYPE)
            .encounterId(encounter.getId())
            .patientId(patient != null ? patient.getId() : null)
            .patientName(patientName)
            .build();
        // One item per order and reader: the store answers null for a duplicate.
        inBasket.createItem(item);
    }

    /**
     * Who can sign the order, by the rule the signature itself applies
     * ({@code PrescriptionServiceImpl.resolveSigningPrescriber}): its prescriber, or, for a nurse's or a
     * midwife's draft only (QA D934: a doctor of the hospital signs it), the visit's clinician when that is a
     * physician who signs there. Nobody else is told: such a draft stays in the prescription list for any doctor
     * of the hospital.
     *
     * <p>Review of #1955: the visit's physician is asked only for such a draft, whether or not its author still
     * works there. Any other order is signed by its prescriber alone, so when that prescriber left nobody is
     * asked: the physician would be refused.
     */
    private UUID signerOf(Prescription rx, UUID hospitalId) {
        if (hospitalId == null) {
            return null;
        }
        Staff author = rx.getStaff();
        UUID authorUser = author != null && author.getUser() != null ? author.getUser().getId() : null;
        if (authorUser == null || !roleValidator.draftsForPhysicianSignature(authorUser, hospitalId)) {
            return activeUserOf(author, hospitalId);
        }
        Encounter encounter = rx.getEncounter();
        UUID clinician = encounter != null ? activeUserOf(encounter.getStaff(), hospitalId) : null;
        return clinician != null && roleValidator.isSigningPhysician(clinician, hospitalId) ? clinician : null;
    }

    private static UUID activeUserOf(Staff staff, UUID hospitalId) {
        if (staff == null || staff.getUser() == null || !ActivePractitionerGuard.stillAt(staff, hospitalId)) {
            return null;
        }
        return staff.getUser().getId();
    }

    /**
     * The order no longer waits for a signature (signed, cancelled, discontinued, deleted): its item goes, in the
     * caller's transaction. The order is flushed first, so a filing that read it unsigned has committed its item
     * before this removes it.
     */
    public void settled(UUID prescriptionId) {
        if (prescriptionId != null) {
            prescriptions.flush();
            inBasket.removeAllItemsForReference(prescriptionId, REFERENCE_TYPE);
        }
    }

    private boolean stillAwaitsSignature(InBasketItem item) {
        Prescription rx = item.getReferenceId() != null
            ? prescriptions.findById(item.getReferenceId()).orElse(null) : null;
        return rx != null && rx.getStatus() != null && rx.getStatus().isProposal();
    }

    /**
     * After {@link #REMINDER_AFTER}, each item whose order is still unsigned becomes a reminder: the same row,
     * unread again and urgent, never a second item. An item whose order was signed or withdrawn by a path that
     * missed {@link #settled} is removed. Returns how many reminders were written.
     */
    @Transactional
    public int remindOverdue() {
        LocalDateTime before = clock.instant().minus(REMINDER_AFTER).atZone(clock.getZone()).toLocalDateTime();
        int reminded = 0;
        for (InBasketItem item : inBasketItemRepository.findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
                REFERENCE_TYPE, TITLE_KEY, before)) {
            if (!stillAwaitsSignature(item)) {
                inBasketItemRepository.delete(item);
                continue;
            }
            List<Object> args = item.getTitleArgs();
            Object patientName = args != null && !args.isEmpty() ? args.get(0) : item.getPatientName();
            item.setTitleKey(REMINDER_TITLE_KEY);
            item.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, REMINDER_TITLE_KEY, patientName));
            item.setPriority(InBasketPriority.URGENT);
            item.setStatus(InBasketItemStatus.UNREAD);
            item.setReadAt(null);
            item.setAcknowledgedAt(null);
            item.setAcknowledgedBy(null);
            inBasketItemRepository.save(item);
            reminded++;
        }
        // Review of #1955: a reminder already written is not read above, so one whose order was signed or
        // withdrawn by a path that missed {@link #settled} is removed here, whatever its age.
        LocalDateTime now = clock.instant().atZone(clock.getZone()).toLocalDateTime().plusSeconds(1);
        for (InBasketItem reminder : inBasketItemRepository.findByReferenceTypeAndTitleKeyAndCreatedAtBefore(
                REFERENCE_TYPE, REMINDER_TITLE_KEY, now)) {
            if (!stillAwaitsSignature(reminder)) {
                inBasketItemRepository.delete(reminder);
            }
        }
        return reminded;
    }
}
