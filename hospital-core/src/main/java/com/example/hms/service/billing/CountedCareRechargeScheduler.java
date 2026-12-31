package com.example.hms.service.billing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * QA r128 (review of #1949): makes again the charges visits are still owed for care a counted line stopped billing
 * ({@link CountedCare#chargeAllOwed}): the ones whose own run, right after the cancellation or the credit note
 * committed, failed or never ran. One instance at a time; a charge made twice bills nothing the second time.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CountedCareRechargeScheduler {

    private final CountedCare countedCare;

    @SchedulerLock(name = "CountedCareRechargeScheduler.chargeOwed", lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    @Scheduled(initialDelayString = "${hms.billing.counted-care.recharge-ms:300000}",
        fixedDelayString = "${hms.billing.counted-care.recharge-ms:300000}")
    public void chargeOwed() {
        try {
            int charged = countedCare.chargeAllOwed(LocalDateTime.now(ZoneId.systemDefault()));
            if (charged > 0) {
                log.info("Counted care: {} visit(s) charged for care still owed", charged);
            }
        } catch (RuntimeException ex) {
            log.error("Counted care: the sweep of charges still owed failed: {}", ex.getClass().getSimpleName());
        }
    }
}
