package com.example.hms.service;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D4086 (r82): a staff chat message reaches the recipient's inbox, one item per conversation. */
@DisplayName("D4086: chat reaches the inbox")
class ChatInBasketNotifierTest {

    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private InBasketService inBasket;
    private InBasketItemRepository items;
    private ChatInBasketNotifier notifier;
    private UserRoleHospitalAssignmentRepository assignments;

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        inBasket = mock(InBasketService.class);
        items = mock(InBasketItemRepository.class);
        assignments = mock(UserRoleHospitalAssignmentRepository.class);
        // By default the recipient holds a role that reads the in-basket.
        org.mockito.Mockito.lenient().when(assignments.findActiveHospitalsByUserAndAnyRoleCode(any(), any()))
            .thenReturn(java.util.List.of(mock(UserRoleHospitalAssignmentRepository.HeldHospital.class)));
        notifier = new ChatInBasketNotifier(inBasket, items, mock(PlatformTransactionManager.class), assignments);
    }

    @AfterEach
    void tearDown() {
        MessageUtil.setMessageSource(null);
    }

    @Test
    @DisplayName("the first message of a conversation files a message item naming the sender, without the text")
    void theFirstMessageFilesAnItem() {
        notifier.messageSent(sender, "Awa Ouedraogo", recipient);

        ArgumentCaptor<CreateInBasketItemRequest> filed = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inBasket).createItem(filed.capture());
        CreateInBasketItemRequest item = filed.getValue();
        assertThat(item.getRecipientUserId()).isEqualTo(recipient);
        assertThat(item.getItemType()).isEqualTo(InBasketItemType.MESSAGE);
        assertThat(item.getReferenceId()).isEqualTo(sender);
        assertThat(item.getReferenceType()).isEqualTo(ChatInBasketNotifier.CHAT_CONVERSATION);
        assertThat(item.getHospitalId()).isNull();
        assertThat(item.getTitleKey()).isEqualTo("inbox.chat.title");
        assertThat(item.getTitle()).contains("Awa Ouedraogo");
        assertThat(item.getBodyKey()).isEqualTo("inbox.chat.body");
        assertThat(item.getOrderingProviderName()).isEqualTo("Awa Ouedraogo");
        // An acknowledged item of an earlier message is cleared so this one can be filed.
        verify(items).deleteForReferenceAndRecipient(sender, ChatInBasketNotifier.CHAT_CONVERSATION, recipient);
    }

    @Test
    @DisplayName("while the conversation's item is still open, a further message files nothing")
    void aFurtherMessageDoesNotFlood() {
        when(items.existsByReferenceIdAndReferenceTypeAndRecipientUser_IdAndStatusNot(
            sender, ChatInBasketNotifier.CHAT_CONVERSATION, recipient, InBasketItemStatus.ACKNOWLEDGED))
            .thenReturn(true);

        notifier.messageSent(sender, "Awa Ouedraogo", recipient);

        verify(inBasket, never()).createItem(any());
        verify(items, never()).deleteForReferenceAndRecipient(any(), any(), any());
    }

    @Test
    @DisplayName("reading the conversation removes the recipient's item only")
    void readingTheConversationClearsItsItem() {
        notifier.conversationRead(sender, recipient);

        verify(items).deleteForReferenceAndRecipient(sender, ChatInBasketNotifier.CHAT_CONVERSATION, recipient);
    }

    @Test
    @DisplayName("an inbox that cannot be written never fails the chat message")
    void aFailureIsSwallowed() {
        doThrow(new IllegalStateException("database down")).when(inBasket).createItem(any());

        assertThatCode(() -> notifier.messageSent(sender, "Awa", recipient)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a recipient who holds no role that reads the in-basket gets no item (QA D1461)")
    void aRecipientWhoCannotReadTheInBasketGetsNoItem() {
        when(assignments.findActiveHospitalsByUserAndAnyRoleCode(any(), any())).thenReturn(java.util.List.of());

        notifier.messageSent(sender, "Awa Ouedraogo", recipient);

        verify(inBasket, never()).createItem(any());
        ArgumentCaptor<java.util.Set<String>> codes = ArgumentCaptor.captor();
        verify(assignments).findActiveHospitalsByUserAndAnyRoleCode(org.mockito.ArgumentMatchers.eq(recipient),
            codes.capture());
        assertThat(codes.getValue()).contains("ROLE_NURSE", "NURSE").doesNotContain("ROLE_HOSPITAL_ADMIN",
            "HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN");
    }

    @Test
    @DisplayName("QA D4086: a surgeon or a physician reads the whole in-basket, so a chat to them is filed")
    void surgeonsAndPhysiciansAreInBasketReaders() {
        notifier.messageSent(sender, "Awa Ouedraogo", recipient);

        ArgumentCaptor<java.util.Set<String>> codes = ArgumentCaptor.captor();
        verify(assignments).findActiveHospitalsByUserAndAnyRoleCode(org.mockito.ArgumentMatchers.eq(recipient),
            codes.capture());
        assertThat(codes.getValue()).contains("ROLE_SURGEON", "SURGEON", "ROLE_PHYSICIAN", "PHYSICIAN");
    }
}
