package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;
import com.example.hms.repository.watch.WatchFindingRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** Watches invoices, the cash desk and insurer claims. */
@Component
@ConditionalOnProperty(name = "app.watch.enabled", havingValue = "true")
public class BillingWatchAgent extends WatchAgent {

    public BillingWatchAgent(WatchFindingRepository findings, WatchActivityLog activityLog,
                             WatchAgentsProperties properties) {
        super(findings, activityLog, properties);
    }

    @Override
    WatchAgentName name() {
        return WatchAgentName.BILLING;
    }

    @Override
    List<WatchSignal> readRecords(LocalDateTime from, LocalDateTime to) {
        return duplicatePayments(WatchFunction.CASH_DESK, findings.invoicePayments(from, to));
    }
}
