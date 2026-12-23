package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchAgentName;
import com.example.hms.enums.WatchFunction;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.PaymentRow;
import com.example.hms.utility.ElapsedTime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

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
        List<PaymentRow> recent = findings.invoicePayments(from, to);
        if (recent.isEmpty()) {
            return List.of();
        }
        // A patient's payment confirmed today may repeat one declared beside it and confirmed long before.
        Set<UUID> invoices = recent.stream().map(PaymentRow::ownerId).collect(Collectors.toSet());
        List<PaymentRow> beside = findings.paymentsOfInvoices(invoices).stream()
            .filter(payment -> recent.stream().anyMatch(other -> other.ownerId().equals(payment.ownerId())
                && ElapsedTime.between(other.createdAt(), payment.createdAt()).abs().compareTo(DOUBLE_CLICK) <= 0))
            .toList();
        return duplicatePayments(WatchFunction.CASH_DESK, beside, DOUBLE_CLICK);
    }
}
