package com.example.hms.payload.dto.watch;

import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.enums.WatchSeverity;
import com.example.hms.model.platform.WatchFinding;

import java.time.LocalDateTime;
import java.util.UUID;

/** One finding as the console shows it. */
public record WatchFindingDTO(UUID id, Integer findingNumber, WatchAgentName agent, WatchFunction function,
                              WatchRule rule, WatchSeverity severity, WatchFindingStatus status, String httpMethod,
                              String route, Integer responseCode, UUID referenceId, int occurrences, int checks,
                              LocalDateTime firstSeenAt, LocalDateTime lastSeenAt, LocalDateTime decidedAt,
                              Integer fixedInPullRequest) {

    public static WatchFindingDTO of(WatchFinding finding) {
        return new WatchFindingDTO(finding.getId(), finding.getFindingNumber(), finding.getFunction().agent(),
            finding.getFunction(), finding.getRule(), finding.getSeverity(), finding.getStatus(), finding.getHttpMethod(),
            finding.getRoute(), finding.getResponseCode(), finding.getReferenceId(), finding.getOccurrences(),
            finding.getChecks(), finding.getFirstSeenAt(), finding.getLastSeenAt(), finding.getDecidedAt(),
            finding.getFixedInPullRequest());
    }
}
