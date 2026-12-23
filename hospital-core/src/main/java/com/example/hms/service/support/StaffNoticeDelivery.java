package com.example.hms.service.support;

import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.service.InBasketService;
import com.example.hms.service.NotificationService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * QA R117: one notice to members of staff, in their In-Basket and in their bell. In the application only: no
 * e-mail, no SMS.
 *
 * <p>The caller composes the {@link Notice} inside its own transaction, from plain values and ids. It is delivered
 * after that transaction commits, each item and each bell row in a transaction of its own: a clinical record is
 * never undone by a notice, and one reader's failure costs no other reader's notice. A failure is logged with ids
 * only. The In-Basket keeps one item per reader and reference, so telling somebody again files nothing twice.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaffNoticeDelivery {

    /** Somebody told: read as an entity inside the caller's transaction, kept as plain values. */
    public record Reader(UUID userId, String username) {

        public static Reader of(User user) {
            return new Reader(user.getId(), user.getUsername());
        }
    }

    /** The patient a notice is about, as plain values. */
    public record About(UUID patientId, String patientName, UUID encounterId) {
    }

    /**
     * What is said. {@code referenceType} is the In-Basket's reference type and the bell's type alike; the title
     * and the body share {@code args}; the bell shows the body.
     */
    public record Notice(UUID hospitalId, String referenceType, UUID referenceId, InBasketItemType itemType,
                         InBasketPriority priority, String titleKey, String bodyKey, List<Object> args, About about) {
    }

    private final InBasketService inBasketService;
    private final NotificationService notificationService;
    private final PlatformTransactionManager transactionManager;

    /** Tells {@code readers} after the caller's transaction commits: an In-Basket item and a bell row each. */
    public void afterCommit(Notice notice, Collection<Reader> readers) {
        afterCommit(notice, readers, readers);
    }

    /** As {@link #afterCommit(Notice, Collection)}, when the In-Basket and the bell do not tell the same people. */
    public void afterCommit(Notice notice, Collection<Reader> inBasket, Collection<Reader> bell) {
        if (notice == null) {
            return;
        }
        List<CreateInBasketItemRequest> items = inBasket.stream()
            .filter(reader -> reader.userId() != null).distinct()
            .map(reader -> item(notice, reader.userId())).toList();
        List<String> usernames = bell.stream().map(Reader::username)
            .filter(username -> username != null && !username.isBlank()).distinct().toList();
        if (items.isEmpty() && usernames.isEmpty()) {
            return;
        }
        TransactionCallbacks.afterCommit(() -> {
            items.forEach(this::file);
            usernames.forEach(username -> ring(notice, username));
        });
    }

    /**
     * The matter is dealt with: once the caller's transaction has committed, the open items leave every In-Basket
     * and the bell rows are read. As for a notice, a failure is logged and undoes nothing.
     */
    public void withdraw(UUID referenceId, String referenceType) {
        if (referenceId == null) {
            return;
        }
        TransactionCallbacks.afterCommit(() -> {
            try {
                ownTransaction().executeWithoutResult(status -> {
                    inBasketService.removeOpenItemsForReference(referenceId, referenceType);
                    notificationService.markReadForSubject(referenceId, Set.of(referenceType));
                });
            } catch (RuntimeException ex) {
                log.warn("Notices {} not withdrawn for reference {}: {}", referenceType, referenceId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    private static CreateInBasketItemRequest item(Notice notice, UUID recipientUserId) {
        Object[] args = notice.args().toArray();
        CreateInBasketItemRequest item = new CreateInBasketItemRequest();
        item.setRecipientUserId(recipientUserId);
        item.setHospitalId(notice.hospitalId());
        item.setItemType(notice.itemType());
        item.setPriority(notice.priority());
        Object[] stored = staffText(notice.args());
        item.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, notice.titleKey(), stored));
        item.setTitleKey(notice.titleKey());
        item.setTitleArgs(args);
        item.setBody(MessageUtil.resolve(NotificationLocales.STAFF, notice.bodyKey(), stored));
        item.setBodyKey(notice.bodyKey());
        item.setBodyArgs(args);
        item.setReferenceId(notice.referenceId());
        item.setReferenceType(notice.referenceType());
        if (notice.about() != null) {
            item.setPatientId(notice.about().patientId());
            item.setPatientName(notice.about().patientName());
            item.setEncounterId(notice.about().encounterId());
        }
        return item;
    }

    /** The arguments of the stored staff-language text: one that is itself a message key is rendered too. */
    private static Object[] staffText(List<Object> args) {
        return args.stream().map(arg -> arg instanceof Map<?, ?> nested && nested.get("key") instanceof String key
            ? MessageUtil.resolve(NotificationLocales.STAFF, key) : arg).toArray();
    }

    private void file(CreateInBasketItemRequest item) {
        try {
            inBasketService.createItemInNewTransaction(item);
        } catch (RuntimeException ex) {
            log.warn("In-basket item {} not filed for reference {} and user {}: {}", item.getReferenceType(),
                item.getReferenceId(), item.getRecipientUserId(), ex.getClass().getSimpleName());
        }
    }

    private TransactionTemplate ownTransaction() {
        TransactionTemplate own = new TransactionTemplate(transactionManager);
        own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return own;
    }

    private void ring(Notice notice, String username) {
        String bodyKey = notice.bodyKey();
        try {
            ownTransaction().executeWithoutResult(status -> notificationService.createNotification(bodyKey,
                notice.args().toArray(), username, notice.referenceType(), notice.referenceId()));
        } catch (RuntimeException ex) {
            log.warn("Notification {} not written for reference {}: {}", notice.referenceType(), notice.referenceId(),
                ex.getClass().getSimpleName());
        }
    }
}
