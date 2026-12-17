package com.example.hms.service.pharmacy;

import com.example.hms.enums.DispenseBillingDeferralKind;
import com.example.hms.enums.DispenseBillingDeferralStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.DispenseBillingDeferral;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Policy rule 6 (provisional, V345). Urgency reviews go to billing staff.
 * Requests for cover or credit notify approvers other than the requester.
 */
@DisplayName("Deferred billing follow-up tasks (policy rule 6)")
class DispenseBillingDeferralFollowUpTest {

    private final InBasketService inBasket = mock(InBasketService.class);
    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final com.example.hms.service.NotificationService notifications =
            mock(com.example.hms.service.NotificationService.class);
    private final org.springframework.transaction.PlatformTransactionManager transactions =
            mock(org.springframework.transaction.PlatformTransactionManager.class);
    private final DispenseBillingDeferralFollowUp followUp =
            new DispenseBillingDeferralFollowUp(inBasket, assignments, notifications, transactions);

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID pharmacist = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
    }

    private DispenseBillingDeferral deferral(DispenseBillingDeferralKind kind) {
        DispenseBillingDeferral row = DispenseBillingDeferral.builder().hospitalId(hospitalId)
                .prescriptionId(UUID.randomUUID()).patientId(UUID.randomUUID()).kind(kind)
                .status(DispenseBillingDeferralStatus.EXECUTED).reason("Crise").requestedBy(pharmacist)
                .requestedAt(LocalDateTime.now()).build();
        row.setId(UUID.randomUUID());
        return row;
    }

    private static User user(UUID id) {
        User user = new User();
        user.setId(id);
        return user;
    }

    @Test
    @DisplayName("an urgency override is a task for each billing staff member of the hospital, never for whoever made it")
    void anOverrideIsATaskForBilling() {
        User billing = user(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospitalId, Set.of("ROLE_BILLING_SPECIALIST")))
                .thenReturn(List.of(billing, user(pharmacist)));
        DispenseBillingDeferral override = deferral(DispenseBillingDeferralKind.URGENCY_OVERRIDE);

        followUp.reviewNeeded(override, "Awa Traoré", "Salbutamol");

        ArgumentCaptor<CreateInBasketItemRequest> items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket, times(1)).createItemInNewTransaction(items.capture());
        CreateInBasketItemRequest item = items.getValue();
        assertThat(item.getRecipientUserId()).isEqualTo(billing.getId());
        assertThat(item.getItemType()).isEqualTo(InBasketItemType.TASK);
        assertThat(item.getPriority()).isEqualTo(InBasketPriority.NORMAL);
        assertThat(item.getHospitalId()).isEqualTo(hospitalId);
        assertThat(item.getReferenceId()).isEqualTo(override.getId());
        assertThat(item.getReferenceType()).isEqualTo(DispenseBillingDeferralFollowUp.REFERENCE_TYPE);
        assertThat(item.getTitleKey()).isEqualTo("pharmacy.deferral.followUp.reviewTitle");
        assertThat(item.getTitle()).startsWith("Dérogation d");
        // QA D3301 (r70), the class: billing is told of a hand-over to the patient, never of the medicine.
        assertThat(item.getBody()).contains("Awa Traoré").doesNotContain("Salbutamol");
        assertThat(item.getBodyArgs()).doesNotContain("Salbutamol");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "THIRD_PARTY_COVER, pharmacy.deferral.followUp.approvalBody",
        "OUTPATIENT_CREDIT, pharmacy.deferral.followUp.creditRequested"
    })
    void onlyOtherLocalApproversAreNotified(DispenseBillingDeferralKind kind, String messageKey) {
        User accountant = user(UUID.randomUUID());
        accountant.setUsername("mariam.comptable");
        User admin = user(UUID.randomUUID());
        admin.setUsername("issa.admin");
        User asker = user(pharmacist);
        asker.setUsername("awa.pharmacienne");
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospitalId,
                Set.of("ROLE_ACCOUNTANT", "ROLE_HOSPITAL_ADMIN"))).thenReturn(List.of(accountant, admin, asker));

        DispenseBillingDeferral request = deferral(kind);
        followUp.approvalNeeded(request, "patient", "medicine");

        verify(inBasket, never()).createItemInNewTransaction(any());
        for (User recipient : List.of(accountant, admin)) {
            ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
            verify(notifications).createNotification(eq(messageKey), args.capture(), eq(recipient.getUsername()),
                    eq("PHARMACY_BILLING_DEFERRAL"), eq(request.getId()));
            assertThat(args.getValue()).containsExactly("", "patient");
        }
        verify(notifications, never()).createNotification(any(), any(), eq(asker.getUsername()), any(), any());
        verify(notifications, times(2)).createNotification(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("QA D2927 (r66): each bell is written in a transaction of its own, committed, or it is never stored after the commit")
    void theBellIsWrittenInItsOwnTransaction() {
        User accountant = user(UUID.randomUUID());
        accountant.setUsername("mariam.comptable");
        User admin = user(UUID.randomUUID());
        admin.setUsername("issa.admin");
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of(accountant, admin));
        org.springframework.transaction.TransactionStatus own =
                mock(org.springframework.transaction.TransactionStatus.class);
        when(transactions.getTransaction(any())).thenReturn(own);

        followUp.approvalNeeded(deferral(DispenseBillingDeferralKind.OUTPATIENT_CREDIT), "Awa", "Amoxicilline");

        ArgumentCaptor<org.springframework.transaction.TransactionDefinition> opened =
                ArgumentCaptor.forClass(org.springframework.transaction.TransactionDefinition.class);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactions, notifications);
        order.verify(transactions).getTransaction(opened.capture());
        order.verify(notifications).createNotification(any(), any(),
                org.mockito.ArgumentMatchers.eq("mariam.comptable"), any(), any());
        order.verify(transactions).commit(own);
        order.verify(transactions).getTransaction(any());
        order.verify(notifications).createNotification(any(), any(), org.mockito.ArgumentMatchers.eq("issa.admin"),
                any(), any());
        order.verify(transactions).commit(own);
        assertThat(opened.getValue().getPropagationBehavior())
                .as("after the commit a plain save joins the finished transaction and is never flushed")
                .isEqualTo(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @DisplayName("QA D2927 (r66): one approver's failed bell never loses the next approver's")
    void oneFailedBellDoesNotLoseTheOthers() {
        User accountant = user(UUID.randomUUID());
        accountant.setUsername("mariam.comptable");
        User admin = user(UUID.randomUUID());
        admin.setUsername("issa.admin");
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of(accountant, admin));
        when(notifications.createNotification(any(), any(), org.mockito.ArgumentMatchers.eq("mariam.comptable"),
                any(), any())).thenThrow(new IllegalStateException("down"));

        followUp.approvalNeeded(deferral(DispenseBillingDeferralKind.OUTPATIENT_CREDIT), "Awa", "Amoxicilline");

        verify(notifications).createNotification(any(), any(), org.mockito.ArgumentMatchers.eq("issa.admin"),
                any(), any());
    }

    @Test
    @DisplayName("a failure to notify the credit approvers never reaches the caller")
    void aFailedNotificationIsSwallowed() {
        User accountant = user(UUID.randomUUID());
        accountant.setUsername("mariam.comptable");
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of(accountant));
        when(notifications.createNotification(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("down"));

        followUp.approvalNeeded(deferral(DispenseBillingDeferralKind.OUTPATIENT_CREDIT), "Awa", "Amoxicilline");

        verify(notifications).createNotification(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a decision or a review closes the task; a failure to file never reaches the caller")
    void closingAndFailing() {
        DispenseBillingDeferral override = deferral(DispenseBillingDeferralKind.URGENCY_OVERRIDE);
        followUp.close(override);
        verify(inBasket).removeAllItemsForReference(override.getId(), DispenseBillingDeferralFollowUp.REFERENCE_TYPE);
        // QA D2927 (r66): the bell of the request is answered with it.
        verify(notifications).markReadForSubject(override.getId(), Set.of("PHARMACY_BILLING_DEFERRAL"));
        followUp.close(null);

        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenThrow(new IllegalStateException("db"));
        followUp.reviewNeeded(override, null, null);
        verify(inBasket, never()).createItemInNewTransaction(any());

        // No billing staff: nothing is filed, and the caller is not told off.
        org.mockito.Mockito.reset(assignments);
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), any())).thenReturn(List.of());
        followUp.reviewNeeded(override, "Awa", "Salbutamol");
        verify(inBasket, never()).createItemInNewTransaction(any());
    }
}
