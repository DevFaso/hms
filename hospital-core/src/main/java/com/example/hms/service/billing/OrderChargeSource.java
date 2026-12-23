package com.example.hms.service.billing;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * QA r115: a charge source whose items are orders. An order can be placed without a visit, or after its visit was
 * closed, and no checkout then bills it: besides the visit's lines, such a source prices one order on its own and
 * lists the orders carried out that no invoice line names. {@code BillableOrderRegistryGuardTest} fails when a source
 * of orders does not say how one without a visit is billed.
 */
public interface OrderChargeSource extends VisitChargeSource {

    /** The order, when it is this hospital's and was carried out; empty otherwise. */
    Optional<ServedOrder> servedOrder(UUID orderId, UUID hospitalId);

    /**
     * The line of this hospital's order, priced as a visit's would be ({@code pricing} names no visit); empty when it
     * names nothing to bill, or is another hospital's.
     */
    Optional<VisitCharge> chargeOf(UUID orderId, UUID hospitalId, Visit pricing);

    /**
     * The hospital's orders carried out that no checkout bills (no visit, a visit that ended unseen, or an order placed
     * after its visit was closed), with no live invoice line and not set aside; the latest first.
     */
    Page<ServedOrder> unbilled(UUID hospitalId, Pageable page);

    /**
     * An order carried out.
     *
     * @param orderedAt       when it entered the visit's bill at the earliest, compared with the visit's checkout
     * @param servedAt        when it was carried out: the day its price is read for
     * @param clinicianUserId who ordered it, the first choice to own the line; null when unknown
     * @param label           its name as the hospital wrote it, or null when {@code labelCode} words it
     * @param labelCode       the message key of its name, or null
     */
    record ServedOrder(UUID orderId, UUID patientId, String patientName, UUID visitId, LocalDateTime orderedAt,
                       LocalDateTime servedAt, UUID clinicianUserId, String label, String labelCode) {
    }
}
