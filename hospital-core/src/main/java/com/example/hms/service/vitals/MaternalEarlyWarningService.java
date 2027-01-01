package com.example.hms.service.vitals;

import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.OnCallSchedule;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.OnCallScheduleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.vitals.MaternalEarlyWarning.Score;
import com.example.hms.service.vitals.MaternalEarlyWarning.Tier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Policy 2026-11-20 (PROVISIONAL, pending a named obstetric clinician's sign-off): the maternal early
 * warning of a vital set, for whoever it applies to, and its escalation.
 *
 * <p><b>Who</b>: a woman the shared rule finds pregnant or within 42 days of a birth
 * ({@link News2Applicability}, which reads {@link SevereHypertension}'s scope: the record-access
 * policy decides which hospitals' obstetric records count). Nobody else gets a maternal score, and
 * for her NEWS2 is neither shown nor paged: this escalation replaces the NEWS2 page.
 *
 * <p><b>Paging</b> (one notification per person and per reading; the mapping of the chart's UK grades
 * to local roles is documented on {@link MaternalEarlyWarningRules.Escalation} and is provisional):
 * <ul>
 *   <li>low (0–1, no concern): nobody;</li>
 *   <li>low-medium (2–4): the recorder, the stay's responsible physician and the visit's clinician
 *       (the circle NEWS2 paged), the midwife in charge and the doctor; review within 30 minutes;</li>
 *   <li>medium (5–7): the same, and the senior doctor (the head of her department and the doctors on
 *       call; every doctor only when nobody is on the rota); review within 15 minutes;</li>
 *   <li>high (8 or more, or a RED add-on alert): the same as medium; immediate review.</li>
 * </ul>
 * A person another notice already reached for this very reading (the severe blood-pressure notice,
 * which carries the score and the level) is not paged a second time. Cool-down (30 minutes,
 * provisional): a page is withheld when she was paged at the same level or a higher one in that time;
 * a level above every recent page always goes through at once, and a RED add-on alert is never
 * withheld. QA D3304: a page at the medium level, the high level or for a RED alert is also filed as an
 * urgent obstetric alert to acknowledge (a CRITICAL in-basket item, with reminders), like a partograph alert.
 * Only the page is withheld: the score, the chart, the round and the recorder's on-screen
 * warning follow every reading, and that warning says the page was withheld.
 * It runs in the caller's transaction, like the NEWS2 escalation: if the vital set commits, so do its
 * notifications and the mark the cool-down reads; a notice that cannot be created never fails the set.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ProvisionalRule({ClinicalRuleSetKey.MATERNAL_EWS_ESCALATION, ClinicalRuleSetKey.MEWS_PAGE_COOL_DOWN})
public class MaternalEarlyWarningService {

    public static final String NOTIFICATION_TYPE = "MEWS_ESCALATION";

    static final String KEY_LOW_MEDIUM = "mews.escalation.lowMedium";
    static final String KEY_MEDIUM = "mews.escalation.medium";
    static final String KEY_HIGH = "mews.escalation.high";
    static final String KEY_RED = "mews.escalation.red";
    /** QA D3304: the in-basket item of a medium, high or red page: its title, its type label, its sentence. */
    static final String ITEM_TITLE_KEY = "maternalWarning.alert.notification";
    static final String ITEM_TYPE_PREFIX = "maternalWarning.alert.type.";
    static final String ITEM_MESSAGE_PREFIX = "maternalWarning.alert.msg.";
    public static final String ALERT_TYPE_MEDIUM = "MEWS_MEDIUM";
    public static final String ALERT_TYPE_HIGH = "MEWS_HIGH";
    public static final String ALERT_TYPE_RED = "MEWS_RED";
    /** The label of a CRADLE add-on alert, rendered in each reader's language. */
    public static final String ALERT_LABEL_PREFIX = "mews.alert.";

    private final MaternalEarlyWarningRules rules;
    private final News2Applicability applicability;
    private final News2EscalationService news2EscalationService;
    private final StaffRepository staffRepository;
    private final OnCallScheduleRepository onCallScheduleRepository;
    private final AdmissionRepository admissionRepository;
    private final NotificationService notificationService;
    private final Clock clock;

    public MaternalEarlyWarningRules rules() {
        return rules;
    }

    public boolean enabled() {
        return rules.isEnabled();
    }

    /**
     * The maternal warning of {@code vital} for {@code patient}, read at {@code hospitalId}; null when
     * she is not under the score at that reading (or the score is switched off). Queries the obstetric
     * record once.
     */
    public Score assess(Patient patient, UUID hospitalId, PatientVitalSign vital) {
        return assess(patient, hospitalId, vital, false);
    }

    /**
     * {@link #assess} for a write. With {@code accountForeignRecord}, a warning that is raised (a review
     * is due, or a CRADLE alert is lit) on another hospital's obstetric record is accounted in the reach
     * ledger; the caller passes false when the pressure warning of the same reading already accounted it.
     */
    public Score assess(Patient patient, UUID hospitalId, PatientVitalSign vital, boolean accountForeignRecord) {
        if (!rules.isEnabled() || patient == null || vital == null) {
            return null;
        }
        LocalDateTime at = vital.getRecordedAt() != null ? vital.getRecordedAt()
            : LocalDateTime.now(ZoneId.systemDefault());
        News2Applicability.Applicability known = applicability.applicabilityOf(patient, hospitalId, at);
        Score score = scoreFor(known, vital);
        if (accountForeignRecord && score != null && (score.needsEscalation() || !score.alerts().isEmpty())) {
            applicability.accountForeignRecord(patient.getId(), hospitalId, known);
        }
        return score;
    }

    /** The warning once the applicability is known (a chart read asks it once per day, not per row). */
    public Score scoreFor(News2Applicability.Applicability known, PatientVitalSign vital) {
        if (!rules.isEnabled() || known == null || vital == null
            || known.status() != News2Applicability.Status.OBSTETRIC) {
            return null;
        }
        LocalDateTime at = vital.getRecordedAt() != null ? vital.getRecordedAt()
            : LocalDateTime.now(ZoneId.systemDefault());
        return MaternalEarlyWarning.score(rules, vital,
            MaternalEarlyWarning.postBirthPulse(rules, known.birthAt(), at));
    }

    /**
     * The score as the chart reads it. A set with nothing to score (a weight alone) is left without one,
     * and the chart then says « NEWS2 non validé » as before.
     */
    public boolean describe(Score score, com.example.hms.payload.dto.PatientVitalSignResponseDTO dto) {
        if (score == null || dto == null || score.empty()) {
            return false;
        }
        dto.setMewsScore(score.total());
        dto.setMewsTier(score.responseTier().name());
        dto.setMewsComplete(score.complete());
        dto.setMewsMissing(score.missing().stream().map(Enum::name).toList());
        dto.setMewsConcerns(score.concerns().stream().map(Enum::name).toList());
        dto.setMewsAlerts(score.alerts().stream().map(Enum::name).toList());
        dto.setMewsReviewWithinMinutes(MaternalEarlyWarning.reviewWithinMinutes(rules, score.responseTier()));
        dto.setMewsPostBirthPulse(score.postBirthPulse());
        return true;
    }

    /** Policy 2026-11-20: the vital sets, read for the page cool-down (setter-injected; absent, no cool-down). */
    private com.example.hms.repository.PatientVitalSignRepository vitalSignRepository;

    @org.springframework.beans.factory.annotation.Autowired
    void setVitalSignRepository(com.example.hms.repository.PatientVitalSignRepository vitalSignRepository) {
        this.vitalSignRepository = vitalSignRepository;
    }

    /** What became of the page of one reading. The recorder is told exactly this, never more. */
    public enum PageStatus {
        /** A low level: no page is due. */
        NOT_DUE,
        /** Somebody was told of this level for this reading (the page, or the pressure notice that carries it). */
        SENT,
        /** The cool-down held the page back: the team was paged at this level or a higher one a moment ago. */
        WITHHELD,
        /** A page was due and reached nobody. */
        NOBODY
    }

    /** The outcome of {@link #page}: what became of the page, and who it reached. */
    public record Page(PageStatus status, Set<String> paged) {
        public Page {
            paged = paged == null ? Set.of() : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(paged));
        }
    }

    /** {@link #page}, for a caller that only needs to know who was paged. */
    public Set<String> escalate(PatientVitalSign saved, Score score, UUID patientId, UUID hospitalId,
                                String recorderUsername, String visitPhysicianUsername,
                                Collection<String> alreadyPaged) {
        return page(saved, score, patientId, hospitalId, recorderUsername, visitPhysicianUsername, alreadyPaged)
            .paged();
    }

    /**
     * Pages the level's circle, except anyone in {@code alreadyPaged} (reached by another notice for
     * this reading: the severe-pressure notice, which carries the score and the level). Nobody at the
     * low level, and nobody when she was already paged at this level or a higher one within the
     * cool-down (30 minutes; a level above every recent page goes through at once).
     *
     * <p><b>A RED add-on alert is never withheld</b> (review of #1241, round 2): a severe shock index or
     * a severe pressure is a new emergency whatever was paged before. On the vitals paths nothing else
     * pages for it; a high page of ten minutes ago must not silence it.
     *
     * <p>The reading that pages is marked with its level and the time, which is what the cool-down reads;
     * a reading received late or of uncertain time is never marked.
     */
    public Page page(PatientVitalSign saved, Score score, UUID patientId, UUID hospitalId,
                     String recorderUsername, String visitPhysicianUsername, Collection<String> alreadyPaged) {
        if (score == null || !score.needsEscalation() || patientId == null || hospitalId == null) {
            return new Page(PageStatus.NOT_DUE, Set.of());
        }
        if (!score.red() && pagedRecently(patientId, hospitalId, score.responseTier())) {
            return new Page(PageStatus.WITHHELD, Set.of());
        }
        Set<String> alreadyTold = lowerCased(alreadyPaged);
        boolean toldByAnotherNotice = !alreadyTold.isEmpty();
        Set<String> paged = notifyCircle(saved, score, alreadyTold,
            recipients(score.responseTier(), patientId, hospitalId, recorderUsername, visitPhysicianUsername));
        boolean told = toldByAnotherNotice || !paged.isEmpty();
        // Offline capture: a set received late, or of uncertain time, is told (its page says when it was
        // measured) but never starts or extends the cool-down: a reading taken now, minutes later, at this
        // level or a lower one, must still page. Only a current reading holds the next ones back.
        if (saved != null && told && News2EscalationService.lateMeasureTime(saved) == null) {
            saved.setMewsPagedTier(score.responseTier().name());
            saved.setMewsPagedAt(LocalDateTime.now(clock));
        }
        // QA D3304: only a page that went out. A page the cool-down held back returned above, so the 30 minutes
        // hold the item too, and a RED alert, never held, always files one.
        fileForAcknowledgement(saved, score, patientId, hospitalId);
        return new Page(told ? PageStatus.SENT : PageStatus.NOBODY, paged);
    }

    /** QA D3304: the obstetric alert escalation (setter-injected; absent, the page stays a bell notice). */
    private com.example.hms.service.maternity.ObstetricAlertEscalationService obstetricAlerts;
    private NotificationLocalizer localizer;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setObstetricAlerts(@org.springframework.context.annotation.Lazy
                            com.example.hms.service.maternity.ObstetricAlertEscalationService obstetricAlerts) {
        this.obstetricAlerts = obstetricAlerts;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLocalizer(NotificationLocalizer localizer) {
        this.localizer = localizer;
    }

    /**
     * QA D3304 (r70): a maternal warning paged from a ward vital set at the medium level (5 to 7), the high
     * level (8 or more) or for a RED add-on alert is also an urgent obstetric alert to ACKNOWLEDGE, like a
     * partograph or a post-partum alert of the same woman: a CRITICAL in-basket item for the doctors and
     * midwives on call (all of them when nobody is on the rota), and the reminders of
     * {@code ObstetricAlertEscalationService} until somebody other than the recorder acknowledges it. The
     * low-medium page (2 to 4, review within 30 minutes) stays a notice: it is not an urgent alert.
     *
     * <p>Filed after the commit of the vital set, never failing it. It follows the page: nothing here when
     * the cool-down withheld the page, always something for a RED alert.
     */
    private void fileForAcknowledgement(PatientVitalSign saved, Score score, UUID patientId, UUID hospitalId) {
        String alertType = alertTypeOf(score);
        if (obstetricAlerts == null || localizer == null || alertType == null || saved == null || saved.getId() == null) {
            return;
        }
        try {
            Locale staff = com.example.hms.service.i18n.NotificationLocales.STAFF;
            String name = saved.getPatient() == null ? null : saved.getPatient().getFullName();
            String patientName = name == null || name.isBlank()
                ? localizer.render("patient.fallback.generic", List.of(), staff) : name;
            Integer review = MaternalEarlyWarning.reviewWithinMinutes(rules, score.responseTier());
            Object red = score.alerts().stream().filter(a -> a.light() == MaternalEarlyWarning.Light.RED).findFirst()
                .<Object>map(a -> NotificationLocalizer.key(ALERT_LABEL_PREFIX + a.name())).orElse("");
            // {0} the score, {1} review within (min), {2} observations every (min), {3} the red alert.
            List<Object> messageArgs = NotificationLocalizer.storable(new Object[]{score.total(), review == null ? 0 : review,
                MaternalEarlyWarning.observationInterval(rules, score, java.time.Duration.ofHours(12)).toMinutes(), red});
            String messageKey = ITEM_MESSAGE_PREFIX + alertType;
            // Offline capture: the alert of a set received late says so itself, with when it was measured.
            String measuredOn = News2EscalationService.lateMeasureTime(saved);
            if (measuredOn != null) {
                messageArgs = NotificationLocalizer.storable(new Object[]{
                    com.example.hms.service.maternity.ObstetricAlertEscalationWorker.alertMessageArg(messageKey,
                        messageArgs, ""), measuredOn});
                messageKey = com.example.hms.service.escalation.UrgentAlertReading.RECEIVED_LATE_KEY;
            }
            String typeLabel = localizer.render(ITEM_TYPE_PREFIX + alertType, List.of(), staff);
            String message = localizer.render(messageKey, messageArgs, staff);
            String title = localizer.render(ITEM_TITLE_KEY, List.of(typeLabel, patientName, message), staff);
            Staff recorder = saved.getRecordedByStaff();
            User recorderUser = recorder == null ? null : recorder.getUser();
            obstetricAlerts.raiseAfterCommit(new com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert(
                hospitalId, patientId, patientName,
                com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_VITAL_SIGN, saved.getId(),
                alertType, typeLabel, message, recorderUser == null ? null : recorderUser.getId(), title,
                messageKey, messageArgs));
        } catch (RuntimeException ex) {
            // An urgent alert left without its item is a lost safety net, never a WARN; the vital set still saves.
            log.error("Maternal early-warning alert not filed for acknowledgement: {}", ex.getClass().getSimpleName());
        }
    }

    /** The urgent alert a page is: a RED add-on alert, the high level, the medium level; null below. */
    static String alertTypeOf(Score score) {
        if (score == null) {
            return null;
        }
        if (score.red()) {
            return ALERT_TYPE_RED;
        }
        return switch (score.responseTier()) {
            case HIGH -> ALERT_TYPE_HIGH;
            case MEDIUM -> ALERT_TYPE_MEDIUM;
            default -> null;
        };
    }

    /**
     * One notice to each member of the circle the reading has not told yet ({@code alreadyTold}, lower
     * case). A notice that cannot be created never stops the others. Returns who was told.
     */
    private Set<String> notifyCircle(PatientVitalSign saved, Score score, Set<String> alreadyTold, Set<String> circle) {
        Set<String> paged = new LinkedHashSet<>();
        String patientName = saved != null && saved.getPatient() != null ? saved.getPatient().getFullName() : null;
        Object patientArg = patientName == null || patientName.isBlank()
            ? NotificationLocalizer.key("patient.fallback.generic") : patientName;
        String key = keyOf(score);
        Object[] args = argsOf(score, patientArg);
        // Offline capture: the page of a set received late says so itself, to every member of the circle.
        String measuredOn = News2EscalationService.lateMeasureTime(saved);
        if (measuredOn != null) {
            args = new Object[]{NotificationLocalizer.key(key, args), measuredOn};
            key = com.example.hms.service.escalation.UrgentAlertReading.RECEIVED_LATE_KEY;
        }
        for (String recipient : circle) {
            if (!alreadyTold.add(recipient.toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                notificationService.createNotification(key, args, recipient, NOTIFICATION_TYPE);
                paged.add(recipient);
            } catch (RuntimeException ex) {
                log.warn("Maternal early-warning notice not created: {}", ex.getClass().getSimpleName());
            }
        }
        return paged;
    }

    /**
     * She was paged at this level or a higher one, at this hospital, within the cool-down: the team already
     * holds a page at least as serious as this one. A level above every recent page is never held back.
     * Never without a repository.
     */
    private boolean pagedRecently(UUID patientId, UUID hospitalId, Tier tier) {
        int minutes = rules.getEscalation().getPageCoolDownMinutes();
        if (vitalSignRepository == null || minutes <= 0) {
            return false;
        }
        List<String> thisLevelAndAbove = java.util.Arrays.stream(Tier.values())
            .filter(level -> level.compareTo(tier) >= 0).map(Enum::name).toList();
        return vitalSignRepository.existsByPatient_IdAndHospital_IdAndMewsPagedTierInAndMewsPagedAtGreaterThanEqual(
            patientId, hospitalId, thisLevelAndAbove, LocalDateTime.now(clock).minusMinutes(minutes));
    }

    private static Set<String> lowerCased(Collection<String> usernames) {
        Set<String> lower = new LinkedHashSet<>();
        if (usernames != null) {
            usernames.stream().filter(java.util.Objects::nonNull).forEach(u -> lower.add(u.toLowerCase(Locale.ROOT)));
        }
        return lower;
    }

    private static String keyOf(Score score) {
        if (score.red()) {
            return KEY_RED;
        }
        return switch (score.responseTier()) {
            case HIGH -> KEY_HIGH;
            case MEDIUM -> KEY_MEDIUM;
            default -> KEY_LOW_MEDIUM;
        };
    }

    /** {0} the score, {1} the patient, {2} review within (min), {3} observations every (min), {4} the red alert. */
    private Object[] argsOf(Score score, Object patientArg) {
        Integer review = MaternalEarlyWarning.reviewWithinMinutes(rules, score.responseTier());
        Object red = score.alerts().stream().filter(a -> a.light() == MaternalEarlyWarning.Light.RED).findFirst()
            .<Object>map(a -> NotificationLocalizer.key(ALERT_LABEL_PREFIX + a.name())).orElse("");
        return new Object[]{score.total(), patientArg, review == null ? 0 : review,
            MaternalEarlyWarning.observationInterval(rules, score, java.time.Duration.ofHours(12)).toMinutes(), red};
    }

    /** Who the level pages, in the order they are told. */
    Set<String> recipients(Tier tier, UUID patientId, UUID hospitalId, String recorderUsername,
                           String visitPhysicianUsername) {
        Set<String> recipients = new LinkedHashSet<>();
        if (tier == null || tier == Tier.LOW) {
            return recipients;
        }
        MaternalEarlyWarningRules.Escalation mapping = rules.getEscalation();
        // The circle the NEWS2 page had: the recorder, the stay's responsible physician, the visit's clinician.
        recipients.addAll(news2EscalationService.recipients(patientId, hospitalId, recorderUsername,
            visitPhysicianUsername));
        List<String> onCall = onCallUsernames(hospitalId);
        recipients.addAll(onCallElseAll(hospitalId, mapping.getMidwifeInChargeRoles(), onCall));
        recipients.addAll(onCallElseAll(hospitalId, mapping.getDoctorRoles(), onCall));
        if (tier == Tier.MEDIUM || tier == Tier.HIGH) {
            departmentHeadUsername(patientId, hospitalId).ifPresent(recipients::add);
            // The rota when there is one: every doctor of the hospital only when nobody is on call.
            recipients.addAll(onCallElseAll(hospitalId, mapping.getSeniorDoctorRoles(), onCall));
        }
        return recipients;
    }

    /** The holders of the roles who are on call now; every holder when none of them is. */
    private Set<String> onCallElseAll(UUID hospitalId, List<String> roles, List<String> onCall) {
        Set<String> holders = holders(hospitalId, roles);
        Set<String> lower = new LinkedHashSet<>();
        holders.forEach(u -> lower.add(u.toLowerCase(Locale.ROOT)));
        Set<String> present = new LinkedHashSet<>();
        for (String username : onCall) {
            if (lower.contains(username.toLowerCase(Locale.ROOT))) {
                present.add(username);
            }
        }
        return present.isEmpty() ? holders : present;
    }

    /** The active staff of this hospital (never another's) who hold one of the roles. */
    private Set<String> holders(UUID hospitalId, List<String> roles) {
        Set<String> holders = new LinkedHashSet<>();
        if (roles != null) {
            for (String role : roles) {
                holders.addAll(staffRepository.findActiveUsernamesByHospitalAndRole(hospitalId, role));
            }
        }
        return holders;
    }

    private List<String> onCallUsernames(UUID hospitalId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<String> usernames = new java.util.ArrayList<>();
        for (OnCallSchedule shift : onCallScheduleRepository.findByHospitalAndWindow(hospitalId, now, now)) {
            // QA D4902 (r82): a shift of another department never takes a maternal page from the maternity team.
            if (!com.example.hms.service.maternity.ObstetricDepartments.isObstetric(shift.getDepartment())) {
                continue;
            }
            Staff staff = shift.getStaff();
            User user = staff == null ? null : staff.getUser();
            if (com.example.hms.service.support.ActivePractitionerGuard.stillAt(staff, hospitalId) && user != null
                    && user.getUsername() != null) {
                usernames.add(user.getUsername());
            }
        }
        return usernames;
    }

    /** The head of the department of her open stay at this hospital, when one is named. */
    private java.util.Optional<String> departmentHeadUsername(UUID patientId, UUID hospitalId) {
        return admissionRepository.findByPatient_IdAndHospital_IdAndStatusIn(patientId, hospitalId,
                AdmissionStatus.OPEN).stream()
            .max(Comparator.comparing(Admission::getAdmissionDateTime,
                Comparator.nullsFirst(Comparator.naturalOrder())))
            .map(Admission::getDepartment)
            .map(com.example.hms.model.Department::getHeadOfDepartment)
            // A head who works at another hospital now is not told of this one's patients.
            .filter(head -> com.example.hms.service.support.ActivePractitionerGuard.stillAt(head, hospitalId)
                && head.getUser() != null && head.getUser().getUsername() != null)
            .map(head -> head.getUser().getUsername());
    }
}
