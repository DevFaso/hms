package com.example.hms.service.billing;

import java.util.Optional;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.service.support.PlannedActs;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/** QA D972: each procedure order of the visit not cancelled, priced by the service of the same name. */
@Component
@RequiredArgsConstructor
public class ProcedureOrderChargeSource implements OrderChargeSource {

    static final EnumSet<ProcedureOrderStatus> NOT_BILLED = EnumSet.of(ProcedureOrderStatus.CANCELLED);

    private final ProcedureOrderRepository procedureOrderRepository;

    @Override
    public BillableOrderType type() {
        return BillableOrderType.PROCEDURE_ORDER;
    }

    @Override
    public List<VisitCharge> charges(Visit visit) {
        List<VisitCharge> lines = new ArrayList<>();
        List<UUID> ids = procedureOrderRepository.findIdsByEncounterIdAndStatusNotIn(visit.encounter().getId(), NOT_BILLED);
        if (ids == null || ids.isEmpty()) {
            return lines;
        }
        for (ProcedureOrder order : procedureOrderRepository.findAllById(ids)) {
            if (!stillToCome(order, visit)) {
                lineOf(order, visit).ifPresent(lines::add);
            }
        }
        return lines;
    }

    @Override
    public Optional<ServedOrder> servedOrder(UUID orderId, UUID hospitalId) {
        return procedureOrderRepository.findById(orderId)
            .filter(order -> order.getStatus() == ProcedureOrderStatus.COMPLETED)
            .filter(order -> order.getHospital() != null && hospitalId.equals(order.getHospital().getId()))
            .map(ProcedureOrderChargeSource::served);
    }

    @Override
    public Optional<VisitCharge> chargeOf(UUID orderId, UUID hospitalId, Visit pricing) {
        return procedureOrderRepository.findById(orderId)
            .filter(order -> order.getHospital() != null && hospitalId.equals(order.getHospital().getId()))
            .flatMap(order -> lineOf(order, pricing));
    }

    @Override
    public Page<ServedOrder> unbilled(UUID hospitalId, Pageable page) {
        return procedureOrderRepository.findUnbilled(hospitalId, type().name(), page)
            .map(ProcedureOrderChargeSource::served);
    }

    /** Review of #1767: planned for a day after the checkout and not started: billed when it is carried out. */
    private static boolean stillToCome(ProcedureOrder order, Visit visit) {
        return order.getStatus() != ProcedureOrderStatus.IN_PROGRESS
            && order.getStatus() != ProcedureOrderStatus.COMPLETED
            && PlannedActs.onALaterDay(order.getScheduledDatetime(), visit.checkedOutAt(), order.getHospital());
    }

    /** The day it was planned for, when later, is what the checkout compared it with. */
    private static LocalDateTime enteredAt(ProcedureOrder order) {
        LocalDateTime planned = order.getScheduledDatetime();
        return planned != null && order.getOrderedAt() != null && planned.isAfter(order.getOrderedAt())
            ? planned : order.getOrderedAt();
    }

    private static ServedOrder served(ProcedureOrder order) {
        return new ServedOrder(order.getId(), order.getPatient().getId(), order.getPatient().getFullName(),
            order.getEncounter() != null ? order.getEncounter().getId() : null, enteredAt(order),
            order.getCompletedAt() != null ? order.getCompletedAt() : order.getOrderedAt(),
            order.getOrderingProvider() != null && order.getOrderingProvider().getUser() != null
                ? order.getOrderingProvider().getUser().getId() : null,
            order.getProcedureName(), null);
    }

    private static Optional<VisitCharge> lineOf(ProcedureOrder order, Visit visit) {
        String procedure = order.getProcedureName();
        if (procedure == null || procedure.isBlank()) {
            return Optional.empty();
        }
        // PR 3: the tariff linked to the order's code (else its name, folded the same way) first, else the
        // service of the same name.
        String code = order.getProcedureCode();
        String key = code != null && !code.isBlank() ? code : procedure;
        Optional<TariffResolver.Tariff> tariff = visit.tariff(PriceListLinkType.PROCEDURE_CODE, key);
        // Insurer claims plan PR 1 (V383): the line names its order, so a pre-authorisation recorded on
        // the line is kept with the act.
        return Optional.of(tariff.map(t -> VisitCharge.tariffed(t, ItemCategory.SERVICE, 1))
            .orElseGet(() -> VisitCharge.of(procedure, ItemCategory.SERVICE, 1, visit.prices().sameName(procedure)))
            .forOrder(order.getId(), null));
    }
}
