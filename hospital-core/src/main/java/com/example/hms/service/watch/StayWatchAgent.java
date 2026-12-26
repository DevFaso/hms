package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.repository.watch.WatchFindingRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Watches admissions, discharges and transfers. Of a stay it reads its status and whether it still holds a bed,
 * never the patient, the reason or the notes.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class StayWatchAgent extends WatchAgent {

    public StayWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog, WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.STAYS;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        // Whenever the stay was closed: a bed is held until somebody finds it, and the open bed stays are few.
        return findings.closedStaysHoldingABed().stream()
            .map(stay -> new WatchSignal(WatchRule.CLOSED_STAY_HOLDS_BED, WatchFunction.DISCHARGES, null, false,
                null, null, stay.id(), null, stay.at()))
            .toList();
    }
}
