package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.enums.WatchSeverity;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.FillRow;
import com.example.hms.repository.watch.WatchFindingRepository.MovementRow;
import com.example.hms.repository.watch.WatchFindingRepository.PaymentRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/** The whole exchange, on a clock the test moves: report, second check, decision. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Watch agents: a report is checked again before it is confirmed")
class MainWatchAgentTest {

    private static final String ROUTE = "/billing-invoices/{id}";

    @Mock
    private WatchFindingRepository repository;
    @Mock
    private PlatformTransactionManager transactions;

    private final List<WatchFinding> saved = new ArrayList<>();
    private final List<FillRow> fills = new ArrayList<>();
    private final List<MovementRow> movements = new ArrayList<>();
    private final List<PaymentRow> payments = new ArrayList<>();
    private final MovingClock clock = new MovingClock();
    private WatchActivityLog activityLog;
    private MainWatchAgent mainAgent;

    @BeforeEach
    void setUp() {
        WatchAgentsProperties properties =
            new WatchAgentsProperties(true, Duration.ofSeconds(30), Duration.ofSeconds(8), Duration.ofMinutes(30));
        activityLog = new WatchActivityLog(clock);
        when(repository.save(any())).thenAnswer(call -> keep(call.getArgument(0)));
        when(repository.saveAndFlush(any())).thenAnswer(call -> keep(call.getArgument(0)));
        when(repository.highestNumber()).thenAnswer(call -> saved.stream().map(WatchFinding::getFindingNumber)
            .filter(Objects::nonNull).max(Integer::compare).orElse(0));
        when(repository.findByStatusInOrderByFirstSeenAtAsc(any())).thenAnswer(call -> {
            Collection<WatchFindingStatus> wanted = call.getArgument(0);
            return saved.stream().filter(finding -> wanted.contains(finding.getStatus())).toList();
        });
        when(repository.findFirstByRuleAndHttpMethodAndRouteAndStatusInOrderByFirstSeenAtDesc(any(), any(), any(), any()))
            .thenAnswer(call -> {
                Collection<WatchFindingStatus> wanted = call.getArgument(3);
                return saved.stream().filter(finding -> finding.getRule() == call.getArgument(0)
                    && finding.getRoute().equals(call.getArgument(2)) && wanted.contains(finding.getStatus())).findFirst();
            });
        when(repository.existsByRuleAndHttpMethodAndRouteAndStatusAndDecidedAtAfter(any(), any(), any(), any(), any()))
            .thenAnswer(call -> saved.stream().anyMatch(finding -> finding.getRule() == call.getArgument(0)
                && finding.getStatus() == call.getArgument(3) && finding.getDecidedAt().isAfter(call.getArgument(4))));
        when(repository.existsByRuleAndReferenceId(any(), any())).thenAnswer(call -> saved.stream()
            .anyMatch(finding -> Objects.equals(finding.getReferenceId(), call.getArgument(1))));
        when(repository.fillsFromStock(any(), any())).thenAnswer(call -> fills.stream()
            .filter(fill -> within(fill.createdAt(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.dispenseMovements(any(), any(), any())).thenAnswer(call -> List.copyOf(movements));
        when(repository.invoicePayments(any(), any())).thenAnswer(call -> payments.stream()
            .filter(payment -> within(payment.createdAt(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.pharmacyPayments(any(), any())).thenReturn(List.of());
        mainAgent = new MainWatchAgent(List.of(new PharmacyWatchAgent(repository, activityLog, properties),
            new BillingWatchAgent(repository, activityLog, properties)), repository, activityLog, properties, clock, transactions);
    }

    private WatchFinding keep(WatchFinding finding) {
        if (!saved.contains(finding)) {
            finding.setId(UUID.randomUUID());
            // PostgreSQL keeps microseconds.
            finding.setFirstSeenAt(finding.getFirstSeenAt().truncatedTo(ChronoUnit.MICROS));
            saved.add(finding);
        }
        return finding;
    }

    private static boolean within(LocalDateTime at, LocalDateTime from, LocalDateTime to) {
        return !at.isBefore(from) && at.isBefore(to);
    }

    private void request(int status, long durationMs) {
        request("GET", true, status, durationMs);
    }

    private void request(String method, boolean readsOnly, int status, long durationMs) {
        clock.move(Duration.ofSeconds(1));
        activityLog.note(WatchFunction.INVOICES, method, readsOnly, ROUTE, status, durationMs);
    }

    private void roundAfter(int seconds) {
        clock.move(Duration.ofSeconds(seconds));
        mainAgent.round();
    }

    private WatchFinding only() {
        assertThat(saved).hasSize(1);
        return saved.get(0);
    }

    @Test
    void requestsThatWorkReportNothing() {
        request(200, 50);
        request(404, 50);
        roundAfter(1);
        assertThat(saved).isEmpty();
    }

    @Test
    void aFailureThatRepeatsIsConfirmedOnlyAtTheSecondCheck() {
        request(500, 50);
        roundAfter(1);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.REPORTED);
        assertThat(only().getFindingNumber()).isNull();

        request(500, 50);
        roundAfter(1);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.REPORTED);

        roundAfter(30);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.MEDIUM);
        assertThat(only().getOccurrences()).isEqualTo(2);
        assertThat(only().getFindingNumber()).isEqualTo(1);
    }

    @Test
    void aFailedActionIsConfirmedAtItsSecondCheckEvenIfNobodyRepeatsIt() {
        request("POST", false, 500, 50);
        roundAfter(1);
        assertThat(only().getStatus()).as("still checked again first").isEqualTo(WatchFindingStatus.REPORTED);

        for (int i = 0; i < 3; i++) {
            request("POST", false, 200, 50);
        }
        roundAfter(30);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.HIGH);
        assertThat(only().getOccurrences()).isEqualTo(1);
    }

    @Test
    void aSearchSentAsAPostIsAReadAndHasToFailAgain() {
        request("POST", true, 500, 50);
        roundAfter(1);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.MEDIUM);

        for (int i = 0; i < 3; i++) {
            request("POST", true, 200, 50);
        }
        roundAfter(30);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aRoundThatFailsLosesNoReport() {
        request(500, 50);
        doThrow(new TransactionSystemException("commit refused")).doNothing().when(transactions).commit(any());
        assertThatThrownBy(() -> roundAfter(1)).isInstanceOf(TransactionSystemException.class);
        saved.clear(); // rolled back

        roundAfter(15);
        assertThat(only().getRule()).isEqualTo(WatchRule.SERVER_ERROR);
    }

    @Test
    void aFailureNobodyMeetsAgainIsDismissedOnceTheFunctionWorked() {
        request(500, 50);
        roundAfter(1);
        roundAfter(31);
        assertThat(only().getStatus()).as("nobody used it since").isEqualTo(WatchFindingStatus.CHECKING);

        request(200, 50);
        request(200, 50);
        request(200, 50);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
        assertThat(only().getFindingNumber()).isNull();
    }

    @Test
    void refusalsDoNotProveThatAFailureIsGone() {
        request(500, 50);
        roundAfter(1);
        for (int i = 0; i < 5; i++) {
            request(403, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CHECKING);
        assertThat(activityLog.usesToday(WatchFunction.INVOICES)).isZero();
    }

    @Test
    void slowRefusalsSayNothingAboutTheSpeedOfTheFunction() {
        request(403, 14_000);
        roundAfter(1);
        assertThat(saved).isEmpty();

        request(200, 14_000);
        roundAfter(1);
        for (int i = 0; i < 4; i++) {
            request(403, 14_000);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CHECKING);
    }

    @Test
    void aRepeatIsRememberedWhenTheRequestLogNoLongerHoldsIt() {
        request(500, 50);
        request(500, 50);
        roundAfter(1);
        for (int i = 0; i < WatchActivityLog.CAPACITY; i++) {
            activityLog.note(WatchFunction.INVOICES, "GET", true, ROUTE, 200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aDismissedFailureThatComesBackIsConfirmed() {
        aFailureNobodyMeetsAgainIsDismissedOnceTheFunctionWorked();
        request(500, 50);
        roundAfter(1);
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void oneSlowRequestIsAFalseAlarmAndASlowFunctionIsNot() {
        request(200, 14_000);
        roundAfter(1);
        for (int i = 0; i < 3; i++) {
            request(200, 100);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);

        for (int i = 0; i < 4; i++) {
            request(200, 14_000);
        }
        roundAfter(1);
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getRule()).isEqualTo(WatchRule.SLOW_RESPONSE);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aFillWithItsStockMovementIsFineAndOneWithoutIsConfirmed() {
        UUID lot = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        fills.add(new FillRow(UUID.randomUUID(), lot, now));
        movements.add(new MovementRow(lot, now.plusNanos(5_000_000)));
        roundAfter(20);
        assertThat(saved).isEmpty();

        UUID missing = UUID.randomUUID();
        fills.add(new FillRow(missing, UUID.randomUUID(), LocalDateTime.now(clock)));
        roundAfter(20);
        assertThat(only().getReferenceId()).isEqualTo(missing);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getRule()).isEqualTo(WatchRule.DISPENSE_WITHOUT_STOCK_MOVEMENT);
        roundAfter(31);
        assertThat(saved).as("one record is one finding").hasSize(1);
    }

    @Test
    void theSamePaymentTwiceInSecondsIsCriticalUnlessItWasReversedMeanwhile() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, new BigDecimal("5000"), "CASH", cashier, now));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, new BigDecimal("5000.00"), "CASH", cashier, now.plusSeconds(1)));
        roundAfter(20);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.CRITICAL);

        payments.remove(1);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void paymentsThatOnlyLookAlikeAreNotReported() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("5000");
        LocalDateTime now = LocalDateTime.now(clock);
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "CASH", cashier, now));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "CASH", cashier, now.plusMinutes(1)));
        payments.add(new PaymentRow(UUID.randomUUID(), UUID.randomUUID(), amount, "CASH", cashier, now.plusSeconds(1)));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "MOBILE_MONEY", cashier, now.plusSeconds(2)));
        roundAfter(120);
        assertThat(saved).isEmpty();
    }

    private static final class MovingClock extends Clock {
        private Instant now = Instant.parse("2026-12-22T10:00:00.000000700Z");

        void move(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
