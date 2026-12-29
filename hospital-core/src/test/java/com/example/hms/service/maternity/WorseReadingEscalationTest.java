package com.example.hms.service.maternity;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.model.InBasketItem;
import com.example.hms.model.User;
import com.example.hms.model.labor.ObstetricAlertEscalation;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.ObstetricAlertEscalationRepository;
import com.example.hms.repository.OnCallScheduleRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.vitals.VitalSetAlertCurrency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D4900 (r82): a worse reading of an alert still open (NEWS2 16 then 19, a baby's SpO2 88 % then 76 %, an adult's
 * pressure higher still) files no second alert, so the open one takes it: the row and every copy still to
 * acknowledge show the latest value, and every current holder is told. Before, only the people the vital set's own
 * page rang heard of it, and the on-call doctor's and médecin-chef's items, and every step after, kept the first value.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("A worse reading reaches every holder of the open alert, which shows it (D4900)")
class WorseReadingEscalationTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID NURSE = UUID.randomUUID();
    private static final UUID FIRST_SET = UUID.randomUUID();
    private static final UUID WORSE_SET = UUID.randomUUID();

    @Mock private ObstetricAlertEscalationRepository escalationRepository;
    @Mock private InBasketItemRepository inBasketItemRepository;
    @Mock private OnCallScheduleRepository onCallScheduleRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private UserRepository userRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private NotificationService notificationService;
    @Mock private InBasketService inBasketService;
    @Mock private MessageSource messageSource;
    @Mock private ObstetricAlertCurrency currency;
    @Mock private VitalSetAlertCurrency vitalSets;

    private ObstetricAlertEscalationWorker worker;
    private ObstetricAlertEscalation open;
    private InBasketItem onCallCopy;
    private InBasketItem leadCopy;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-28T17:12:51Z"), ZoneOffset.UTC);
        worker = new ObstetricAlertEscalationWorker(escalationRepository, inBasketItemRepository,
            onCallScheduleRepository, staffRepository, userRepository, patientRepository,
            notificationService, inBasketService, messageSource, clock, currency);
        worker.setVitalSets(vitalSets);
        when(userRepository.findById(NURSE)).thenReturn(Optional.of(user("nurse_a", NURSE)));
        when(patientRepository.findByIdUnscoped(PATIENT)).thenReturn(Optional.empty());
        open = ObstetricAlertEscalation.builder()
            .hospitalId(HOSPITAL).patientId(PATIENT)
            .sourceType(ObstetricAlertEscalationService.SOURCE_NEWS2).sourceId(FIRST_SET)
            .alertType("NEWS2_HIGH").typeLabel("NEWS2, élevé").alertMessage("NEWS2 16")
            .alertMessageKey("news2.alert.msg.NEWS2_HIGH").alertMessageArgs(List.of(16, 15))
            .documentedByUserId(NURSE).lastEscalationAt(LocalDateTime.of(2026, 11, 28, 17, 9))
            .firstNoticeFiledAt(LocalDateTime.of(2026, 11, 28, 16, 52)).build();
        open.setId(UUID.randomUUID());
        when(escalationRepository.findOpenForPatient(HOSPITAL, PATIENT, ObstetricAlertEscalationService.SOURCE_NEWS2,
            "NEWS2_HIGH")).thenReturn(List.of(open));
        when(escalationRepository.findById(open.getId())).thenReturn(Optional.of(open));
        onCallCopy = copy("dr_oncall", "Alerte urgente (NEWS2, élevé) pour Hamidou : NEWS2 16");
        leadCopy = copy("dr_chef", "Alerte NON ACQUITTÉE transmise au médecin-chef : NEWS2 16");
        when(inBasketItemRepository.findOpenByReference(open.getId(), ObstetricAlertEscalationWorker.REFERENCE_TYPE))
            .thenReturn(List.of(onCallCopy, leadCopy));
    }

    private InBasketItem copy(String username, String title) {
        InBasketItem item = new InBasketItem();
        item.setRecipientUser(user(username, UUID.randomUUID()));
        item.setTitle(title);
        item.setTitleKey("news2.alert.notification");
        item.setTitleArgs(new ArrayList<>(List.of("NEWS2, élevé", "Hamidou", "NEWS2 16")));
        item.setBody("NEWS2 16");
        item.setStatus(InBasketItemStatus.READ);
        item.setReadAt(LocalDateTime.of(2026, 11, 28, 17, 0));
        return item;
    }

    private static User user(String username, UUID id) {
        User u = User.builder().username(username).build();
        u.setId(id);
        return u;
    }

    private static ObstetricAlertEscalationService.UrgentAlert news2(int score, Set<String> rang) {
        return new ObstetricAlertEscalationService.UrgentAlert(HOSPITAL, PATIENT, "Hamidou",
            ObstetricAlertEscalationService.SOURCE_NEWS2, WORSE_SET, "NEWS2_HIGH", "NEWS2, élevé",
            "NEWS2 " + score, NURSE, "Alerte NEWS2", "news2.alert.msg.NEWS2_HIGH", List.of(score, 15), rang);
    }

    @Test
    @DisplayName("NEWS2 16 then 19: the open alert and every copy show 19, and the on-call doctor and médecin-chef are told")
    void aWorseNews2ReachesEveryHolder() {
        when(vitalSets.worse(ObstetricAlertEscalationService.SOURCE_NEWS2, "NEWS2_HIGH", FIRST_SET, WORSE_SET))
            .thenReturn(true);

        assertThat(worker.raise(news2(19, Set.of("nurse_a", "dr_stay")))).isNull();

        // The open alert now rests on the worse reading and carries its value into every step that follows.
        assertThat(open.getSourceId()).isEqualTo(WORSE_SET);
        assertThat(open.getAlertMessage()).isEqualTo("NEWS2 19");
        assertThat(open.getAlertMessageArgs()).containsExactly(19, 15);
        // Every copy still to acknowledge shows it, and is unread again.
        for (InBasketItem item : List.of(onCallCopy, leadCopy)) {
            assertThat(item.getTitle()).contains("NEWS2 19").doesNotContain("NEWS2 16");
            assertThat(item.getTitleArgs().get(2)).isInstanceOf(Map.class);
            assertThat(item.getBodyKey()).isEqualTo("news2.alert.msg.NEWS2_HIGH");
            assertThat(item.getBodyArgs()).containsExactly(19, 15);
            assertThat(item.getStatus()).isEqualTo(InBasketItemStatus.UNREAD);
            assertThat(item.getReadAt()).isNull();
        }
        // Every holder is told; the recorder and the people the page already rang for this reading are not rung twice.
        String type = ObstetricAlertEscalationWorker.EARLY_WARNING_ESCALATION_TYPE;
        verify(notificationService).createNotification(eq(ObstetricAlertEscalationWorker.WORSE_READING_KEY), any(),
            eq("dr_oncall"), eq(type));
        verify(notificationService).createNotification(eq(ObstetricAlertEscalationWorker.WORSE_READING_KEY), any(),
            eq("dr_chef"), eq(type));
        verify(notificationService, never()).createNotification(any(), any(), eq("nurse_a"), any());
        verify(notificationService, never()).createNotification(any(), any(), eq("dr_stay"), any());
        // Still one alert: nothing new filed.
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        // The key an adult NEWS2 alert stores for a late set, then the one the newborn and blood-pressure alerts do.
        "news2.alert.msg.NEWS2_HIGH.late", "urgentAlert.receivedLate"})
    @DisplayName("offline capture: an open alert that rests on a set received late takes a current reading of the same level, whatever key its producer stored")
    void aCurrentReadingReplacesALateOneOnTheOpenAlert(String lateKey) {
        open.setAlertMessageKey(lateKey);
        open.setAlertMessageArgs(List.of(16, 15, "2026-11-28 14:00"));
        when(vitalSets.worse(any(), any(), any(), any())).thenReturn(false);
        when(vitalSets.currentAfterLate(FIRST_SET, WORSE_SET)).thenReturn(true);

        assertThat(worker.raise(news2(16, Set.of()))).isNull();

        // The alert no longer says « received late »: it rests on the reading taken now.
        assertThat(open.getSourceId()).isEqualTo(WORSE_SET);
        assertThat(open.getAlertMessageKey()).isEqualTo("news2.alert.msg.NEWS2_HIGH");
        assertThat(onCallCopy.getStatus()).isEqualTo(InBasketItemStatus.UNREAD);
        assertThat(onCallCopy.getBodyKey()).isEqualTo("news2.alert.msg.NEWS2_HIGH");
        // Not a worse reading: nobody is told « worse », and still one alert.
        verify(notificationService, never()).createNotification(
            eq(ObstetricAlertEscalationWorker.WORSE_READING_KEY), any(), any(), any());
        verify(inBasketService, never()).createItemInNewTransaction(any());
    }

    @Test
    @DisplayName("offline capture: a second late reading leaves an open late alert as it is")
    void aLateReadingDoesNotReplaceALateOne() {
        String late = "news2.alert.msg.NEWS2_HIGH.late";
        open.setAlertMessageKey(late);
        when(vitalSets.worse(any(), any(), any(), any())).thenReturn(false);
        when(vitalSets.currentAfterLate(FIRST_SET, WORSE_SET)).thenReturn(false);
        ObstetricAlertEscalationService.UrgentAlert again = new ObstetricAlertEscalationService.UrgentAlert(HOSPITAL,
            PATIENT, "Hamidou", ObstetricAlertEscalationService.SOURCE_NEWS2, WORSE_SET, "NEWS2_HIGH", "NEWS2, élevé",
            "NEWS2 16", NURSE, "Alerte NEWS2", late, List.of(16, 15), Set.of());

        assertThat(worker.raise(again)).isNull();

        assertThat(open.getSourceId()).isEqualTo(FIRST_SET);
        assertThat(onCallCopy.getStatus()).isEqualTo(InBasketItemStatus.READ);
    }

    @Test
    @DisplayName("a reading that is not worse changes nothing and tells nobody")
    void aReadingThatIsNotWorseChangesNothing() {
        when(vitalSets.worse(any(), any(), any(), any())).thenReturn(false);

        assertThat(worker.raise(news2(16, Set.of()))).isNull();

        assertThat(open.getSourceId()).isEqualTo(FIRST_SET);
        assertThat(open.getAlertMessage()).isEqualTo("NEWS2 16");
        assertThat(onCallCopy.getTitle()).contains("NEWS2 16");
        assertThat(onCallCopy.getStatus()).isEqualTo(InBasketItemStatus.READ);
        verify(notificationService, never()).createNotification(any(), any(), any(), any());
    }

    @Test
    @DisplayName("filed with a vital set: the alert takes the value with the record, the holders are told after the commit")
    void theServiceTellsTheHoldersOnceTheReadingCommits() {
        ObstetricAlertEscalationWorker mocked = mock(ObstetricAlertEscalationWorker.class);
        ObstetricAlertEscalationService service = new ObstetricAlertEscalationService(escalationRepository, mocked,
            Clock.systemUTC());
        ObstetricAlertEscalationService.UrgentAlert alert = news2(19, Set.of());
        when(mocked.file(alert, false)).thenReturn(null);
        when(mocked.worsened(alert)).thenReturn(List.of(open.getId()));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.raiseAfterCommit(alert);
            verify(mocked).worsened(alert);
            verify(mocked, never()).tellWorse(any(UUID.class), any());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            verify(mocked).tellWorse(open.getId(), alert);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
