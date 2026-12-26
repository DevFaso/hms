package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.labor.ObstetricAlertEscalation;
import com.example.hms.payload.dto.discharge.DischargeOpenAlertDTO;
import com.example.hms.repository.ObstetricAlertEscalationRepository;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.maternity.ObstetricAlertEscalationWorker;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * QA R117: a patient is not discharged with urgent alerts nobody has acknowledged without somebody saying so. The
 * discharge screen lists them, and the discharge names the ones it showed and the clinician confirmed. It warns and
 * never blocks: once every alert open now is confirmed the discharge goes through, and its audit row says which.
 *
 * <p>Every way a clinician closes a stay asks {@link #requireConfirmed} ({@code DischargeOpenAlertsGuardTest}). The
 * alerts themselves stay open on the escalation ladder: a discharge acknowledges nothing.
 */
@Component
@RequiredArgsConstructor
public class DischargeOpenAlerts {

    public static final String FIELD_CONFIRM = "confirmedOpenAlerts";
    static final String CONFIRM_KEY = "admission.discharge.openAlerts";
    /** Some alerts were confirmed, and another one, or a worse reading of one, came after the list was read. */
    static final String CHANGED_KEY = "admission.discharge.openAlertsChanged";

    private final ObstetricAlertEscalationRepository escalations;
    private final NotificationLocalizer localizer;

    /**
     * The urgent alerts of the patient at the hospital that wait for an acknowledgement, the newest first.
     *
     * <p>Re-test of R117 (F4): the oldest came first, so the alert raised since the reader last looked, the one a
     * refused discharge is about, was the last of the list. Every alert here is of the one urgent class (the
     * escalation ladder holds no other), so there is no grade to order by: among alerts raised at the same time,
     * the one that has climbed the ladder furthest comes first.
     */
    public List<DischargeOpenAlertDTO> openAt(UUID patientId, UUID hospitalId) {
        Locale locale = LocaleContextHolder.getLocale();
        return rows(patientId, hospitalId).stream()
            .sorted(java.util.Comparator.comparing(DischargeOpenAlerts::raisedAt,
                    java.util.Comparator.nullsLast(java.util.Comparator.<java.time.LocalDateTime>reverseOrder()))
                .thenComparing(java.util.Comparator.comparing(ObstetricAlertEscalation::getEscalationLevel).reversed()))
            .map(row -> new DischargeOpenAlertDTO(keyOf(row), typeOf(row, locale), messageOf(row, locale), raisedAt(row)))
            .toList();
    }

    private static java.time.LocalDateTime raisedAt(ObstetricAlertEscalation row) {
        return row.getFirstNoticeFiledAt() != null ? row.getFirstNoticeFiledAt() : row.getCreatedAt();
    }

    /**
     * Asks for the confirmation of every alert open now. One the clinician was not shown refuses the discharge, on
     * {@link #FIELD_CONFIRM}, and the screen reads the list again.
     *
     * @param shown the keys ({@link DischargeOpenAlertDTO#key()}) of the alerts shown and confirmed
     * @return the keys of the open alerts, every one of them shown and confirmed
     */
    public List<String> requireConfirmed(UUID patientId, UUID hospitalId, Collection<String> shown) {
        List<String> open = rows(patientId, hospitalId).stream().map(DischargeOpenAlerts::keyOf).toList();
        long unseen = open.stream().filter(key -> shown == null || !shown.contains(key)).count();
        if (unseen > 0) {
            boolean noneShown = shown == null || shown.isEmpty();
            throw new FieldBusinessException(FIELD_CONFIRM, noneShown ? CONFIRM_KEY : CHANGED_KEY, unseen);
        }
        return open;
    }

    /**
     * The alert and the reading it rests on: a worse reading is written on the open row
     * ({@code ObstetricAlertEscalationWorker.worsened}), so the row's id alone would confirm a value nobody saw.
     */
    private static String keyOf(ObstetricAlertEscalation row) {
        return row.getId() + ":" + row.getSourceId();
    }

    private List<ObstetricAlertEscalation> rows(UUID patientId, UUID hospitalId) {
        return patientId == null || hospitalId == null ? List.of()
            : escalations.findOpenOfPatient(hospitalId, patientId);
    }

    private String typeOf(ObstetricAlertEscalation row, Locale locale) {
        String key = ObstetricAlertEscalationWorker.typeLabelKey(row.getSourceType(), row.getAlertType());
        return asHeading(key == null ? row.getTypeLabel() : localizer.render(key, List.of(), locale), locale);
    }

    /**
     * QA R117 RT-F-03: an alert's type is worded to follow « Alerte : » inside a sentence, so it starts in
     * lower case (« rythme cardiaque fœtal »). Here it stands alone as the heading of a list entry, so its
     * first letter is a capital; the rest is left as written (« NEWS2 »).
     */
    private static String asHeading(String label, Locale locale) {
        if (label == null || label.isEmpty()) {
            return label;
        }
        int end = label.offsetByCodePoints(0, 1);
        return label.substring(0, end).toUpperCase(locale) + label.substring(end);
    }

    private String messageOf(ObstetricAlertEscalation row, Locale locale) {
        if (row.getAlertMessageKey() == null || row.getAlertMessageKey().isBlank()) {
            return row.getAlertMessage();
        }
        return localizer.render(row.getAlertMessageKey(),
            row.getAlertMessageArgs() == null ? List.of() : row.getAlertMessageArgs(), locale);
    }
}
