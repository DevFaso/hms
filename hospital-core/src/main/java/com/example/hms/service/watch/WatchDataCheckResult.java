package com.example.hms.service.watch;

import com.example.hms.enums.WatchDataCheck;

import java.time.LocalDateTime;
import java.util.List;

/**
 * What the last round of one data check found.
 *
 * @param ranAt  when it was read
 * @param failed the check itself could not be read: nothing is known, which is not « nothing found »
 * @param off    what the check reads is switched off in this environment, so it was not read
 * @param rows   the records that break the rule, {@link WatchDataCheck#cap()} at most
 * @param more   there are more than the cap
 */
public record WatchDataCheckResult(WatchDataCheck check, LocalDateTime ranAt, boolean failed, boolean off,
                                   List<WatchDataCheckRow> rows, boolean more) {
}
