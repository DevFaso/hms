package com.example.hms.service.support;

import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.service.InBasketService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.support.StaffNoticeDelivery.About;
import com.example.hms.service.support.StaffNoticeDelivery.Notice;
import com.example.hms.service.support.StaffNoticeDelivery.Reader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** QA R117: a staff notice is delivered after the commit, once per reader, and never undoes what it is about. */
class StaffNoticeDeliveryTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID REFERENCE = UUID.randomUUID();
    private static final Reader FIRST = new Reader(UUID.randomUUID(), "first");
    private static final Reader SECOND = new Reader(UUID.randomUUID(), "second");

    private final InBasketService inBasket = mock(InBasketService.class);
    private final NotificationService bell = mock(NotificationService.class);
    private final StaffNoticeDelivery delivery =
        new StaffNoticeDelivery(inBasket, bell, mock(PlatformTransactionManager.class));

    @AfterEach
    void endTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static Notice notice() {
        return new Notice(HOSPITAL, "TEST_NOTICE", REFERENCE, InBasketItemType.TASK, InBasketPriority.URGENT,
            "test.title", "test.body", List.of("Awa Test", 2), new About(UUID.randomUUID(), "Awa Test", null));
    }

    @Test
    void nothingIsDeliveredBeforeTheCommit_thenAnItemWithItsKeysAndABellRowForEachReader() {
        TransactionSynchronizationManager.initSynchronization();
        delivery.afterCommit(notice(), List.of(FIRST, SECOND, FIRST));
        verifyNoInteractions(inBasket, bell);

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        ArgumentCaptor<CreateInBasketItemRequest> items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket, times(2)).createItemInNewTransaction(items.capture());
        assertThat(items.getAllValues()).extracting(CreateInBasketItemRequest::getRecipientUserId)
            .containsExactly(FIRST.userId(), SECOND.userId());
        assertThat(items.getAllValues()).allSatisfy(item -> {
            assertThat(item.getHospitalId()).isEqualTo(HOSPITAL);
            assertThat(item.getReferenceId()).isEqualTo(REFERENCE);
            assertThat(item.getReferenceType()).isEqualTo("TEST_NOTICE");
            assertThat(item.getTitleKey()).isEqualTo("test.title");
            assertThat(item.getBodyKey()).isEqualTo("test.body");
            assertThat(item.getBodyArgs()).containsExactly("Awa Test", 2);
        });
        for (String username : List.of("first", "second")) {
            verify(bell).createNotification(eq("test.body"), any(Object[].class), eq(username), eq("TEST_NOTICE"),
                eq(REFERENCE));
        }
    }

    @Test
    void oneReadersFailureCostsNoOtherReaderTheirNotice() {
        doThrow(new IllegalStateException("down")).when(inBasket)
            .createItemInNewTransaction(argThat(item -> item != null && FIRST.userId().equals(item.getRecipientUserId())));

        delivery.afterCommit(notice(), List.of(FIRST, SECOND));

        verify(inBasket).createItemInNewTransaction(argThat(item -> SECOND.userId().equals(item.getRecipientUserId())));
        verify(bell, times(2)).createNotification(any(), any(Object[].class), any(), any(), any());
    }

    @Test
    void whatIsDealtWithLeavesEveryInBasketAndIsReadInTheBell() {
        delivery.withdraw(REFERENCE, "TEST_NOTICE");

        verify(inBasket).removeOpenItemsForReference(REFERENCE, "TEST_NOTICE");
        verify(bell).markReadForSubject(REFERENCE, Set.of("TEST_NOTICE"));
    }
}
