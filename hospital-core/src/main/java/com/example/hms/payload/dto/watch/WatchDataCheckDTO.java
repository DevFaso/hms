package com.example.hms.payload.dto.watch;

import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchDataCheck;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One data check as the watch page shows it: ids and counts only, never a name, a number to call or a typed text.
 *
 * @param state     NOT_RUN, FAILED and OFF (what it reads is switched off here) all mean that nothing is known, which the
 *                  page never shows as « nothing found »
 * @param ranAt     when it was last read; null when never
 * @param found     how many records break the rule (or, NOTED, are listed for information), the cap at most
 * @param more      there are more than {@code found}
 * @param hospitals the records, by hospital
 */
public record WatchDataCheckDTO(WatchDataCheck check, WatchAgentName agent, State state, LocalDateTime ranAt, int found,
                                boolean more, List<HospitalRecords> hospitals) {

    /** NOTED: records an information check lists. They are not wrong, and the page never counts them as wrong. */
    public enum State { NOT_RUN, FAILED, OFF, CLEAN, FOUND, NOTED }

    /** {@code hospitalId}: null for a record that belongs to no hospital. */
    public record HospitalRecords(UUID hospitalId, int count, List<UUID> recordIds) {
    }
}
