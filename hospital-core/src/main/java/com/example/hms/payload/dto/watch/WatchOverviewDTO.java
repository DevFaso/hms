package com.example.hms.payload.dto.watch;

import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;

import java.time.LocalDateTime;
import java.util.List;

/**
 * What the live watch page shows.
 *
 * @param enabled   whether the agents run in this environment
 * @param since     when this server began counting; null when the agents are off
 * @param functions every watched function and how it stands
 * @param findings  the standing findings, then those decided on and seen in the last 24 hours
 * @param dataChecks every data check and what its last round found; one never read says so
 */
public record WatchOverviewDTO(boolean enabled, LocalDateTime since, List<FunctionState> functions,
                               List<WatchFindingDTO> findings, List<WatchDataCheckDTO> dataChecks) {

    /** How a function stands. WORKING is only said of a function somebody used today. */
    public enum State { WORKING, CHECKING, ISSUE, NOT_USED }

    public record FunctionState(WatchAgentName agent, WatchFunction function, State state, long usesToday) {
    }
}
