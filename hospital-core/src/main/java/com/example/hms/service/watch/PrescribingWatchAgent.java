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
 * Watches prescriptions, refills and the medicine checks. It reads when an order was signed and whether the signature
 * is whole, never what was prescribed or for whom.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class PrescribingWatchAgent extends WatchAgent {

    public PrescribingWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog,
                                 WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.PRESCRIBING;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        return findings.signedWithoutSignature(from, to).stream()
            .map(order -> new WatchSignal(WatchRule.SIGNED_WITHOUT_SIGNATURE, WatchFunction.PRESCRIPTIONS, null, false,
                null, null, order.id(), null, order.at()))
            .toList();
    }
}
