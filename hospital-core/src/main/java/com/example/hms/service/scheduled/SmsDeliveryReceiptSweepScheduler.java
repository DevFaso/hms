package com.example.hms.service.scheduled;

import com.example.hms.service.sms.SmsDeliveryReceiptService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * QA D4712: messages that never had a delivery receipt become NO_RECEIPT, and
 * old rows are purged (V474). The schedule lives here, the behaviour in the
 * service. The update is a single conditional statement, so an overlapping
 * run on another instance changes nothing twice.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SmsDeliveryReceiptSweepScheduler {

    private final SmsDeliveryReceiptService receipts;

    @SchedulerLock(name = "SmsDeliveryReceiptSweepScheduler.sweep", lockAtMostFor = "PT5M", lockAtLeastFor = "PT5S")
    @Scheduled(fixedDelayString = "${app.sms.delivery-receipts.sweep-interval-ms:60000}")
    public void sweep() {
        try {
            receipts.sweep();
        } catch (RuntimeException ex) {
            // An escaped exception would cancel the fixed-delay schedule.
            log.error("SMS delivery receipt sweep failed: {}", ex.getClass().getSimpleName(), ex);
        }
    }
}
