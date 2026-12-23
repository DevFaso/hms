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

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * QA R117: a patient is not discharged with urgent alerts nobody has acknowledged without somebody saying so. The
 * discharge screen lists them, and the discharge is made with an explicit confirmation. It warns and never blocks:
 * with the confirmation the discharge goes through, and the audit row of the discharge says it was given.
 *
 * <p>Every way a clinician closes a stay asks {@link #requireConfirmed} ({@code DischargeOpenAlertsGuardTest}). The
 * alerts themselves stay open on the escalation ladder: a discharge acknowledges nothing.
 */
@Component
@RequiredArgsConstructor
public class DischargeOpenAlerts {

    public static final String FIELD_CONFIRM = "confirmOpenAlerts";
    static final String CONFIRM_KEY = "admission.discharge.openAlerts";

    private final ObstetricAlertEscalationRepository escalations;
    private final NotificationLocalizer localizer;

    /** The urgent alerts of the patient at the hospital that wait for an acknowledgement, the oldest first. */
    public List<DischargeOpenAlertDTO> openAt(UUID patientId, UUID hospitalId) {
        Locale locale = LocaleContextHolder.getLocale();
        return rows(patientId, hospitalId).stream().map(row -> new DischargeOpenAlertDTO(row.getId(),
            typeOf(row, locale), messageOf(row, locale),
            row.getFirstNoticeFiledAt() != null ? row.getFirstNoticeFiledAt() : row.getCreatedAt())).toList();
    }

    /**
     * Asks for the confirmation when alerts are open and it was not given.
     *
     * @return how many alerts are open: more than none only with the confirmation
     */
    public int requireConfirmed(UUID patientId, UUID hospitalId, Boolean confirmed) {
        int open = rows(patientId, hospitalId).size();
        if (open > 0 && !Boolean.TRUE.equals(confirmed)) {
            throw new FieldBusinessException(FIELD_CONFIRM, CONFIRM_KEY, open);
        }
        return open;
    }

    private List<ObstetricAlertEscalation> rows(UUID patientId, UUID hospitalId) {
        return patientId == null || hospitalId == null ? List.of()
            : escalations.findOpenOfPatient(hospitalId, patientId);
    }

    private String typeOf(ObstetricAlertEscalation row, Locale locale) {
        String key = ObstetricAlertEscalationWorker.typeLabelKey(row.getSourceType(), row.getAlertType());
        return key == null ? row.getTypeLabel() : localizer.render(key, List.of(), locale);
    }

    private String messageOf(ObstetricAlertEscalation row, Locale locale) {
        if (row.getAlertMessageKey() == null || row.getAlertMessageKey().isBlank()) {
            return row.getAlertMessage();
        }
        return localizer.render(row.getAlertMessageKey(),
            row.getAlertMessageArgs() == null ? List.of() : row.getAlertMessageArgs(), locale);
    }
}
