package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.InvoiceAdjustmentRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.PriceListItemRepository;
import com.example.hms.repository.TreatmentRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

/**
 * QA r128 (left open by #1947): care a checkout counted as already billed on an invoice that names no visit
 * ({@code InvoiceItem.countedForEncounterId}) is billed nowhere when that invoice is cancelled, or a credit note
 * takes acts off its line, AFTER the checkout. Nothing said so.
 *
 * <p>This only WARNS the cashier who cancels or credits: the answer names the visits whose care is no longer
 * billed, and the screen says to bill it again if it is owed. Nothing is written here, nothing is locked, and no
 * invoice is opened or changed: the care is not billed again by the system, and it is on no list of care to bill.
 * (Billing it again automatically was tried and withdrawn: it could bill twice beside a corrected invoice.)
 *
 * <p>No warning when the care is still billed: the visit is shared out as a checkout shares it, read-only, as it
 * stands now and as it stood before the line stopped billing, and a visit is named only when it has more left to
 * bill now than before. A corrected invoice issued since (naming no visit, or the visit), another line of the
 * same care, or a credit note that takes no act off, leave nothing more to bill: no warning. A visit still open
 * is not named either: its checkout bills what is left.
 */
@Component
public class CountedCareWarning {

    private final InvoiceItemRepository itemRepository;
    private final InvoiceAdjustmentRepository adjustmentRepository;
    private final EncounterRepository encounterRepository;
    private final BillingInvoiceRepository invoiceRepository;
    private final TreatmentRepository treatmentRepository;
    private final PriceListItemRepository priceListItemRepository;
    private final TariffResolver tariffResolver;
    /** One per visit-invoice type of the registry, in the registry's order, as the checkout reads them. */
    private final List<VisitChargeSource> sources;

    public CountedCareWarning(InvoiceItemRepository itemRepository, InvoiceAdjustmentRepository adjustmentRepository,
                              EncounterRepository encounterRepository, BillingInvoiceRepository invoiceRepository,
                              TreatmentRepository treatmentRepository,
                              PriceListItemRepository priceListItemRepository, TariffResolver tariffResolver,
                              List<VisitChargeSource> sources) {
        this.itemRepository = itemRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.encounterRepository = encounterRepository;
        this.invoiceRepository = invoiceRepository;
        this.treatmentRepository = treatmentRepository;
        this.priceListItemRepository = priceListItemRepository;
        this.tariffResolver = tariffResolver;
        this.sources = sources.stream().sorted(Comparator.comparing(VisitChargeSource::type)).toList();
    }

    /**
     * The invoice has just been cancelled (status written, in the caller's transaction): the codes of the closed
     * visits whose care its counted lines billed and nothing bills any more. Empty for an invoice with no such
     * line (a visit's own invoice, a check-in copay).
     */
    public List<String> afterCancelled(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getHospital() == null) {
            return List.of();
        }
        List<InvoiceItem> counted = itemRepository.findCountedLinesOfInvoice(invoice.getId());
        if (counted == null || counted.isEmpty()) {
            return List.of();
        }
        Map<UUID, BigDecimal> credited = creditedOf(counted);
        Map<UUID, Map<UUID, Integer>> byVisit = new LinkedHashMap<>();
        for (InvoiceItem line : counted) {
            int acts = actsOf(line, credited.get(line.getId()));
            if (acts > 0) {
                byVisit.computeIfAbsent(line.getCountedForEncounterId(), visit -> new LinkedHashMap<>())
                    .put(line.getId(), acts);
            }
        }
        return noLongerBilled(invoice.getHospital().getId(), byVisit);
    }

    /**
     * The acts a line counted for a visit bills now, asked BEFORE a credit note is written on it; null for a line
     * no visit counted (nothing to ask afterwards).
     */
    public Integer actsCounted(InvoiceItem line) {
        if (line == null || line.getId() == null || line.getCountedForEncounterId() == null) {
            return null;
        }
        return actsOf(line, creditedOf(List.of(line)).get(line.getId()));
    }

    /**
     * The credit note is written: when the line bills fewer acts than {@code actsBefore} ({@link #actsCounted}),
     * the code of the closed visit it was counted for, if nothing bills that care any more.
     */
    public List<String> afterCredited(BillingInvoice invoice, InvoiceItem line, Integer actsBefore) {
        if (actsBefore == null || invoice == null || invoice.getHospital() == null || line == null) {
            return List.of();
        }
        Integer now = actsCounted(line);
        if (now == null || now >= actsBefore) {
            return List.of();
        }
        return noLongerBilled(invoice.getHospital().getId(),
            Map.of(line.getCountedForEncounterId(), Map.of(line.getId(), actsBefore)));
    }

    /** The codes, sorted, of the visits among these that have more left to bill now than before the lines stopped. */
    private List<String> noLongerBilled(UUID hospitalId, Map<UUID, Map<UUID, Integer>> byVisit) {
        TreeSet<String> codes = new TreeSet<>();
        byVisit.forEach((visitId, actsBefore) -> {
            Encounter visit = encounterRepository.findByIdAndHospital_Id(visitId, hospitalId).orElse(null);
            if (visit != null && visit.getCode() != null && leavesCareUnbilled(visit, hospitalId, actsBefore)) {
                codes.add(visit.getCode());
            }
        });
        return List.copyOf(codes);
    }

    private boolean leavesCareUnbilled(Encounter visit, UUID hospitalId, Map<UUID, Integer> actsBefore) {
        // A visit still open bills what is left at its own checkout, which reads the lines as they then stand.
        if (visit.getPatient() == null || visit.getPatient().getId() == null || visit.getStatus() == null
                || !visit.getStatus().isClosed()) {
            return false;
        }
        LocalDateTime began = visit.getArrivalTimestamp();
        if (began == null || (visit.getEncounterDate() != null && visit.getEncounterDate().isBefore(began))) {
            began = visit.getEncounterDate();
        }
        if (began == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        List<VisitAlreadyBilled.Pending> checkout = checkoutOf(visit, hospitalId, now);
        if (checkout.isEmpty()) {
            return false;
        }
        List<BillingInvoice> live = invoiceRepository
            .findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED);
        // The window of a checkout, closed now and not at the checkout: a corrected invoice issued since counts.
        List<InvoiceItem> today = itemRepository.findIssuedLinesNamingNoVisit(visit.getPatient().getId(), hospitalId,
            visit.getId(), began.toLocalDate().atStartOfDay(), now);
        Map<UUID, BigDecimal> credited = creditedOf(today);
        int[] leftNow = sharing(live, hospitalId).alsoCountNamingNoVisit(today, credited).unitsLeft(checkout);

        // As they stood: today's lines with today's acts, and each line that stopped with the acts it billed.
        Map<UUID, InvoiceItem> lines = new LinkedHashMap<>();
        today.forEach(line -> lines.put(line.getId(), line));
        itemRepository.findAllById(actsBefore.keySet()).forEach(line -> lines.put(line.getId(), line));
        Map<InvoiceItem, Integer> stood = new LinkedHashMap<>();
        lines.forEach((id, line) -> {
            Integer acts = today.contains(line) ? LineAfterCredits.of(line, credited.get(id)).acts() : Integer.valueOf(0);
            Integer was = actsBefore.get(id);
            stood.put(line, was != null && (acts == null || was > acts) ? was : acts);
        });
        int[] leftBefore = sharing(live, hospitalId).alsoCountNamingNoVisitBilling(stood).unitsLeft(checkout);
        for (int i = 0; i < leftNow.length; i++) {
            if (leftNow[i] > leftBefore[i]) {
                return true;
            }
        }
        return false;
    }

    private VisitAlreadyBilled sharing(List<BillingInvoice> live, UUID hospitalId) {
        return new VisitAlreadyBilled(live,
            (type, orderId) -> itemRepository.sumLiveQuantityOfOrder(type, orderId, hospitalId),
            id -> priceListItemRepository.findById(id)
                .filter(item -> hospitalId.equals(item.getHospitalId()))
                .map(com.example.hms.model.PriceListItem::getCategory)
                .orElse(null));
    }

    /** What the visit's sources say it bills, as its checkout reads them. */
    private List<VisitAlreadyBilled.Pending> checkoutOf(Encounter visit, UUID hospitalId, LocalDateTime now) {
        LocalDateTime checkedOutAt = visit.getCheckoutTimestamp() != null ? visit.getCheckoutTimestamp() : now;
        VisitChargeSource.Visit read = new VisitChargeSource.Visit(visit, checkedOutAt,
            new VisitPriceList(treatmentRepository.findByHospital_Id(hospitalId)),
            new TariffResolver.Tariffs(tariffResolver, hospitalId, tariffResolver.businessDayOf(checkedOutAt)));
        List<VisitAlreadyBilled.Pending> checkout = new ArrayList<>();
        for (VisitChargeSource source : sources) {
            BillableOrderType type = source.type();
            if (type.onVisitInvoice()) {
                source.charges(read).forEach(charge -> checkout.add(new VisitAlreadyBilled.Pending(charge, type)));
            }
        }
        return checkout;
    }

    private Map<UUID, BigDecimal> creditedOf(List<InvoiceItem> lines) {
        List<UUID> ids = lines.stream().map(InvoiceItem::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(ids);
        return credited != null ? credited : Map.of();
    }

    private static int actsOf(InvoiceItem line, BigDecimal credited) {
        Integer acts = LineAfterCredits.of(line, credited).acts();
        return acts != null ? Math.max(acts, 0) : 1;
    }
}
