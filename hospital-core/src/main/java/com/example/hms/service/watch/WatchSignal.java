package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;

import java.time.LocalDateTime;
import java.util.UUID;

/** What a watch agent reports to the main agent. {@code pairedWithId}: the payment a duplicate repeats. */
public record WatchSignal(WatchRule rule, WatchFunction function, String method, boolean readsOnly, String route,
                          Integer responseCode, UUID referenceId, UUID pairedWithId, LocalDateTime at) {
}
