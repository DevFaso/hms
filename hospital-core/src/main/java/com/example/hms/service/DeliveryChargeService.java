package com.example.hms.service;

import com.example.hms.enums.InvoiceLinePriceSource;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.service.billing.TariffResolver;
import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.service.billing.EpisodeInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.enums.DeliveryMode;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Treatment;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.billing.BillingText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D516 (D420 / D355 / D225 / D163 / D105): a recorded delivery posted no
 * charge, so a birth never reached billing. Recording one now opens a DRAFT
 * invoice for the mother at the delivering hospital, with one SERVICE line for
 * the delivery. The line takes the price of the hospital's own priced service
 * for the delivery mode (caesarean or vaginal), when exactly one active
 * service of the catalog names it; otherwise it is posted at zero for the
 * billing clerk to price, so the charge is never lost. It runs in its own
 * transaction, after the delivery commits: a failed charge never rolls the
 * birth back. One delivery per labour episode, so one charge.
 *
 * <p>Owner decision 2026-12-15: ONE patient invoice per delivery episode. When the labour stay's visit already
 * has a draft that can take a line ({@link EpisodeInvoice}: the visit invoice, or the draft of an earlier birth
 * charge), the birth line is added to it; only otherwise does the birth open its own draft, which checkout then
 * takes the stay's lines onto. The line names the delivery it bills ({@code DELIVERY} + the delivery's id), so
 * posting the same delivery again never adds a second line.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliveryChargeService {

    /** QA D516: who owns the line when the recorder has no assignment at the hospital. */
    private static final List<String> FALLBACK_OWNER_ROLES = List.of("ROLE_BILLING_SPECIALIST", "ROLE_HOSPITAL_ADMIN");
    private static final Set<DeliveryMode> CAESAREAN =
        Set.of(DeliveryMode.CAESAREAN_ELECTIVE, DeliveryMode.CAESAREAN_EMERGENCY);
    /** Words a hospital's priced-service name uses for a caesarean (EN/FR/ES). */
    private static final List<String> CAESAREAN_WORDS = List.of("cesarean", "caesarean", "césarienne", "cesarienne", "cesárea", "cesarea");
    /** Words a hospital's priced-service name uses for a delivery (EN/FR/ES). */
    private static final List<String> DELIVERY_WORDS = List.of("delivery", "accouchement", "parto");

    private final BillingInvoiceRepository invoiceRepository;
    private final TreatmentRepository treatmentRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final InvoiceNumberAllocator invoiceNumberAllocator;
    private final TariffResolver tariffResolver;
    /** QA R97-38: the visit of the stay the delivery's labour episode was linked to. */
    private final com.example.hms.service.maternity.LabourStayLink labourStayLink;
    /** Owner decision 2026-12-15: the episode's draft the birth line is added to. */
    private final EpisodeInvoice episodeInvoice;
    private final InvoiceItemRepository itemRepository;

    /**
     * Posts the delivery charge. {@code recorderUserId} is the clinician who
     * recorded the birth; the line is filed under their assignment at the
     * hospital, or under the hospital's billing specialist or administrator
     * when the recorder has none there. Returns the draft invoice, or empty
     * (logged) when nobody at the hospital can own the line.
     *
     * <p>QA R97-38: {@code stayAdmissionId} is the labour admission the delivery's episode was linked to
     * when it was opened or when she was admitted ({@code LabourStayLink}); the invoice is raised on that
     * stay's visit. Null (an episode with no link) raises it without a visit: the stay is never looked up
     * by patient and date.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<BillingInvoice> chargeDelivery(DeliveryRecord delivery, UUID recorderUserId,
                                                   UUID stayAdmissionId) {
        if (delivery == null || delivery.getHospital() == null || delivery.getPatient() == null
                || recorderUserId == null) {
            return Optional.empty();
        }
        UUID hospitalId = delivery.getHospital().getId();
        // QA R97-38: on the visit of her labour stay, when the episode names one.
        Encounter stayVisit = labourStayLink.stayEncounterOf(delivery, stayAdmissionId).orElse(null);
        // Owner decision 2026-12-15: the stay's visit is locked before any invoice is looked for, and held until this
        // charge commits, so a checkout posted at the same moment cannot open a second invoice for the episode.
        episodeInvoice.lockEpisode(stayVisit);
        // Owner decision 2026-12-15: idempotent per source. A delivery already billed on a live invoice is not
        // billed again (a re-posted charge, a retried call).
        if (delivery.getId() != null && !itemRepository.findLiveLineIdsOfOrder(
                BillableOrderType.DELIVERY.name(), delivery.getId(), hospitalId).isEmpty()) {
            log.info("Delivery {} is already on an invoice; not charged again", delivery.getId());
            return Optional.empty();
        }
        Optional<UserRoleHospitalAssignment> assignment =
            assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(recorderUserId, hospitalId);
        if (assignment.isEmpty()) {
            // QA D516: a cross-hospital or super-admin recorder holds no
            // assignment here. The line is filed under the hospital's billing
            // desk (or its administrator) instead, so the birth is still billed.
            assignment = assignmentRepository.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
                hospitalId, FALLBACK_OWNER_ROLES);
        }
        if (assignment.isEmpty()) {
            log.warn("Delivery {} at hospital {} was not charged: no active assignment can own the line",
                delivery.getId(), hospitalId);
            return Optional.empty();
        }
        boolean caesarean = delivery.getDeliveryMode() != null && CAESAREAN.contains(delivery.getDeliveryMode());
        // Billing-money plan PR 3 (plan 3.3, D-4): the hospital's delivery tariff in force on the day of the birth
        // first, else its one service named for this kind of delivery, else zero for the billing clerk.
        LocalDate serviceDay = delivery.getBirthDateTime() != null
            ? delivery.getBirthDateTime().toLocalDate() : tariffResolver.today();
        Optional<TariffResolver.Tariff> tariff = tariffResolver.resolve(hospitalId, PriceListLinkType.SYSTEM,
            (caesarean ? PriceListSystemKey.DELIVERY_CAESAREAN : PriceListSystemKey.DELIVERY_VAGINAL).name(),
            serviceDay);
        Optional<Treatment> service = tariff.isPresent() ? Optional.empty() : pricedService(hospitalId, caesarean);
        BigDecimal price = tariff.map(TariffResolver.Tariff::unitPrice)
            .or(() -> service.map(Treatment::getPrice))
            .orElse(BigDecimal.ZERO)
            .setScale(2, RoundingMode.HALF_UP);
        InvoiceLinePriceSource priceSource;
        if (tariff.isPresent()) {
            priceSource = InvoiceLinePriceSource.TARIFF;
        } else {
            priceSource = service.isPresent() ? InvoiceLinePriceSource.SERVICE_NAME : InvoiceLinePriceSource.UNPRICED;
        }

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        // QA D1901: the note and the line are kept as codes (the mode, the
        // birth day as an ISO date), shown in each reader's language; the text
        // columns hold the French copy, never the recorder's language.
        String modeCode = caesarean ? "maternity.delivery.charge.caesarean" : "maternity.delivery.charge.vaginal";
        // QA R103-03: "price it" is said only of a line that has no price; a priced line keeps the plain birth note.
        String noteCode = priceSource == InvoiceLinePriceSource.UNPRICED
            ? "maternity.delivery.charge.note" : "maternity.delivery.charge.notePriced";
        BillingText note = BillingText.of(noteCode, BillingText.code(modeCode),
            BillingText.date(delivery.getBirthDateTime() != null ? delivery.getBirthDateTime().toLocalDate() : today));
        BillingText label = BillingText.of(modeCode);
        // Plan 3.7: a tariff line is named by the hospital's label as typed (no code, never translated).
        InvoiceItem.InvoiceItemBuilder builder = tariff.isPresent()
            ? InvoiceItem.builder().itemDescription(truncate(tariff.get().label()))
            : InvoiceItem.builder().itemDescription(label.french()).textCode(label.code()).textArgs(label.argsJson());
        InvoiceItem line = builder
            .quantity(1)
            .itemCategory(ItemCategory.SERVICE)
            .unitPrice(price)
            .totalPrice(price)
            .assignment(assignment.get())
            .relatedService(service.orElse(null))
            .priceSource(priceSource)
            .priceListItemId(tariff.map(TariffResolver.Tariff::itemId).orElse(null))
            .priceListPriceId(tariff.map(TariffResolver.Tariff::priceId).orElse(null))
            // QA D3603 (r71): a delivery to a plan's category rule, however the line is priced.
            .coverageCategory(BillableOrderType.DELIVERY.coverageCategory())
            // Owner decision 2026-12-15: the line names the delivery it bills (V383 columns), so it is never
            // posted twice and can be traced on the episode's one invoice.
            .sourceOrderType(delivery.getId() != null ? BillableOrderType.DELIVERY.name() : null)
            .sourceOrderId(delivery.getId())
            .build();
        // Owner decision 2026-12-15: one invoice per delivery episode. The episode's draft takes the line.
        Optional<BillingInvoice> episodeDraft = episodeInvoice.openDraftOf(stayVisit);
        if (episodeDraft.isPresent()) {
            BillingInvoice draft = episodeDraft.get();
            draft.addItem(line);
            draft.setStatus(InvoiceStatus.DRAFT);
            BillingInvoice saved = invoiceRepository.save(draft);
            log.info("Delivery {} charged on the episode's draft invoice {}", delivery.getId(), saved.getId());
            return Optional.of(saved);
        }
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(delivery.getPatient())
            .hospital(delivery.getHospital())
            .encounter(stayVisit)
            // Its own draft until checkout: the stay's lines are then added to it (owner decision 2026-12-15).
            // Beside an issued visit invoice it stays its own invoice (QA R97-38).
            .deliveryCharge(Boolean.TRUE)
            .invoiceNumber(invoiceNumberAllocator.next(delivery.getHospital(), today))
            .invoiceDate(today)
            .dueDate(today.plusDays(30))
            .totalAmount(BigDecimal.ZERO)
            .amountPaid(BigDecimal.ZERO)
            .status(InvoiceStatus.DRAFT)
            .createdBy(recorderUserId)
            // QA D608: the draft said nothing (no notes, no total when the
            // hospital has no priced delivery service), so billing could not
            // tell it was the birth's charge. It names the delivery and its date.
            // QA D1710 class: the day is written the reader's way when rendered.
            .notes(note.french()).notesCode(note.code()).notesArgs(note.argsJson())
            .build();
        invoice.addItem(line);
        // addItem keeps a priced draft a DRAFT; a zero line must stay one too.
        invoice.setStatus(InvoiceStatus.DRAFT);
        return Optional.of(invoiceRepository.save(invoice));
    }

    private static String truncate(String text) {
        return text.length() > 255 ? text.substring(0, 255) : text;
    }

    /** The one active priced service of the hospital that names this kind of delivery, if exactly one does. */
    private Optional<Treatment> pricedService(UUID hospitalId, boolean caesarean) {
        List<Treatment> matches = treatmentRepository.findByHospital_Id(hospitalId).stream()
            .filter(t -> !Boolean.FALSE.equals(t.getActive()) && t.getPrice() != null
                && t.getPrice().signum() >= 0 && t.getName() != null)
            .filter(t -> {
                String name = t.getName().toLowerCase(Locale.ROOT);
                boolean namesCaesarean = CAESAREAN_WORDS.stream().anyMatch(name::contains);
                if (caesarean) {
                    return namesCaesarean;
                }
                return !namesCaesarean && DELIVERY_WORDS.stream().anyMatch(name::contains);
            })
            .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }
}
