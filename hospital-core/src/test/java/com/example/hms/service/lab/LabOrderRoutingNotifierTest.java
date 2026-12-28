package com.example.hms.service.lab;

import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.i18n.NotificationLocales;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Audit gap B1: the performing laboratory's lab users hear about an order
 * sent to them, once each, in the staff locale, and never for an in-house
 * order. Outside a transaction {@code TransactionCallbacks.afterCommit} runs
 * inline, and the mocked transaction manager makes each REQUIRES_NEW
 * delivery a plain call, which is what lets these tests observe it directly.
 */
@ExtendWith(MockitoExtension.class)
class LabOrderRoutingNotifierTest {

    @Mock private StaffRepository staffRepository;
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS) private com.example.hms.service.RenderingNotificationService notificationService;
    @Mock private PlatformTransactionManager transactionManager;

    @InjectMocks
    private LabOrderRoutingNotifier notifier;

    private static final String BODY = com.example.hms.service.RenderingNotificationService.render(
        LabOrderRoutingNotifier.MESSAGE_KEY, new Object[]{"Ordering Hospital", "CBC"}, NotificationLocales.STAFF);

    private Hospital ordering;
    private Hospital performing;
    private LabOrder order;

    @BeforeEach
    void setUp() {
        ordering = hospital("Ordering Hospital");
        performing = hospital("Central Laboratory");
        LabTestDefinition definition = new LabTestDefinition();
        definition.setName("CBC");
        order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setHospital(ordering);
        order.setLabTestDefinition(definition);
    }

    @Test
    void notifiesEveryLabUserAtThePerformingHospitalOnce() {
        order.setPerformingHospital(performing);
        when(staffRepository.findActiveUsernamesByHospitalAndRole(performing.getId(), "ROLE_LAB_SCIENTIST"))
            .thenReturn(List.of("sci1", "shared"));
        when(staffRepository.findActiveUsernamesByHospitalAndRole(performing.getId(), "ROLE_LAB_TECHNICIAN"))
            .thenReturn(List.of("tech1"));
        when(staffRepository.findActiveUsernamesByHospitalAndRole(performing.getId(), "ROLE_LAB_MANAGER"))
            .thenReturn(List.of("shared"));

        notifier.notifyPerformingLab(order);

        verify(notificationService).created(
            BODY, "sci1", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
        verify(notificationService).created(
            BODY, "shared", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
        verify(notificationService).created(
            BODY, "tech1", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
    }

    @Test
    void messageNamesTheOrderingHospitalAndTheTestOnly() {
        order.setPerformingHospital(performing);
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenReturn(List.of("sci1"));

        notifier.notifyPerformingLab(order);

        verify(notificationService).createNotification(LabOrderRoutingNotifier.MESSAGE_KEY,
            new Object[]{"Ordering Hospital", "CBC"}, "sci1", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
    }

    @Test
    void r116p202_aReflexOrderNoLongerIndicatedIsFlaggedToTheLabThatRunsIt() {
        order.setReflexParentOrderId(UUID.randomUUID());
        order.setReflexParentOrderNumber("LAB-000037");
        order.setOrderNumber("LAB-000038");
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(ordering.getId()), any()))
            .thenReturn(List.of("sci1"));

        notifier.notifyReflexNoLongerIndicated(order);

        // In-house: the ordering hospital's own laboratory is told, naming both orders by number.
        verify(notificationService).createNotification(LabOrderRoutingNotifier.REFLEX_NO_LONGER_INDICATED_KEY,
            new Object[]{"CBC", "LAB-000038", "LAB-000037"}, "sci1",
            LabOrderRoutingNotifier.REFLEX_NO_LONGER_INDICATED_TYPE);
    }

    /** R116 RT2-L4: the « no longer indicated » flag has its own type and reaches the laboratory director. */
    @Test
    void r116rt2_theNoLongerIndicatedFlagHasItsOwnTypeAndReachesTheDirector() {
        order.setReflexParentOrderNumber("LAB-000037");
        order.setOrderNumber("LAB-000038");
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(ordering.getId()), any())).thenReturn(List.of());
        when(staffRepository.findActiveUsernamesByHospitalAndRole(ordering.getId(), "ROLE_LAB_DIRECTOR"))
            .thenReturn(List.of("director"));

        notifier.notifyReflexNoLongerIndicated(order);

        verify(notificationService).createNotification(LabOrderRoutingNotifier.REFLEX_NO_LONGER_INDICATED_KEY,
            new Object[]{"CBC", "LAB-000038", "LAB-000037"}, "director", "LAB_REFLEX_NO_LONGER_INDICATED");
        verify(notificationService, never()).createNotification(any(), any(), any(),
            eq(LabOrderRoutingNotifier.NOTIFICATION_TYPE));
    }

    @Test
    void aMissingDestinationOrAFailedLookupDoesNotInterruptTheCorrection() {
        UUID author = UUID.randomUUID();
        UUID site = ordering.getId();
        notifier.notifyReturnedResult(null, author);
        notifier.notifyReturnedResult(site, null);
        org.mockito.Mockito.verifyNoInteractions(staffRepository);
        when(staffRepository.findActiveResultAuthor(site, author)).thenThrow(new IllegalStateException());
        assertThatCode(() -> notifier.notifyReturnedResult(site, author)).doesNotThrowAnyException();
        org.mockito.Mockito.verifyNoInteractions(notificationService);
    }

    @Test
    void aCorrectionGoesOnlyToTheActiveAuthorAtTheLab() {
        UUID author = UUID.randomUUID();
        when(staffRepository.findActiveResultAuthor(ordering.getId(), author))
            .thenReturn(java.util.Optional.of("tech1"), java.util.Optional.empty());
        notifier.notifyReturnedResult(ordering.getId(), author);
        notifier.notifyReturnedResult(ordering.getId(), author);
        verify(notificationService).createNotification("lab.result.returnedToAuthor", new Object[0],
            "tech1", "LAB_CORRECTION_REQUESTED");
    }

    /** R116 RT2-L4: a reflex order added in-house is announced to the lab users and the director, once each. */
    @Test
    void r116rt2_aReflexOrderAddedIsAnnouncedToTheLaboratoryAndItsDirector() {
        order.setReflexParentOrderNumber("LAB-000037");
        order.setOrderNumber("LAB-000038");
        when(staffRepository.findActiveUsernamesByHospitalAndRole(ordering.getId(), "ROLE_LAB_SCIENTIST"))
            .thenReturn(List.of("sci1"));
        when(staffRepository.findActiveUsernamesByHospitalAndRole(ordering.getId(), "ROLE_LAB_TECHNICIAN"))
            .thenReturn(List.of("tech1", "sci1"));
        when(staffRepository.findActiveUsernamesByHospitalAndRole(ordering.getId(), "ROLE_LAB_MANAGER"))
            .thenReturn(List.of());
        when(staffRepository.findActiveUsernamesByHospitalAndRole(ordering.getId(), "ROLE_LAB_DIRECTOR"))
            .thenReturn(List.of("director"));

        notifier.notifyReflexOrderAdded(order);

        Object[] args = {"CBC", "LAB-000038", "LAB-000037"};
        for (String recipient : List.of("sci1", "tech1", "director")) {
            verify(notificationService).createNotification(LabOrderRoutingNotifier.REFLEX_ADDED_KEY, args, recipient,
                "LAB_REFLEX_ORDER_ADDED");
        }
        verify(notificationService, org.mockito.Mockito.times(3)).createNotification(any(), any(), any(), any());
    }

    /** R116 RT2-L4: another hospital's laboratory is announced the order by notifyPerformingLab, not twice. */
    @Test
    void r116rt2_aReflexOrderSentToAnotherLaboratoryIsNotAnnouncedTwice() {
        order.setPerformingHospital(performing);

        notifier.notifyReflexOrderAdded(order);
        notifier.notifyReflexOrderAdded(null);

        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(any(), any());
        verify(notificationService, never()).createNotification(any(), any(), any(), any());
    }

    @Test
    void r116p202_aReflexFlagWithNoRecipientOrNoOrderTellsNobody() {
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(ordering.getId()), any())).thenReturn(List.of());

        notifier.notifyReflexNoLongerIndicated(order);
        notifier.notifyReflexNoLongerIndicated(null);

        verify(notificationService, never()).createNotification(any(), any(), any(), any());
    }

    @Test
    void r116p202_aFailingLookupForTheReflexFlagNeverPropagates() {
        when(staffRepository.findActiveUsernamesByHospitalAndRole(any(), any()))
            .thenThrow(new IllegalStateException("db down"));

        assertThatCode(() -> notifier.notifyReflexNoLongerIndicated(order)).doesNotThrowAnyException();
    }

    @Test
    void inHouseOrderNotifiesNobody() {
        notifier.notifyPerformingLab(order);

        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(any(), any());
        verify(notificationService, never()).created(any(), any(), any());
    }

    @Test
    void laboratoryWithoutLabUsersIsSkippedQuietly() {
        order.setPerformingHospital(performing);
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenReturn(List.of());

        notifier.notifyPerformingLab(order);

        verify(notificationService, never()).created(any(), any(), any());
    }

    @Test
    void aFailingRecipientDoesNotStopTheOthersNorTheOrder() {
        order.setPerformingHospital(performing);
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenReturn(List.of("broken", "sci2"));
        when(notificationService.created(BODY, "broken", LabOrderRoutingNotifier.NOTIFICATION_TYPE))
            .thenThrow(new IllegalStateException("websocket down"));

        notifier.notifyPerformingLab(order);

        verify(notificationService).created(BODY, "sci2", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
    }

    @Test
    void aFailingLookupNeverPropagates() {
        order.setPerformingHospital(performing);
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenThrow(new IllegalStateException("db down"));

        notifier.notifyPerformingLab(order);

        verify(notificationService, never()).created(any(), any(), any());
    }

    @AfterEach
    void clearSynchronizations() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void theRecipientLookupNeverRunsInsideTheCallersTransaction() {
        // The item-45 trap: a repository call here participates in the
        // ordering transaction, so a failure marks it rollback-only and
        // createLabOrder dies at commit with UnexpectedRollbackException —
        // a notification lookup failing the order it announces. Nothing but
        // plain field reads may happen before the commit.
        order.setPerformingHospital(performing);
        TransactionSynchronizationManager.initSynchronization();

        notifier.notifyPerformingLab(order);

        verify(staffRepository, never()).findActiveUsernamesByHospitalAndRole(any(), any());
        verify(notificationService, never()).created(any(), any(), any());

        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenReturn(List.of("sci1"));
        List<TransactionSynchronization> registered =
            TransactionSynchronizationManager.getSynchronizations();
        assertThat(registered).hasSize(1);
        registered.get(0).afterCommit();

        verify(staffRepository, atLeastOnce()).findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any());
        verify(notificationService).created(BODY, "sci1", LabOrderRoutingNotifier.NOTIFICATION_TYPE);
    }

    @Test
    void aFailingRecipientLookupAfterCommitCannotFailTheOrder() {
        order.setPerformingHospital(performing);
        TransactionSynchronizationManager.initSynchronization();
        when(staffRepository.findActiveUsernamesByHospitalAndRole(eq(performing.getId()), any()))
            .thenThrow(new IllegalStateException("db down"));

        notifier.notifyPerformingLab(order);
        List<TransactionSynchronization> registered =
            TransactionSynchronizationManager.getSynchronizations();

        assertThatCode(() -> registered.get(0).afterCommit()).doesNotThrowAnyException();
        verify(notificationService, never()).created(any(), any(), any());
    }

    private static Hospital hospital(String name) {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName(name);
        return hospital;
    }
}
