package com.example.hms.service.lab;

import com.example.hms.enums.NotificationChannel;
import com.example.hms.enums.NotificationType;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.NotificationPreference;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.NotificationPreferenceRepository;
import com.example.hms.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** QA D938 (the patient is told a result is ready) and D931 (the clinician is told of a correction). */
@ExtendWith(MockitoExtension.class)
class LabResultReleaseNotifierTest {

    @Mock private NotificationService notificationService;
    @Mock private NotificationPreferenceRepository preferenceRepository;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private com.example.hms.repository.LabOrderRepository labOrderRepository;

    @InjectMocks
    private LabResultReleaseNotifier notifier;

    private User portalUser;
    private LabOrder order;

    @BeforeEach
    void setUp() {
        portalUser = new User();
        portalUser.setId(UUID.randomUUID());
        portalUser.setUsername("awa.patient");
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Awa");
        patient.setLastName("Ouedraogo");
        patient.setUser(portalUser);
        LabTestDefinition definition = new LabTestDefinition();
        definition.setName("Hémoglobine");
        order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setPatient(patient);
        order.setLabTestDefinition(definition);
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(order.getId()))
            .thenReturn(java.util.Optional.of(order));
    }

    private LabResult released(String value, String unit) {
        LabResult result = new LabResult();
        result.setId(UUID.randomUUID());
        result.setLabOrder(order);
        result.setResultValue(value);
        result.setResultUnit(unit);
        result.setReleased(true);
        return result;
    }

    @Test
    @DisplayName("QA D938 — a released result notifies the patient with the test name only, never the value")
    void aReleasedResultNotifiesThePatient() {
        LabResult result = released("6.5", "g/dL");
        when(preferenceRepository.findByUser_IdAndNotificationType(portalUser.getId(), NotificationType.LAB_RESULT))
            .thenReturn(List.of());
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        notifier.patientResultReleased(result);

        verify(notificationService).createNotification(eq("lab.result.patient.available"), args.capture(),
            eq("awa.patient"), eq("LAB_RESULT"), eq(result.getId()));
        assertThat(args.getValue()).containsExactly("Hémoglobine");
        assertThat(List.of(args.getValue()).toString()).doesNotContain("6.5").doesNotContain("6,5");
    }

    @Test
    @DisplayName("QA D1016 — a released correction tells the patient it is a correction, not a second new result")
    void aReleasedCorrectionIsAnnouncedAsACorrection() {
        LabResult correction = released("Négatif", null);
        correction.setSupersedesResultId(UUID.randomUUID());
        when(preferenceRepository.findByUser_IdAndNotificationType(portalUser.getId(), NotificationType.LAB_RESULT))
            .thenReturn(List.of());
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        notifier.patientResultReleased(correction);

        verify(notificationService).createNotification(eq("lab.result.patient.corrected"), args.capture(),
            eq("awa.patient"), eq("LAB_RESULT"), eq(correction.getId()));
        verify(notificationService, never()).createNotification(eq("lab.result.patient.available"), any(),
            anyString(), anyString(), any());
        assertThat(args.getValue()).containsExactly("Hémoglobine");
    }

    @Test
    @DisplayName("QA D938 — an explicit disabled in-app preference for lab results turns the notice off")
    void aDisabledPreferenceIsHonoured() {
        NotificationPreference off = new NotificationPreference();
        off.setChannel(NotificationChannel.IN_APP);
        off.setNotificationType(NotificationType.LAB_RESULT);
        off.setEnabled(false);
        when(preferenceRepository.findByUser_IdAndNotificationType(portalUser.getId(), NotificationType.LAB_RESULT))
            .thenReturn(List.of(off));

        notifier.patientResultReleased(released("Positif", null));

        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("QA D938 — a patient with no portal account is a no-op, never a failed release")
    void aPatientWithoutAnAccountIsANoOp() {
        order.getPatient().setUser(null);

        assertThatCode(() -> notifier.patientResultReleased(released("4.1", "mmol/L"))).doesNotThrowAnyException();

        verifyNoInteractions(notificationService, preferenceRepository);
    }

    @Test
    @DisplayName("QA D938 — an unreleased result tells the patient nothing")
    void anUnreleasedResultIsNotAnnounced() {
        LabResult draft = released("4.1", "mmol/L");
        draft.setReleased(false);

        notifier.patientResultReleased(draft);

        verifyNoInteractions(notificationService, preferenceRepository);
    }

    @Test
    @DisplayName("QA D938 — a failure writing the notice is logged, never thrown into the release")
    void aFailedNoticeDoesNotPropagate() {
        when(preferenceRepository.findByUser_IdAndNotificationType(portalUser.getId(), NotificationType.LAB_RESULT))
            .thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> notifier.patientResultReleased(released("4.1", "mmol/L"))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("QA D931 — a released correction tells the ordering clinician the old and the new value")
    void aCorrectionNamesTheOldAndTheNewValue() {
        User doctor = new User();
        doctor.setId(UUID.randomUUID());
        doctor.setUsername("dr.sawadogo");
        Staff staff = new Staff();
        staff.setUser(doctor);
        order.setOrderingStaff(staff);
        LabResult original = released("10.4", "g/dL");
        LabResult correction = released("6.5", "g/dL");
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        notifier.correctionReleased(correction, original);

        verify(notificationService).createNotification(eq("lab.result.correction.notification"), args.capture(),
            eq("dr.sawadogo"), eq("LAB_RESULT"), eq(correction.getId()));
        // QA D1207 (round 22, changed assertion): the values travel raw and are
        // formatted in each reader's locale when read ("10,4" in French, "10.4"
        // in English), no longer pre-formatted in French here.
        assertThat(args.getValue()).containsExactly("Hémoglobine", "Awa Ouedraogo",
            com.example.hms.service.i18n.NotificationLocalizer.labValue("10.4", "g/dL"),
            com.example.hms.service.i18n.NotificationLocalizer.labValue("6.5", "g/dL"));
        com.example.hms.service.i18n.NotificationLocalizer localizer = new com.example.hms.service.i18n.NotificationLocalizer(
            com.example.hms.i18n.TestMessageSources.bundles());
        java.util.List<Object> stored = com.example.hms.service.i18n.NotificationLocalizer.storable(args.getValue());
        assertThat(localizer.render("lab.result.correction.notification", stored, java.util.Locale.FRENCH))
            .contains("10,4 g/dL").contains("6,5 g/dL");
        assertThat(localizer.render("lab.result.correction.notification", stored, java.util.Locale.ENGLISH))
            .contains("10.4 g/dL").contains("6.5 g/dL");
    }

    @Test
    @DisplayName("R116-P2-02 — the ordering clinician is told in-app a reflex test was added, the parent named by number")
    void aReflexOrderTellsItsClinicianNamingTheParentByNumber() {
        User doctor = new User();
        doctor.setId(UUID.randomUUID());
        doctor.setUsername("dr.sawadogo");
        Staff staff = new Staff();
        staff.setUser(doctor);
        order.setOrderingStaff(staff);
        UUID parentId = UUID.randomUUID();
        order.setReflexParentOrderId(parentId);
        order.setReflexParentOrderNumber("LAB-000037");
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        notifier.prescriberReflexOrderAdded(order);

        verify(notificationService).createNotification(eq("lab.order.reflexAdded.notification"), args.capture(),
            eq("dr.sawadogo"), eq("LAB_RESULT"));
        assertThat(args.getValue()).containsExactly("Hémoglobine", "Awa Ouedraogo", "LAB-000037");
        com.example.hms.service.i18n.NotificationLocalizer localizer = new com.example.hms.service.i18n.NotificationLocalizer(
            com.example.hms.i18n.TestMessageSources.bundles());
        java.util.List<Object> stored = com.example.hms.service.i18n.NotificationLocalizer.storable(args.getValue());
        assertThat(localizer.render("lab.order.reflexAdded.notification", stored, java.util.Locale.FRENCH))
            .contains("règle réflexe").contains("LAB-000037").doesNotContain(parentId.toString());
        assertThat(localizer.render("lab.order.reflexAdded.notification", stored, java.util.Locale.ENGLISH))
            .contains("reflex rule").contains("LAB-000037");
    }

    @Test
    @DisplayName("QA r127 A-05 — an urgent or STAT result rings its prescriber's bell: test and patient, never the value")
    void anUrgentResultTellsItsPrescriber() {
        User doctor = new User();
        doctor.setId(UUID.randomUUID());
        doctor.setUsername("dr.sawadogo");
        Staff staff = new Staff();
        staff.setUser(doctor);
        order.setOrderingStaff(staff);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);

        for (String priority : java.util.List.of("URGENT", "stat")) {
            order.setPriority(priority);
            notifier.prescriberUrgentResultReleased(released("6.5", "g/dL"), UUID.randomUUID());
        }

        verify(notificationService, org.mockito.Mockito.times(2)).createNotification(
            eq("lab.result.urgentReleased.notification"), args.capture(), eq("dr.sawadogo"), eq("LAB_RESULT"),
            org.mockito.ArgumentMatchers.any(UUID.class));
        assertThat(args.getValue()).containsExactly("Hémoglobine", "Awa Ouedraogo");
        com.example.hms.service.i18n.NotificationLocalizer localizer = new com.example.hms.service.i18n.NotificationLocalizer(
            com.example.hms.i18n.TestMessageSources.bundles());
        java.util.List<Object> stored = com.example.hms.service.i18n.NotificationLocalizer.storable(args.getValue());
        for (java.util.Locale locale : java.util.List.of(java.util.Locale.FRENCH, java.util.Locale.ENGLISH,
                java.util.Locale.forLanguageTag("es"))) {
            assertThat(localizer.render("lab.result.urgentReleased.notification", stored, locale))
                .contains("Hémoglobine").containsIgnoringCase("urgent").doesNotContain("6.5").doesNotContain("{");
        }
    }

    @Test
    @DisplayName("QA r127 A-05 — no bell for a routine order, an unreleased result, or the prescriber's own release")
    void aRoutineOrOwnReleaseRingsNoBell() {
        User doctor = new User();
        doctor.setId(UUID.randomUUID());
        doctor.setUsername("dr.sawadogo");
        Staff staff = new Staff();
        staff.setUser(doctor);
        order.setOrderingStaff(staff);

        order.setPriority("ROUTINE");
        notifier.prescriberUrgentResultReleased(released("6.5", "g/dL"), UUID.randomUUID());
        order.setPriority("STAT");
        notifier.prescriberUrgentResultReleased(released("6.5", "g/dL"), doctor.getId());
        LabResult draft = released("6.5", "g/dL");
        draft.setReleased(false);
        notifier.prescriberUrgentResultReleased(draft, UUID.randomUUID());
        notifier.prescriberUrgentResultReleased(null, null);

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("R116-P2-02 — a reflex order with no clinician account behind it tells nobody")
    void aReflexNoticeNeedsAClinicianAccount() {
        notifier.prescriberReflexOrderAdded(order);
        notifier.prescriberReflexOrderAdded(null);
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("QA D1912 — a voided order withdraws the patient's own LAB_RESULT notifications, writing nothing new")
    void d1912_aVoidWithdrawsThePatientsNotifications() {
        LabResult result = released("1.45", "g/L");

        notifier.patientResultsWithdrawn(order, List.of(result.getId()));

        verify(notificationService).withdrawForSubjects("awa.patient", "LAB_RESULT", List.of(result.getId()));
        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("QA D1912 — no portal account, nothing to withdraw")
    void d1912_noPortalAccountIsANoOp() {
        order.getPatient().setUser(null);

        notifier.patientResultsWithdrawn(order, List.of(UUID.randomUUID()));

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("QA D1912 review — a void that commits before the delivery: the delivery writes nothing")
    void d1912_aVoidBeforeTheDeliveryWins() {
        LabResult result = released("1.45", "g/L");
        java.util.List<Runnable> afterCommit = new java.util.ArrayList<>();
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            notifier.patientResultReleased(result);
            org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> afterCommit.add(sync::afterCommit));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        // The void commits between the release's commit and the delivery.
        order.setStatus(com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);
        notifier.patientResultsWithdrawn(order, List.of(result.getId()));

        afterCommit.forEach(Runnable::run);

        verify(labOrderRepository).findWithLockById(order.getId());
        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("QA D1912 review — a delivery before the void: written under the order lock, then withdrawn")
    void d1912_aDeliveryBeforeTheVoidIsWithdrawn() {
        LabResult result = released("1.45", "g/L");
        when(preferenceRepository.findByUser_IdAndNotificationType(portalUser.getId(), NotificationType.LAB_RESULT))
            .thenReturn(List.of());

        notifier.patientResultReleased(result);
        order.setStatus(com.example.hms.enums.LabOrderStatus.ENTERED_IN_ERROR);
        notifier.patientResultsWithdrawn(order, List.of(result.getId()));

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(labOrderRepository, notificationService);
        inOrder.verify(labOrderRepository).findWithLockById(order.getId());
        inOrder.verify(notificationService).createNotification(eq("lab.result.patient.available"), any(),
            eq("awa.patient"), eq("LAB_RESULT"), eq(result.getId()));
        inOrder.verify(notificationService).withdrawForSubjects("awa.patient", "LAB_RESULT", List.of(result.getId()));
    }

    @Test
    @DisplayName("QA D1912 review — an order deleted before the delivery: nothing is announced")
    void d1912_aDeletedOrderIsNotAnnounced() {
        when(labOrderRepository.findWithLockById(order.getId())).thenReturn(java.util.Optional.empty());

        notifier.patientResultReleased(released("1.45", "g/L"));

        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString(), any());
    }
}
