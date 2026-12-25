package com.example.hms.service.watch;

import com.example.hms.enums.WatchDataCheck;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO.HospitalRecords;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO.State;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** How every data check stands, for the watch page: every check is listed, read or not. */
final class WatchDataCheckStates {

    private WatchDataCheckStates() {
    }

    /** {@code runner}: null where no round runs on this server; every check is then « not run ». */
    static List<WatchDataCheckDTO> of(WatchDataCheckRunner runner) {
        Map<WatchDataCheck, WatchDataCheckResult> results = new EnumMap<>(WatchDataCheck.class);
        LocalDateTime staleBefore = null;
        if (runner != null) {
            runner.results().forEach(result -> results.put(result.check(), result));
            staleBefore = runner.staleBefore();
        }
        List<WatchDataCheckDTO> states = new ArrayList<>();
        for (WatchDataCheck check : WatchDataCheck.values()) {
            states.add(of(check, results.get(check), staleBefore));
        }
        return states;
    }

    private static WatchDataCheckDTO of(WatchDataCheck check, WatchDataCheckResult result, LocalDateTime staleBefore) {
        if (result == null || result.ranAt().isBefore(staleBefore)) {
            // Read too long ago is not read: what it found then says nothing of now.
            return new WatchDataCheckDTO(check, check.agent(), State.NOT_RUN, result == null ? null : result.ranAt(), 0,
                false, List.of());
        }
        if (result.failed() || result.off()) {
            return new WatchDataCheckDTO(check, check.agent(), result.off() ? State.OFF : State.FAILED, result.ranAt(), 0,
                false, List.of());
        }
        Map<UUID, List<UUID>> byHospital = new LinkedHashMap<>();
        for (WatchDataCheckRow row : result.rows()) {
            byHospital.computeIfAbsent(row.hospitalId(), hospital -> new ArrayList<>()).add(row.recordId());
        }
        List<HospitalRecords> hospitals = new ArrayList<>();
        byHospital.forEach((hospital, records) ->
            hospitals.add(new HospitalRecords(hospital, records.size(), List.copyOf(records))));
        State found = check.kind() == WatchDataCheck.Kind.INFORMATION ? State.NOTED : State.FOUND;
        return new WatchDataCheckDTO(check, check.agent(), result.rows().isEmpty() ? State.CLEAN : found,
            result.ranAt(), result.rows().size(), result.more(), List.copyOf(hospitals));
    }
}
