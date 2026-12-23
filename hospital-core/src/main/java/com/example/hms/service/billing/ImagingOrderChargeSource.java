package com.example.hms.service.billing;

import java.util.Optional;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.ImagingOrder;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.service.support.PlannedActs;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * QA D972 (round 18): each imaging order of the visit, priced by the service
 * named like its study. An unsigned draft and a cancelled order are not
 * charged: neither is an examination the patient was sent for.
 */
@Component
@RequiredArgsConstructor
public class ImagingOrderChargeSource implements OrderChargeSource {

    static final EnumSet<ImagingOrderStatus> NOT_BILLED = EnumSet.of(ImagingOrderStatus.DRAFT, ImagingOrderStatus.CANCELLED);

    /** QA r115: the examination was carried out. */
    static final Set<ImagingOrderStatus> SERVED =
        EnumSet.of(ImagingOrderStatus.COMPLETED, ImagingOrderStatus.RESULTS_AVAILABLE);

    private final ImagingOrderRepository imagingOrderRepository;

    @Override
    public BillableOrderType type() {
        return BillableOrderType.IMAGING_ORDER;
    }

    @Override
    public List<VisitCharge> charges(Visit visit) {
        List<VisitCharge> lines = new ArrayList<>();
        List<ImagingOrder> orders = imagingOrderRepository.findByEncounterIdAndStatusNotIn(
            visit.encounter().getId(), NOT_BILLED);
        if (orders == null) {
            return lines;
        }
        for (ImagingOrder order : orders) {
            if (!stillToCome(order, visit)) {
                lineOf(order, visit).ifPresent(lines::add);
            }
        }
        return lines;
    }

    @Override
    public Optional<ServedOrder> servedOrder(UUID orderId, UUID hospitalId) {
        return imagingOrderRepository.findById(orderId)
            .filter(order -> SERVED.contains(order.getStatus()))
            .filter(order -> order.getHospital() != null && hospitalId.equals(order.getHospital().getId()))
            .map(ImagingOrderChargeSource::served);
    }

    @Override
    public Optional<VisitCharge> chargeOf(UUID orderId, UUID hospitalId, Visit pricing) {
        return imagingOrderRepository.findById(orderId)
            .filter(order -> order.getHospital() != null && hospitalId.equals(order.getHospital().getId()))
            .flatMap(order -> lineOf(order, pricing));
    }

    @Override
    public Page<ServedOrder> unbilled(UUID hospitalId, Pageable page) {
        return imagingOrderRepository.findUnbilled(hospitalId, SERVED, type().name(), page)
            .map(ImagingOrderChargeSource::served);
    }

    /**
     * S1767-1: planned for a day after the checkout, the patient not arrived and the examination not started: it is not
     * billed with today's visit; once carried out, the cashier's list shows it.
     */
    private static boolean stillToCome(ImagingOrder order, Visit visit) {
        return !SERVED.contains(order.getStatus()) && order.getStatus() != ImagingOrderStatus.IN_PROGRESS
            && order.getCheckedInAt() == null
            && PlannedActs.onALaterDay(order.getScheduledDate(), visit.checkedOutAt(), order.getHospital());
    }

    /**
     * The end of the day it is planned for, when that is later: one planned for the day of the checkout or after may
     * have been left out of it. {@code findUnbilled} compares the same way; a line that names the order excludes it.
     */
    private static LocalDateTime enteredAt(ImagingOrder order) {
        LocalDateTime planned = order.getScheduledDate() == null ? null : order.getScheduledDate().atTime(LocalTime.MAX);
        return planned != null && order.getOrderedAt() != null && planned.isAfter(order.getOrderedAt())
            ? planned : order.getOrderedAt();
    }

    private static ServedOrder served(ImagingOrder order) {
        return new ServedOrder(order.getId(), order.getPatient().getId(), order.getPatient().getFullName(),
            order.getEncounterId(), enteredAt(order),
            order.getCompletedAt() != null ? order.getCompletedAt() : order.getOrderedAt(), null,
            order.getStudyType(), null);
    }

    private static Optional<VisitCharge> lineOf(ImagingOrder order, Visit visit) {
        String study = order.getStudyType();
        if (study == null || study.isBlank()) {
            return Optional.empty();
        }
        // Insurer claims plan PR 1 (V383, QA D3984): the line names its order and carries the
        // pre-authorisation number already recorded on it; one recorded later is copied onto the line.
        return Optional.of(tariffOf(order, study, visit).map(t -> VisitCharge.tariffed(t, ItemCategory.SERVICE, 1))
            .orElseGet(() -> VisitCharge.of(study.trim(), ItemCategory.SERVICE, 1, visit.prices().sameName(study)))
            .forOrder(order.getId(), order.getAuthorizationNumber()));
    }

    /**
     * QA D3254 (r70): the order's price. An order picked from the imaging catalogue is priced by that item, whatever
     * its wording (« Radiographie du thorax (face) », the price list's own label, billed 0 F because it was not the
     * link key word for word). A free-text order keeps PR 3's lookup: the tariff linked to
     * {@code <modality>:<study type>}. With neither, the caller falls back to the service of the same name, and
     * then posts the line unpriced for the cashier: an order is never left off the invoice.
     */
    private static Optional<TariffResolver.Tariff> tariffOf(ImagingOrder order, String study, Visit visit) {
        if (order.getCatalogueItemId() != null) {
            Optional<TariffResolver.Tariff> byItem = visit.tariffOfItem(order.getCatalogueItemId());
            if (byItem.isPresent()) {
                return byItem;
            }
        }
        return order.getModality() == null ? Optional.empty()
            : visit.tariff(PriceListLinkType.IMAGING_STUDY, order.getModality().name() + ":" + study);
    }
}
