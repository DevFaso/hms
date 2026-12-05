package com.example.hms.service.scheduled;

import com.example.hms.config.SecurityConstants;
import com.example.hms.enums.InBasketItemType;
import com.example.hms.enums.InBasketPriority;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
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
    private static final String BODY = "transfusion.stock.alert.body";
    private final BloodUnitRepository stock;
    private final UserRoleHospitalAssignmentRepository assignments;
    private final InBasketService inbox;
    private final Clock clock;

    @Value("${hms.transfusion.stock.minimum-units:2}")
    private int minimum = 2;
    @Value("${hms.transfusion.stock.expiry-warning-days:7}")
    private int warningDays = 7;

    @Scheduled(cron = "${hms.transfusion.stock.alert-cron:0 0 * * * *}", zone = "UTC")
    @SchedulerLock(name = "BloodStockAlertScheduler.sweep", lockAtMostFor = "PT30M")
    public void sweep() {
        LocalDate today = LocalDate.now(clock);
        var alerts = stock.findStockAlerts(today, today.plusDays(warningDays), minimum);
        for (var group : alerts) {
            var recipients = assignments.findLiveUsersAtHospitalWithRoleCodes(group.getHospitalId(), ROLES);
            for (var recipient : recipients) {
                try {
                    inbox.createItem(item(today, group, recipient.getId()));
                } catch (RuntimeException ex) {
                    log.error("Blood stock alert delivery failed at hospital {}", group.getHospitalId(), ex);
                }
            }
        }
    }

    private CreateInBasketItemRequest item(LocalDate today, BloodUnitRepository.StockLevel group, UUID recipient) {
        var item = new CreateInBasketItemRequest();
        String cohort = String.join("/", group.getHospitalId().toString(), group.getProduct(), group.getAbo(), group.getRh());
        String occurrence = today + "/" + cohort + "/" + group.getAvailable() + "/" + group.getExpiring();
        item.setReferenceId(UUID.nameUUIDFromBytes(occurrence.getBytes(StandardCharsets.UTF_8)));
        item.setReferenceType("BLOOD_STOCK_ALERT");
        item.setRecipientUserId(recipient);
        item.setHospitalId(group.getHospitalId());
        item.setItemType(InBasketItemType.TASK);
        item.setPriority(InBasketPriority.URGENT);
        Object[] title = {group.getProduct(), group.getAbo(), group.getRh()};
        Object[] body = {group.getAvailable(), group.getExpiring(), warningDays};
        item.setTitleKey(TITLE);
        item.setTitleArgs(title);
        item.setTitle(MessageUtil.resolve(NotificationLocales.STAFF, TITLE, title));
        item.setBodyKey(BODY);
        item.setBodyArgs(body);
        item.setBody(MessageUtil.resolve(NotificationLocales.STAFF, BODY, body));
        return item;
    }
}
