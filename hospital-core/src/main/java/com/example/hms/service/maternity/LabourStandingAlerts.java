package com.example.hms.service.maternity;

import com.example.hms.model.labor.LaborAlert;
import com.example.hms.model.labor.LaborPartographEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which partograph alerts of a labour still stand, for the labour board.
 *
 * <p>No rule of its own. The alerts are the ones {@code LaborServiceImpl} stored on the entries when they were
 * charted, and whether one still stands is decided the way {@link ObstetricAlertCurrency} decides it for the
 * reminders (QA D605, D658): an alert stands until a later entry measured again every value the raising entry
 * measured for that alert type ({@link ObstetricAlertCurrency#partographValues},
 * {@link ObstetricAlertCurrency#remeasured}). That later entry then speaks for the type: its own alerts are judged
 * in their turn, and when it raised none the type is quiet. A later entry that left one of the values blank says
 * nothing; a type with no measurable value (the liquor, a catch-all) never closes on its own while the labour lasts.
 *
 * <p>The reminders apply the rule to URGENT alerts only, the board applies the same rule to every level. One alert
 * per code is kept, from the newest entry that raised it.
 */
public final class LabourStandingAlerts {

    /** A standing alert and the entry that raised it. */
    public record Standing(LaborAlert alert, LaborPartographEntry entry) {
    }

    private LabourStandingAlerts() {
    }

    /**
     * @param entries one episode's entries, oldest first
     * @return the alerts that still stand, most severe first, then the newest observation first
     */
    public static List<Standing> of(List<LaborPartographEntry> entries) {
        Map<String, Standing> byCode = new LinkedHashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            LaborPartographEntry entry = entries.get(i);
            for (LaborAlert alert : entry.getAlerts()) {
                if (alert == null || alert.getType() == null || alert.getSeverity() == null
                    || supersededLater(alert, entry, entries.subList(i + 1, entries.size()))) {
                    continue;
                }
                // Oldest first: a newer entry's alert of the same code replaces the older one.
                byCode.put(alert.getCode() != null ? alert.getCode() : alert.getType().name(),
                    new Standing(alert, entry));
            }
        }
        List<Standing> standing = new ArrayList<>(byCode.values());
        standing.sort(Comparator
            .comparing((Standing s) -> s.alert().getSeverity(), Comparator.reverseOrder())
            .thenComparing(s -> s.entry().getObservationTime(), Comparator.nullsLast(Comparator.reverseOrder())));
        return standing;
    }

    private static boolean supersededLater(LaborAlert alert, LaborPartographEntry source,
                                           List<LaborPartographEntry> after) {
        if (source.getObservationTime() == null) {
            // As for the reminders: a source that cannot be placed in time keeps its alert standing.
            return false;
        }
        String type = alert.getType().name();
        List<Object> measuredBefore = ObstetricAlertCurrency.partographValues(type, source);
        return after.stream()
            .filter(later -> later.getObservationTime() != null
                && later.getObservationTime().isAfter(source.getObservationTime()))
            .anyMatch(later -> ObstetricAlertCurrency.remeasured(measuredBefore,
                ObstetricAlertCurrency.partographValues(type, later)));
    }
}
