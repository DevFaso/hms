package com.example.hms.service;

import com.example.hms.enums.InBasketItemStatus;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.InBasketItemRepository;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * QA D4086 (r82): a staff chat message reaches its recipient's inbox.
 *
 * <p>One item per conversation, not per message: while the recipient has an item for a sender
 * that nobody acknowledged, a further message from that sender files nothing. The item is removed
 * once the recipient reads the conversation in the chat, so the next message files a new one. An
 * item acknowledged from the inbox without reading the chat is replaced by the next message.
 *
 * <p>The item names the sender and points to the conversation ({@code referenceId} = the sender's
 * user id, {@code referenceType} = {@value #CHAT_CONVERSATION}); it never copies the message text,
 * which stays in the chat's own store. Only the recipients a sender may message reach this point
 * (the chat's same-hospital rule, QA D4320, runs before), and a patient recipient gets no item:
 * a patient has no inbox.
 *
 * <p>Filed after the chat message commits, in a transaction of its own; a failure is logged and
 * never undoes the message.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChatInBasketNotifier {

    public static final String CHAT_CONVERSATION = "CHAT_CONVERSATION";

    private final InBasketService inBasketService;
    private final InBasketItemRepository inBasketItemRepository;
    private final PlatformTransactionManager transactionManager;

    /** A message from {@code senderId} to {@code recipientId} was saved. */
    public void messageSent(UUID senderId, String senderName, UUID recipientId) {
        afterCommit(() -> inNewTransaction(() -> {
            if (inBasketItemRepository.existsByReferenceIdAndReferenceTypeAndRecipientUser_IdAndStatusNot(
                    senderId, CHAT_CONVERSATION, recipientId, InBasketItemStatus.ACKNOWLEDGED)) {
                return;
            }
            // An acknowledged item of an earlier message would block the new one (one item per reference).
            inBasketItemRepository.deleteForReferenceAndRecipient(senderId, CHAT_CONVERSATION, recipientId);
            Object[] titleArgs = {senderName == null ? "" : senderName};
            CreateInBasketItemRequest request = new CreateInBasketItemRequest();
            request.setRecipientUserId(recipientId);
            // No hospital: the chat is the person's, not a hospital's, so the item shows at every hospital they work at.
            request.setHospitalId(null);
            request.setItemType(InBasketItemType.MESSAGE);
            request.setPriority(InBasketPriority.NORMAL);
            request.setTitleKey("inbox.chat.title");
            request.setTitleArgs(titleArgs);
            request.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, "inbox.chat.title", titleArgs));
            request.setBodyKey("inbox.chat.body");
            request.setBodyArgs(new Object[0]);
            request.setBody(MessageUtil.resolve(NotificationLocales.STAFF, "inbox.chat.body"));
            request.setReferenceId(senderId);
            request.setReferenceType(CHAT_CONVERSATION);
            request.setOrderingProviderName(senderName);
            inBasketService.createItem(request);
        }));
    }

    /** {@code recipientId} read the conversation with {@code senderId}: its inbox item goes. */
    public void conversationRead(UUID senderId, UUID recipientId) {
        afterCommit(() -> inNewTransaction(
            () -> inBasketItemRepository.deleteForReferenceAndRecipient(senderId, CHAT_CONVERSATION, recipientId)));
    }

    private void inNewTransaction(Runnable work) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.executeWithoutResult(status -> work.run());
    }

    private static void afterCommit(Runnable work) {
        Runnable guarded = () -> {
            try {
                work.run();
            } catch (RuntimeException ex) {
                log.warn("Chat inbox item not updated", ex);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    guarded.run();
                }
            });
        } else {
            guarded.run();
        }
    }
}
