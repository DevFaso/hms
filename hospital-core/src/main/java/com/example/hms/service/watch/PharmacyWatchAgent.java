package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.FillRow;
import com.example.hms.repository.watch.WatchFindingRepository.MovementRow;
import com.example.hms.utility.ElapsedTime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Watches dispensing, stock and pharmacy sales. */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class PharmacyWatchAgent extends WatchAgent {

    /** A fill and its stock movement are written in one transaction; the movement carries no link to the fill. */
    static final Duration SAME_ACTION = Duration.ofSeconds(30);
    /** Two walk-in customers can pay the same price in turn, but nobody enters a second sale this fast. */
    static final Duration SAME_COUNTER_SALE = Duration.ofSeconds(5);

    public PharmacyWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog,
                              WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.PHARMACY;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        List<WatchSignal> signals = new ArrayList<>(fillsWithoutMovement(from, to));
        signals.addAll(duplicatePayments(WatchFunction.PHARMACY_SALES, findings.pharmacyPayments(from, to), DOUBLE_CLICK));
        signals.addAll(duplicatePayments(WatchFunction.PHARMACY_SALES, findings.counterSales(from, to), SAME_COUNTER_SALE));
        return signals;
    }

    private List<WatchSignal> fillsWithoutMovement(LocalDateTime from, LocalDateTime to) {
        List<FillRow> fills = findings.fillsFromStock(from, to);
        if (fills.isEmpty()) {
            return List.of();
        }
        Set<UUID> lots = fills.stream().map(FillRow::lotId).collect(Collectors.toSet());
        List<MovementRow> movements = findings.dispenseMovements(lots, from.minus(SAME_ACTION), to.plus(SAME_ACTION));
        return fills.stream()
            .filter(fill -> movements.stream().noneMatch(movement -> movement.lotId().equals(fill.lotId())
                && ElapsedTime.between(movement.createdAt(), fill.createdAt()).abs().compareTo(SAME_ACTION) <= 0))
            .map(fill -> new WatchSignal(WatchRule.DISPENSE_WITHOUT_STOCK_MOVEMENT, WatchFunction.DISPENSING, null, false,
                null, null, fill.id(), null, fill.createdAt()))
            .toList();
    }
}
