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
 * Watches lab orders, lab results and the bench. Of a result it reads when it was released, whether it is flagged
 * critical and whether its alert was written, never the test, the value or the patient.
 */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class LabWatchAgent extends WatchAgent {

    public LabWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog, WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.LAB;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        return findings.criticalResultsWithoutAlert(from, to).stream()
            .map(result -> new WatchSignal(WatchRule.CRITICAL_RESULT_WITHOUT_ALERT, WatchFunction.LAB_RESULTS, null, false,
                null, null, result.id(), null, result.at()))
            .toList();
    }
}
