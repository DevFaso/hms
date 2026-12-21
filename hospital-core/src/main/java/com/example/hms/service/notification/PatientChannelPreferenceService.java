package com.example.hms.service.notification;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.NotificationChannel;
import com.example.hms.enums.NotificationType;
import com.example.hms.enums.PatientNotificationEvent;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.NotificationPreference;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.portal.NotificationPreferenceDTO;
import com.example.hms.payload.dto.portal.NotificationPreferenceUpdateDTO;
import com.example.hms.repository.NotificationPreferenceRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.AuditEventLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * QA D2203: the desk records a patient's channel choices (SMS and e-mail, per kind of notice) on the patient's
 * record. The same rows the patient sets in the portal ({@code notification_preferences}, keyed by the patient's
 * account, which every patient has, activated or not) and the same rule {@link PatientChannelConsent} applies to
 * every send: an explicit disabled row turns the channel off, no row means on.
 *
 * <p>Only what a sender reads is offered ({@link #DESK_TYPES} x {@link #DESK_CHANNELS}); the in-app bell stays the
 * patient's own choice in the portal and is never touched here. The patient must be registered at the desk's
 * hospital (404 otherwise, as for the record). Every change is audited with the kinds and channels changed.
 *
 * <p>QA r73 D3702: an entry outside the desk's kinds and channels (the in-app bell above all) is refused with a
 * 400, never acknowledged with a 200 and silently dropped. QA r73 D3700: the recorder of each choice is shown
 * only as {@link ConsentRecorderLabels#forStaffViewer} allows for the desk's hospital.
 */
@Service
@RequiredArgsConstructor
public class PatientChannelPreferenceService {

    /** The kinds of notice a sender reads: exactly the preferences {@link PatientNotificationEvent} names. */
    public static final Set<NotificationType> DESK_TYPES = Arrays.stream(PatientNotificationEvent.values())
        .map(PatientNotificationEvent::preferenceType)
        .collect(Collectors.toCollection(() -> EnumSet.noneOf(NotificationType.class)));

    /** The channels the desk records: the two a patient without the app receives. */
    public static final Set<NotificationChannel> DESK_CHANNELS =
        EnumSet.of(NotificationChannel.SMS, NotificationChannel.EMAIL);

    private static final String PATIENT_NOT_FOUND = "patient.notFound";
    /** QA r73 D3702: the 400 for a kind or channel the desk does not record (the bell is the patient's own). */
    static final String NOT_RECORDABLE_KEY = "patientChannel.preferences.notRecordable";

    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final NotificationPreferenceRepository preferenceRepository;
    private final com.example.hms.repository.UserRepository userRepository;
    private final AuditEventLogService auditEventLogService;
    private final ConsentRecorderLabels recorderLabels;

    /** Every desk kind x channel, on unless the patient (or the desk) turned it off. */
    @Transactional(readOnly = true)
    public List<NotificationPreferenceDTO> read(UUID patientId, UUID hospitalId) {
        User account = accountAt(patientId, hospitalId);
        return matrix(stored(account.getId()), account.getId(), hospitalId);
    }

    /**
     * Records the desk's choices. Only desk kinds and channels may be sent: any other entry (the in-app bell, a
     * kind no sender reads) refuses the whole request with a 400 before anything is written. The other rows of
     * the account (the bell, anything else) are kept as they are.
     */
    @Transactional
    public List<NotificationPreferenceDTO> update(UUID patientId, UUID hospitalId,
                                                  List<NotificationPreferenceUpdateDTO> updates, UUID actorId) {
        if (actorId == null) throw new ResourceNotFoundException("user.notFound", actorId);
        User account = accountAt(patientId, hospitalId);
        // Only the desk's kinds and channels are recorded here. Anything else (the bell, a kind no sender
        // reads) is refused, never acknowledged and dropped: a 200 must mean the choice was recorded.
        List<NotificationPreferenceUpdateDTO> wanted = updates == null ? List.of() : updates;
        for (NotificationPreferenceUpdateDTO update : wanted) {
            if (update == null || !DESK_TYPES.contains(update.getNotificationType())
                    || !DESK_CHANNELS.contains(update.getChannel())) {
                throw new BusinessException(NOT_RECORDABLE_KEY);
            }
        }
        userRepository.lockForNotificationPreferences(account.getId())
            .orElseThrow(() -> new ResourceNotFoundException("user.notFound", account.getId()));
        Map<NotificationType, Map<NotificationChannel, NotificationPreference>> rows = stored(account.getId());
        List<NotificationPreference> toSave = new ArrayList<>();
        Set<String> changes = new LinkedHashSet<>();
        for (NotificationPreferenceUpdateDTO update : wanted) {
            boolean enabled = Boolean.TRUE.equals(update.getEnabled());
            NotificationPreference row = rows
                .computeIfAbsent(update.getNotificationType(), type -> new EnumMap<>(NotificationChannel.class))
                .get(update.getChannel());
            boolean current = row == null || row.isEnabled();
            if (current == enabled && row != null) {
                continue;
            }
            if (row == null) {
                row = NotificationPreference.builder().user(account).notificationType(update.getNotificationType())
                    .channel(update.getChannel()).build();
                rows.get(update.getNotificationType()).put(update.getChannel(), row);
            }
            row.recordChoice(enabled, actorId, java.time.LocalDateTime.now());
            toSave.add(row);
            if (current != enabled) {
                changes.add(NotificationPreferenceViews.change(update.getNotificationType(), update.getChannel(),
                    current, enabled));
            }
        }
        preferenceRepository.saveAll(toSave);
        if (!changes.isEmpty()) {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(actorId)
                .patientId(patientId)
                .hospitalId(hospitalId)
                .eventType(AuditEventType.PATIENT_CHANNEL_PREFERENCES_UPDATED)
                .status(AuditStatus.SUCCESS)
                .entityType("PATIENT")
                .resourceId(patientId.toString())
                .eventDescription("Patient channel choices recorded at the desk: " + String.join(", ", changes))
                .build());
        }
        return matrix(rows, account.getId(), hospitalId);
    }

    /**
     * The patient's account, when the patient holds an ACTIVE registration at the desk's hospital; 404 otherwise.
     * The choices are the account's, for every hospital: a desk whose registration of the patient was deactivated
     * neither reads nor changes them (review of #1729).
     */
    private User accountAt(UUID patientId, UUID hospitalId) {
        Patient patient = patientId == null ? null : patientRepository.findByIdUnscoped(patientId).orElse(null);
        if (patient == null || hospitalId == null || patient.getUser() == null
                || registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patientId, hospitalId).isEmpty()) {
            throw new ResourceNotFoundException(PATIENT_NOT_FOUND, patientId);
        }
        return patient.getUser();
    }

    private Map<NotificationType, Map<NotificationChannel, NotificationPreference>> stored(UUID userId) {
        Map<NotificationType, Map<NotificationChannel, NotificationPreference>> rows =
            new EnumMap<>(NotificationType.class);
        for (NotificationPreference row : preferenceRepository.findByUser_Id(userId)) {
            if (row.getNotificationType() != null && row.getChannel() != null) {
                rows.computeIfAbsent(row.getNotificationType(), type -> new EnumMap<>(NotificationChannel.class))
                    .putIfAbsent(row.getChannel(), row);
            }
        }
        return rows;
    }

    /** The desk matrix, each recorder labelled as the desk's hospital may see it (QA r73 D3700). */
    private List<NotificationPreferenceDTO> matrix(
            Map<NotificationType, Map<NotificationChannel, NotificationPreference>> rows, UUID accountId,
            UUID hospitalId) {
        List<NotificationPreference> cells = new ArrayList<>();
        rows.values().forEach(byChannel -> cells.addAll(byChannel.values()));
        ConsentRecorderLabels.Labels labels =
            recorderLabels.forStaffViewer(NotificationPreferenceViews.recorders(cells), hospitalId);
        List<NotificationPreferenceDTO> out = new ArrayList<>();
        DESK_TYPES.stream().sorted(Comparator.comparing(Enum::ordinal)).forEach(type -> DESK_CHANNELS.stream()
            .sorted(Comparator.comparing(Enum::ordinal))
            .forEach(channel -> out.add(NotificationPreferenceViews.of(type, channel,
                rows.getOrDefault(type, Map.of()).get(channel), accountId, labels))));
        return out;
    }
}
