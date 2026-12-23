package com.example.hms.service.escalation;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.mapper.InBasketMapper;
import com.example.hms.model.CriticalResultIncident;
import com.example.hms.model.InBasketItem;
import com.example.hms.model.Patient;
import com.example.hms.model.UrgentAlertIncident;
import com.example.hms.model.User;
import com.example.hms.model.labor.ObstetricAlertEscalation;
import com.example.hms.payload.dto.clinical.InBasketItemDTO;
import com.example.hms.payload.dto.clinical.UrgentAlertIncidentDTO;
import com.example.hms.payload.dto.clinical.UrgentAlertPatientMarkDTO;
import com.example.hms.payload.dto.clinical.UrgentAlertsMineDTO;
import com.example.hms.repository.CriticalResultIncidentRepository;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.ObstetricAlertEscalationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UrgentAlertIncidentRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.maternity.ObstetricAlertEscalationWorker;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * QA D4100, D4101, D4102 (r81): what the escalation ladder is waiting on, read where staff look first. The ladder
 * itself worked (steps, incident, acknowledgement), but the screens hid it: a dashboard said « 0 alertes » beside
 * twenty unread urgent items, the patient's row and bed carried no mark, and the incident the last step opens
 * could be read by nobody.
 *
 * <p>Every read is of ONE hospital, the caller's acting one, and is bounded by the alert's own hospital column.
 * <ul>
 *   <li>{@link #mine}: the reader's own alerts to acknowledge, and those she documented that still wait.</li>
 *   <li>{@link #patientMarks}: per patient, how many alerts wait and since when. No clinical text.</li>
 *   <li>{@link #incidents}: the register of unresolved alerts. A hospital administrator reads when, how long,
 *       which kind of record, the steps taken, who acknowledged and when it closed, and never the patient: the
 *       administrator is off the chart. The médecin-chef reads the same with the patient.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class UrgentAlertOverviewService {

    /** The register shows every open incident, and the closed ones of this many days. */
    static final int REGISTER_DAYS = 30;
    /** The label of the kind of record behind an incident: {@code urgentIncident.source.<SOURCE>}. */
    public static final String SOURCE_LABEL_PREFIX = "urgentIncident.source.";
    /** The register's source of a critical laboratory result (its own incident table, the same ladder). */
    public static final String SOURCE_LAB_RESULT = "LAB_RESULT";
    static final String REFUSAL_KEY = "urgentIncident.readers";

    /**
     * QA R117: the urgent items that are not alerts of the escalation table and wait on the reader all the same: an
     * emergency blood request, for the blood bank, and a critical imaging finding, for the clinicians told of it.
     */
    static final Set<String> DIRECT_REFERENCE_TYPES = Set.of(
        com.example.hms.service.transfusion.BloodBankNotices.EMERGENCY_REFERENCE_TYPE,
        com.example.hms.service.ImagingCriticalNotificationService.IN_BASKET_REFERENCE_TYPE);

    /** Every source a line of the register may name: each has its label in every language. */
    public static final List<String> REGISTER_SOURCES = registerSources();

    private static List<String> registerSources() {
        List<String> sources = new ArrayList<>(
            com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_TYPES);
        sources.add(UrgentAlertIncident.SOURCE_URGENT_ALERT);
        sources.add(UrgentAlertIncident.SOURCE_IMAGING_REPORT);
        sources.add(UrgentAlertIncident.SOURCE_PRO_RESPONSE);
        sources.add(SOURCE_LAB_RESULT);
        return List.copyOf(sources);
    }

    private final ObstetricAlertEscalationRepository escalations;
    private final InBasketItemRepository inBasketItems;
    private final UrgentAlertIncidentRepository incidents;
    private final CriticalResultIncidentRepository labIncidents;
    private final PatientRepository patients;
    private final UserRepository users;
    private final UrgentEscalationSupport ladder;
    private final InBasketMapper inBasketMapper;
    private final MessageSource messageSource;
    private final Clock clock;
    /** QA D4901: the records behind the lines whose alert is not on the escalation table. */
    private final UrgentIncidentOrigins origins;

    /** The reader's urgent alerts at the hospital: those to acknowledge, and those she documented. */
    @Transactional(readOnly = true)
    public UrgentAlertsMineDTO mine(UUID userId, UUID hospitalId) {
        if (userId == null || hospitalId == null) {
            return new UrgentAlertsMineDTO(0, 0, null, List.of());
        }
        List<InBasketItem> open = new ArrayList<>(inBasketItems.findOpenUrgentAlertItems(userId, hospitalId,
            ObstetricAlertEscalationWorker.REFERENCE_TYPE));
        open.addAll(inBasketItems.findOpenItemsOfTypes(userId, hospitalId, DIRECT_REFERENCE_TYPES));
        List<ObstetricAlertEscalation> documented = escalations.findOpenDocumentedBy(hospitalId, userId);
        LocalDateTime oldest = null;
        // QA D4907 (r82): an alert waits from its first notice, not from when the reader's own copy was filed (the
        // médecin-chef's copy is half an hour younger than the alert): « la plus ancienne attend depuis 19 min »
        // stood for an alert raised 37 minutes before.
        Set<UUID> alertIds = new LinkedHashSet<>();
        open.stream().map(InBasketItem::getReferenceId).filter(Objects::nonNull).forEach(alertIds::add);
        Map<UUID, LocalDateTime> raisedAt = new HashMap<>();
        for (ObstetricAlertEscalation row : escalations.findAllById(alertIds)) {
            if (hospitalId.equals(row.getHospitalId()) && row.getFirstNoticeFiledAt() != null) {
                raisedAt.put(row.getId(), row.getFirstNoticeFiledAt());
            }
        }
        for (InBasketItem item : open) {
            oldest = earlier(oldest, raisedAt.getOrDefault(item.getReferenceId(), item.getCreatedAt()));
        }
        for (ObstetricAlertEscalation row : documented) {
            oldest = earlier(oldest, row.getFirstNoticeFiledAt());
        }
        List<InBasketItemDTO> items = open.stream().map(inBasketMapper::toDto).toList();
        return new UrgentAlertsMineDTO(open.size(), documented.size(), oldest, items);
    }

    private static LocalDateTime earlier(LocalDateTime a, LocalDateTime b) {
        if (a == null) {
            return b;
        }
        return b != null && b.isBefore(a) ? b : a;
    }

    /** Per patient of the hospital with an alert nobody has acknowledged: how many, and the oldest. */
    @Transactional(readOnly = true)
    public List<UrgentAlertPatientMarkDTO> patientMarks(UUID hospitalId) {
        if (hospitalId == null) {
            return List.of();
        }
        List<UrgentAlertPatientMarkDTO> marks = new ArrayList<>();
        for (Object[] row : escalations.findOpenPatientMarks(hospitalId)) {
            marks.add(new UrgentAlertPatientMarkDTO((UUID) row[0], ((Number) row[1]).longValue(),
                (LocalDateTime) row[2]));
        }
        return marks;
    }

    /**
     * QA D6007 (r94): whether the caller reads the register at the acting hospital, so the menu offers it only to
     * those it opens for: the hospital administrator, and among the doctors the médecin-chef only.
     */
    @Transactional(readOnly = true)
    public boolean canReadRegister(UUID userId, UUID hospitalId, boolean administrator, boolean doctor) {
        return hospitalId != null && (administrator || (doctor && isMedicalLead(userId, hospitalId)));
    }

    /**
     * The register of unresolved urgent alerts of the hospital, the newest first.
     *
     * @param administrator the caller holds the hospital administrator's role there
     * @param doctor        the caller holds a doctor's role there; only the médecin-chef among them reads it
     */
    @Transactional(readOnly = true)
    public List<UrgentAlertIncidentDTO> incidents(UUID userId, UUID hospitalId, boolean administrator,
                                                  boolean doctor) {
        boolean lead = doctor && isMedicalLead(userId, hospitalId);
        if (hospitalId == null || (!administrator && !lead)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve(REFUSAL_KEY));
        }
        Locale locale = LocaleContextHolder.getLocale();
        LocalDateTime since = LocalDateTime.now(clock).minusDays(REGISTER_DAYS);
        List<UrgentAlertIncident> register = incidents.findRegister(hospitalId, since);
        Map<UUID, ObstetricAlertEscalation> rows = new HashMap<>();
        Set<UUID> alertIds = new LinkedHashSet<>();
        Set<UUID> userIds = new LinkedHashSet<>();
        for (UrgentAlertIncident incident : register) {
            if (UrgentAlertIncident.SOURCE_URGENT_ALERT.equals(incident.getSourceType())) {
                alertIds.add(incident.getSourceId());
            }
            if (incident.getResolvedByUserId() != null) {
                userIds.add(incident.getResolvedByUserId());
            }
        }
        for (ObstetricAlertEscalation row : escalations.findAllById(alertIds)) {
            // The hospital of the row itself, never only the incident's: nothing of another hospital is described.
            if (hospitalId.equals(row.getHospitalId())) {
                rows.put(row.getId(), row);
            }
        }
        Map<UUID, String> names = new HashMap<>();
        for (User user : users.findAllById(userIds)) {
            names.put(user.getId(), UrgentAlertReaders.displayName(user));
        }
        Map<UUID, String> patientNames = new HashMap<>();
        if (lead) {
            for (ObstetricAlertEscalation row : rows.values()) {
                patientNames.computeIfAbsent(row.getPatientId(), id -> patients.findByIdUnscoped(id)
                    .map(Patient::getFullName).orElse(null));
            }
        }
        List<UrgentAlertIncidentDTO> lines = new ArrayList<>();
        Map<String, String> caseKeys = new HashMap<>();
        for (UrgentAlertIncident incident : register) {
            ObstetricAlertEscalation row = rows.get(incident.getSourceId());
            String source = row != null ? row.getSourceType() : incident.getSourceType();
            // QA D4901 (r82): a line whose alert lives on its own record (a critical imaging finding, a critical
            // questionnaire answer) reads its patient and its steps there, as the ladder's alerts do on their row.
            UrgentIncidentOrigins.Origin origin = row != null ? originOf(row, patientNames)
                : origins.of(incident.getSourceType(), incident.getSourceId(), hospitalId).orElse(null);
            lines.add(line(incident.getId(), caseKey(caseKeys, incident.getId(), origin, incident.getOpenedAt()),
                source, locale, lead, origin, new Outcome(incident.getOpenedAt(), incident.getMinutesUnacknowledged(),
                    incident.getRecipientsTold(),
                    incident.getResolvedByUserId() == null ? null : names.get(incident.getResolvedByUserId()),
                    incident.getResolvedAt(), incident.getResolution())));
        }
        for (CriticalResultIncident incident : labIncidents.findRegister(hospitalId, since)) {
            UrgentIncidentOrigins.Origin origin = origins.ofLabResult(incident.getLabResultId(), hospitalId).orElse(null);
            lines.add(line(incident.getId(), caseKey(caseKeys, incident.getId(), origin, incident.getOpenedAt()),
                SOURCE_LAB_RESULT, locale, lead, origin, new Outcome(incident.getOpenedAt(),
                    incident.getMinutesUnacknowledged(), incident.getRecipientsTold(), incident.getResolvedByDisplay(),
                    incident.getResolvedAt(), incident.getResolution())));
        }
        lines.sort(Comparator.comparing(UrgentAlertIncidentDTO::openedAt,
            Comparator.nullsLast(Comparator.reverseOrder())));
        return lines;
    }

    /** The row of a ladder alert as a register origin: its patient (named for the médecin-chef only) and steps. */
    private static UrgentIncidentOrigins.Origin originOf(ObstetricAlertEscalation row, Map<UUID, String> patientNames) {
        return new UrgentIncidentOrigins.Origin(row.getPatientId(), patientNames.get(row.getPatientId()),
            row.getFirstNoticeFiledAt(), Integer.valueOf(row.getEscalationLevel()), row.getLastEscalationAt());
    }

    /**
     * One case per patient and day, keyed by the id of the first incident of the case in this register: an
     * administrator reads which lines belong together, never whose they are. Review of #1393 (F3): the key is never
     * derived from the patient, so nothing outside the server can recompute it.
     */
    private static String caseKey(Map<String, String> caseKeys, UUID incidentId, UrgentIncidentOrigins.Origin origin,
                                  LocalDateTime openedAt) {
        if (origin == null || origin.patientId() == null || openedAt == null) {
            return incidentId.toString();
        }
        return caseKeys.computeIfAbsent(origin.patientId() + ":" + openedAt.toLocalDate(), group -> incidentId.toString());
    }

    /** What the incident itself holds: when it opened, how long and to how many, and how it ended. */
    private record Outcome(LocalDateTime openedAt, int minutes, int told, String acknowledgedBy,
                           LocalDateTime closedAt, String resolution) {
    }

    /** A line of the register; the patient only for the médecin-chef, never for an administrator. */
    private UrgentAlertIncidentDTO line(UUID id, String caseKey, String source, Locale locale, boolean lead,
                                        UrgentIncidentOrigins.Origin origin, Outcome outcome) {
        UUID patientId = lead && origin != null ? origin.patientId() : null;
        return new UrgentAlertIncidentDTO(id, caseKey, source, sourceLabel(source, locale), patientId,
            patientId == null ? null : origin.patientName(), origin == null ? null : origin.raisedAt(),
            outcome.openedAt(), outcome.minutes(), outcome.told(), origin == null ? null : origin.stepsTaken(),
            origin == null ? null : origin.lastStepAt(), outcome.acknowledgedBy(), outcome.closedAt(),
            outcome.resolution());
    }

    private String sourceLabel(String source, Locale locale) {
        return messageSource.getMessage(SOURCE_LABEL_PREFIX + source, null, source, locale);
    }

    /** The médecin-chef of the hospital, as the ladder names that person for its own second step. */
    private boolean isMedicalLead(UUID userId, UUID hospitalId) {
        if (userId == null || hospitalId == null) {
            return false;
        }
        String username = users.findById(userId).map(User::getUsername).orElse(null);
        return username != null && ladder.medicalLead(hospitalId).stream()
            .filter(Objects::nonNull).anyMatch(lead -> lead.equalsIgnoreCase(username));
    }
}
