package com.example.hms.service.scheduled;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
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
    private static final String PRODUCT_PREFIX = "transfusion.stock.alert.product.";
    private static final String RH_PREFIX = "transfusion.stock.alert.rh.";
    static final String REFERENCE_TYPE = "BLOOD_STOCK_ALERT";
    private final BloodUnitRepository stock;
    private final UserRoleHospitalAssignmentRepository assignments;
    private final InBasketService inbox;
    private final Clock clock;
    private final BloodStockAlertOccurrences occurrences;

    @Value("${hms.transfusion.stock.minimum-units:2}")
    private int minimum = 2;
    @Value("${hms.transfusion.stock.expiry-warning-days:7}")
    private int warningDays = 7;

    @Scheduled(cron = "${hms.transfusion.stock.alert-cron:0 0 * * * *}", zone = "UTC")
    @SchedulerLock(name = "BloodStockAlertScheduler.sweep", lockAtMostFor = "PT30M")
    public void sweep() {
        LocalDate today = LocalDate.now(clock);
        var levels = stock.findStockLevels(today, today.plusDays(warningDays));
        for (var group : levels) {
            // D5701: a shortage that has ended is withdrawn for every reader before a later one files its own.
            var recovered = occurrences.recover(group, minimum);
            if (recovered != null) {
                inbox.removeOpenItemsForReference(recovered, REFERENCE_TYPE);
                continue;
            }
            var occurrence = occurrences.observe(group, minimum);
            if (occurrence == null) {
                continue;
            }
            var recipients = assignments.findLiveUsersAtHospitalWithRoleCodes(group.getHospitalId(), ROLES);
            for (var recipient : recipients) {
                try {
                    inbox.createItem(item(occurrence, group, recipient.getId()));
                } catch (RuntimeException ex) {
                    log.error("Blood stock alert delivery failed at hospital {}", group.getHospitalId(), ex);
                }
            }
        }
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
        Object[] title = {NotificationLocalizer.key(PRODUCT_PREFIX + group.getProduct()),
            group.getAbo(), NotificationLocalizer.key(RH_PREFIX + group.getRh())};
        boolean low = group.getAvailable() <= minimum;
        boolean expiring = group.getExpiring() > 0;
        Object[] lowArgs = {group.getAvailable(), minimum};
        Object[] expiringArgs = {group.getExpiring(), warningDays};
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
        item.setBody(MessageUtil.resolve(NotificationLocales.STAFF, bodyKey, localised(body)));
        return item;
    }

    /** The stored staff-language copy of the title: the reader's own is rendered from the keys. */
    private String titleFallback(BloodUnitRepository.StockLevel group) {
        Object[] args = {MessageUtil.resolve(NotificationLocales.STAFF, PRODUCT_PREFIX + group.getProduct()),
            group.getAbo(), MessageUtil.resolve(NotificationLocales.STAFF, RH_PREFIX + group.getRh())};
        return MessageUtil.resolve(NotificationLocales.STAFF, TITLE, args);
    }

    /** Key arguments written out in the staff language, for the stored copy only. */
    private Object[] localised(Object[] args) {
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof java.util.Map<?, ?> nested && nested.get("key") instanceof String key) {
                Object[] inner = nested.get("args") instanceof java.util.List<?> list ? list.toArray() : new Object[0];
                out[i] = MessageUtil.resolve(NotificationLocales.STAFF, key, inner);
            } else {
                out[i] = args[i];
            }
        }
        return out;
    }
}
