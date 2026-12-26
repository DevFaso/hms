package com.example.hms.service.watch;

import java.util.UUID;

/** What a data check reads of a record that breaks its rule: its id and its hospital's id. Nothing else, ever. */
public record WatchDataCheckRow(UUID recordId, UUID hospitalId) {
}
