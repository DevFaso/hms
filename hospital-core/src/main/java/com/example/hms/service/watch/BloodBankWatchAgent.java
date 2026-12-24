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
 * Watches the blood stock, blood requests and transfusions. Of a transfusion it reads who hung the bag, who checked
 * it, and whether the bag and the patient are the request's, by their ids only.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class BloodBankWatchAgent extends WatchAgent {

    public BloodBankWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog, WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.BLOOD_BANK;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        return findings.transfusionsWithoutTheirSafeguards(from, to).stream()
            .map(given -> new WatchSignal(WatchRule.TRANSFUSION_WITHOUT_SAFEGUARD, WatchFunction.TRANSFUSIONS, null, false,
                null, null, given.id(), null, given.at()))
            .toList();
    }
}
