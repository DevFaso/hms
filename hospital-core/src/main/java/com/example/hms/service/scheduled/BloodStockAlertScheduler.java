package com.example.hms.service.scheduled;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.transfusion.BloodStockThresholds;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
@Slf4j
@RequiredArgsConstructor
public class BloodStockAlertScheduler {
    private static final Set<String> ROLES = Set.of(SecurityConstants.ROLE_LAB_DIRECTOR,
        SecurityConstants.ROLE_LAB_SCIENTIST, SecurityConstants.ROLE_LAB_TECHNICIAN, SecurityConstants.ROLE_LAB_MANAGER);
    private static final String TITLE = "transfusion.stock.alert.title";
    private static final String BODY_LOW = "transfusion.stock.alert.body.low";
    private static final String BODY_EXPIRING = "transfusion.stock.alert.body.expiring";
    private static final String BODY_BOTH = "transfusion.stock.alert.body.both";
    static final String REFERENCE_TYPE = "BLOOD_STOCK_ALERT";
    private final BloodUnitRepository stock;
    private final UserRoleHospitalAssignmentRepository assignments;
    private final InBasketService inbox;
    private final Clock clock;
    private final BloodStockAlertOccurrences occurrences;
    private final TransactionOperations transactions;
    private final BloodStockThresholds thresholds;

    @Scheduled(cron = "${hms.transfusion.stock.alert-cron:0 0 * * * *}", zone = "UTC")
    @SchedulerLock(name = "BloodStockAlertScheduler.sweep", lockAtMostFor = "PT30M")
    public void sweep() {
        LocalDate today = LocalDate.now(clock);
        var levels = stock.findStockLevels(today, today.plusDays(thresholds.expiryWarningDays()));
        for (var group : levels) {
            UUID occurrence = transitionOrNull(group);
            if (occurrence != null) {
                deliver(occurrence, group);
            }
        }
    }

    /**
     * The occurrence change and the withdrawal it calls for, committed together or not at all; {@code null} when
     * there is nothing to announce or when it failed (rolled back: the old occurrence stays on record and the next
     * sweep withdraws it again; one group that fails holds no other hospital's or group's alert).
     */
    private UUID transitionOrNull(BloodUnitRepository.StockLevel group) {
        try {
            return transactions.execute(status -> transition(group));
        } catch (RuntimeException ex) {
            log.error("Blood stock alert transition failed at hospital {}, retried at the next sweep",
                group.getHospitalId(), ex);
            return null;
        }
    }

    private void deliver(UUID occurrence, BloodUnitRepository.StockLevel group) {
        List<User> recipients;
        try {
            recipients = assignments.findLiveUsersAtHospitalWithRoleCodes(group.getHospitalId(), ROLES);
        } catch (RuntimeException ex) {
            // Its recipients could not be read: this group's alert is not delivered now (the occurrence stays
            // recorded); the other groups and hospitals are still delivered.
            log.error("Blood stock alert recipients could not be read at hospital {}", group.getHospitalId(), ex);
            return;
        }
        for (var recipient : recipients) {
            try {
                inbox.createItem(item(occurrence, group, recipient.getId()));
            } catch (RuntimeException ex) {
                log.error("Blood stock alert delivery failed at hospital {}", group.getHospitalId(), ex);
            }
        }
    }

    /** A failed withdrawal must leave the old reference available for the next sweep. */
    private UUID transition(BloodUnitRepository.StockLevel group) {
        UUID recovered = occurrences.recover(group, thresholds);
        if (recovered != null) {
            inbox.removeOpenItemsForReference(recovered, REFERENCE_TYPE);
            return null;
        }
        UUID previous = occurrences.current(group);
        UUID current = occurrences.observe(group, thresholds);
        if (previous != null && current != null && !previous.equals(current)) {
            inbox.removeOpenItemsForReference(previous, REFERENCE_TYPE);
        }
        return current;
    }

    private CreateInBasketItemRequest item(UUID occurrence, BloodUnitRepository.StockLevel group, UUID recipient) {
        var item = new CreateInBasketItemRequest();
        item.setReferenceId(occurrence);
        item.setReferenceType(REFERENCE_TYPE);
        item.setRecipientUserId(recipient);
        item.setHospitalId(group.getHospitalId());
        item.setItemType(InBasketItemType.TASK);
        item.setPriority(InBasketPriority.URGENT);
        // D5700: the reader's language renders the product and the Rh factor; no enum name is stored in the text.
        Object[] title = {NotificationLocalizer.key("transfusion.stock.alert.product." + group.getProduct()),
            group.getAbo(), NotificationLocalizer.key("transfusion.stock.alert.rh." + group.getRh())};
        boolean low = thresholds.low(group);
        boolean expiring = thresholds.nearExpiry(group);
        Object[] lowArgs = {group.getAvailable(), thresholds.minimumUnits()};
        Object[] expiringArgs = {group.getExpiring(), thresholds.expiryWarningDays()};
        String bodyKey;
        Object[] body;
        if (low && expiring) {
            bodyKey = BODY_BOTH;
            body = new Object[] {NotificationLocalizer.key(BODY_LOW, lowArgs),
                NotificationLocalizer.key(BODY_EXPIRING, expiringArgs)};
        } else if (low) {
            bodyKey = BODY_LOW;
            body = lowArgs;
        } else {
            bodyKey = BODY_EXPIRING;
            body = expiringArgs;
        }
        item.setTitleKey(TITLE);
        item.setTitleArgs(title);
        item.setTitle(titleFallback(group));
        item.setBodyKey(bodyKey);
        item.setBodyArgs(body);
        item.setBody(bodyFallback(low, expiring, lowArgs, expiringArgs));
        return item;
    }

    /** The stored staff-language copy of the title: the reader's own is rendered from the keys. */
    private String titleFallback(BloodUnitRepository.StockLevel group) {
        Object[] args = {MessageUtil.resolve(NotificationLocales.STAFF, "transfusion.stock.alert.product." + group.getProduct()),
            group.getAbo(), MessageUtil.resolve(NotificationLocales.STAFF, "transfusion.stock.alert.rh." + group.getRh())};
        return MessageUtil.resolve(NotificationLocales.STAFF, TITLE, args);
    }

    /** The stored staff-language copy of the body: the reader's own is rendered from the keys. */
    private String bodyFallback(boolean low, boolean expiring, Object[] lowArgs, Object[] expiringArgs) {
        String lowText = MessageUtil.resolve(NotificationLocales.STAFF, BODY_LOW, lowArgs);
        String expiringText = MessageUtil.resolve(NotificationLocales.STAFF, BODY_EXPIRING, expiringArgs);
        if (low && expiring) {
            return MessageUtil.resolve(NotificationLocales.STAFF, BODY_BOTH, lowText, expiringText);
        }
        return low ? lowText : expiringText;
    }
}
