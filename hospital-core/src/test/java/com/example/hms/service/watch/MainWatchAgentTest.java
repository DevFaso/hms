package com.example.hms.service.watch;

import com.example.hms.config.WatchAgentsProperties;
import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.enums.WatchSeverity;
import com.example.hms.model.platform.WatchFailureWaiting;
import com.example.hms.model.platform.WatchFinding;
import com.example.hms.repository.watch.WatchFindingRepository;
import com.example.hms.repository.watch.WatchFindingRepository.FillRow;
import com.example.hms.repository.watch.WatchFindingRepository.MovementRow;
import com.example.hms.repository.watch.WatchFindingRepository.PaymentRow;
import com.example.hms.repository.watch.WatchFindingRepository.RecordRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Limit;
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
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
    private final List<PaymentRow> sales = new ArrayList<>();
    private final List<RecordRow> signedWithoutProof = new ArrayList<>();
    private final List<RecordRow> unalerted = new ArrayList<>();
    private final List<RecordRow> holdingABed = new ArrayList<>();
    private final List<RecordRow> unsafeTransfusions = new ArrayList<>();
    /** The two tables every server shares. */
    private final List<WatchFailureWaiting> waiting = new ArrayList<>();
    private final List<LocalDateTime> lockTimes = new ArrayList<>();
    private final MovingClock clock = new MovingClock();
    private WatchAgentsProperties properties;
    private WatchActivityLog activityLog;
    private MainWatchAgent mainAgent;

    @BeforeEach
    void setUp() {
        properties =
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
        when(repository.closedAfter(any(), any(), any(), any())).thenAnswer(call -> saved.stream()
            .filter(finding -> finding.getRule() == call.getArgument(0))
            .map(finding -> finding.getStatus() == WatchFindingStatus.DISMISSED ? finding.getDecidedAt() : finding.getResolvedAt())
            .anyMatch(closed -> closed != null && closed.isAfter(call.getArgument(3))));
        when(repository.existsByRuleAndHttpMethodAndRouteAndResolvedAtGreaterThanEqual(any(), any(), any(), any()))
            .thenAnswer(call -> saved.stream().anyMatch(finding -> finding.getRule() == call.getArgument(0)
                && finding.getResolvedAt() != null && !finding.getResolvedAt().isBefore(call.getArgument(3))));
        when(repository.findFirstByRuleAndHttpMethodAndRouteAndStatusAndDecidedAtGreaterThanEqualOrderByDecidedAtAsc(
            any(), any(), any(), any(), any())).thenAnswer(call -> saved.stream()
            .filter(finding -> finding.getRule() == call.getArgument(0) && finding.getStatus() == call.getArgument(3)
                && finding.getDecidedAt() != null && !finding.getDecidedAt().isBefore(call.getArgument(4)))
            .min(Comparator.comparing(WatchFinding::getDecidedAt)));
        when(repository.findByRuleAndReferenceId(any(), any())).thenAnswer(call -> saved.stream()
            .filter(finding -> finding.getRule() == call.getArgument(0)
                && Objects.equals(finding.getReferenceId(), call.getArgument(1))).toList());
        when(repository.fillsFromStock(any(), any())).thenAnswer(call -> fills.stream()
            .filter(fill -> within(fill.createdAt(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.dispenseMovements(any(), any(), any())).thenAnswer(call -> List.copyOf(movements));
        when(repository.invoicePayments(any(), any())).thenAnswer(call -> payments.stream()
            .filter(payment -> within(payment.createdAt(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.paymentsOfInvoices(any())).thenAnswer(call -> List.copyOf(payments));
        when(repository.pharmacyPayments(any(), any())).thenReturn(List.of());
        when(repository.counterSales(any(), any())).thenAnswer(call -> sales.stream()
            .filter(sale -> within(sale.createdAt(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.signedWithoutSignature(any(), any())).thenAnswer(call -> signedWithoutProof.stream()
            .filter(order -> within(order.at(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.criticalResultsWithoutAlert(any(), any())).thenAnswer(call -> unalerted.stream()
            .filter(result -> within(result.at(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.closedStaysHoldingABed()).thenAnswer(call -> List.copyOf(holdingABed));
        when(repository.transfusionsWithoutTheirSafeguards(any(), any())).thenAnswer(call -> unsafeTransfusions.stream()
            .filter(given -> within(given.at(), call.getArgument(0), call.getArgument(1))).toList());
        when(repository.keepFailure(any(), any(), any(), any(), anyInt(), anyBoolean(), any())).thenAnswer(call -> {
            waiting.add(new WatchFailureWaiting(UUID.randomUUID(), call.getArgument(0), call.getArgument(1),
                call.getArgument(2), call.getArgument(3), call.getArgument(4), call.getArgument(5), call.getArgument(6)));
            return 1;
        });
        when(repository.failuresWaiting(any())).thenAnswer(call -> waiting.stream()
            .sorted(Comparator.comparing(WatchFailureWaiting::getSeenAt)).limit(call.<Limit>getArgument(0).max()).toList());
        when(repository.countFailuresWaiting()).thenAnswer(call -> (long) waiting.size());
        when(repository.forgetFailures(any())).thenAnswer(call -> {
            Collection<UUID> ids = call.getArgument(0);
            int before = waiting.size();
            waiting.removeIf(failure -> ids.contains(failure.getId()));
            return before - waiting.size();
        });
        when(repository.keepLock(any())).thenAnswer(call -> lockTimes.add(call.getArgument(0)) ? 1 : 0);
        when(repository.locksBetween(any(), any())).thenAnswer(call -> lockTimes.stream().sorted()
            .filter(at -> at.isAfter(call.getArgument(0)) && !at.isAfter(call.getArgument(1))).toList());
        when(repository.countLocks()).thenAnswer(call -> (long) lockTimes.size());
        when(repository.forgetLocksBefore(any())).thenAnswer(call ->
            lockTimes.removeIf(at -> at.isBefore(call.getArgument(0))) ? 1 : 0);
        mainAgent = serverWith(activityLog);
    }

    /** A server: its own memory, the database every server shares. */
    private MainWatchAgent serverWith(WatchActivityLog memory) {
        return new MainWatchAgent(List.of(new PharmacyWatchAgent(repository, memory, properties),
            new BillingWatchAgent(repository, memory, properties),
            new PrescribingWatchAgent(repository, memory, properties),
            new LabWatchAgent(repository, memory, properties),
            new StayWatchAgent(repository, memory, properties),
            new BloodBankWatchAgent(repository, memory, properties),
            new SignInWatchAgent(repository, memory, properties)), repository, memory, properties, clock, transactions);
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

        clock.move(Duration.ofSeconds(10));
        request(500, 50);
        roundAfter(1);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.REPORTED);

        roundAfter(20);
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
        assertThat(activityLog.unsavedUses()).isEmpty();
    }

    @Test
    void theSuccessesAreAddedToTheDaysCountOnce() {
        request(200, 50);
        request(200, 50);
        request(403, 50);
        mainAgent.saveUses();
        verify(repository).addUses(LocalDateTime.now(clock).toLocalDate(), "INVOICES", 2);
        assertThat(activityLog.unsavedUses()).isEmpty();

        mainAgent.saveUses();
        verify(repository, times(1)).addUses(any(), any(), anyInt());
    }

    @Test
    void aBurstOfServerErrorsDoesNotPushOutTheOnlyDatabaseRefusal() {
        clock.move(Duration.ofSeconds(1));
        activityLog.note(WatchFunction.INVOICES, "POST", false, ROUTE, 500, WatchRule.SERVER_ERROR, 5);
        activityLog.note(WatchFunction.INVOICES, "POST", false, ROUTE, 400, WatchRule.DATABASE_REFUSAL, 5);
        for (int error = 0; error < WatchActivityLog.FAILURES_PER_ROUTE; error++) {
            activityLog.note(WatchFunction.INVOICES, "POST", false, ROUTE, 500, WatchRule.SERVER_ERROR, 5);
        }
        roundAfter(5);

        assertThat(saved).extracting(WatchFinding::getRule)
            .containsExactlyInAnyOrder(WatchRule.SERVER_ERROR, WatchRule.DATABASE_REFUSAL);
    }

    /** The page reads the saved count and the unsaved one; a save that lands between the two reads is not counted twice. */
    @Test
    void theCountsAreNotSavedWhileTheyAreBeingRead() throws Exception {
        request(200, 5);
        java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread reader = new Thread(() -> activityLog.whileUsesStand(() -> {
            reading.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        reader.start();
        reading.await();
        Thread saver = new Thread(mainAgent::saveUses);
        saver.start();
        saver.join(300);

        assertThat(saver.isAlive()).as("the save waits for the read to end").isTrue();
        verify(repository, never()).addUses(any(), any(), anyInt());
        release.countDown();
        saver.join(5000);
        verify(repository).addUses(any(), eq("INVOICES"), eq(1));
        assertThat(activityLog.unsavedUses()).isEmpty();
    }

    @Test
    void successesThatCouldNotBeSavedWaitForTheNextRound() {
        request(200, 50);
        when(repository.addUses(any(), any(), anyInt())).thenThrow(new IllegalStateException("down")).thenReturn(1);
        assertThatThrownBy(() -> mainAgent.saveUses()).isInstanceOf(IllegalStateException.class);

        request(200, 50);
        mainAgent.saveUses();
        verify(repository).addUses(any(), eq("INVOICES"), eq(2));
        assertThat(activityLog.unsavedUses()).isEmpty();
    }

    @Test
    void aRecordTheDatabaseRefusesIsAnIssueOfItsOwnWithTheCodePeopleGot() {
        clock.move(Duration.ofSeconds(1));
        activityLog.note(WatchFunction.INVOICES, "POST", false, ROUTE, 400, WatchRule.DATABASE_REFUSAL, 50);
        request("POST", false, 500, 50);
        roundAfter(1);
        roundAfter(31);

        assertThat(saved).extracting(WatchFinding::getRule, WatchFinding::getResponseCode, WatchFinding::getSeverity,
                WatchFinding::getStatus)
            .containsExactlyInAnyOrder(
                tuple(WatchRule.DATABASE_REFUSAL, 400, WatchSeverity.HIGH, WatchFindingStatus.CONFIRMED),
                tuple(WatchRule.SERVER_ERROR, 500, WatchSeverity.HIGH, WatchFindingStatus.CONFIRMED));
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
        clock.move(Duration.ofSeconds(10));
        request(500, 50);
        roundAfter(1);
        for (int i = 0; i < WatchActivityLog.CAPACITY; i++) {
            activityLog.note(WatchFunction.INVOICES, "GET", true, ROUTE, 200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aFailureNoRoundHasReadYetOutlivesABusyMoment() {
        request("POST", false, 500, 50);
        for (int i = 0; i < WatchActivityLog.CAPACITY; i++) {
            activityLog.note(WatchFunction.CASH_DESK, "GET", true, "/cash-sessions", 200, 50);
        }
        for (int i = 0; i < WatchActivityLog.FAILURES_PER_ROUTE + 10; i++) {
            activityLog.note(WatchFunction.CASH_DESK, "GET", true, "/cash-sessions", 500, 50);
        }
        roundAfter(1);
        assertThat(saved).extracting(WatchFinding::getRoute, WatchFinding::getOccurrences)
            .containsExactlyInAnyOrder(tuple(ROUTE, 1), tuple("/cash-sessions", WatchActivityLog.FAILURES_PER_ROUTE));

        roundAfter(31);
        assertThat(saved).filteredOn(finding -> finding.getRoute().equals(ROUTE)).singleElement()
            .returns(WatchFindingStatus.CONFIRMED, WatchFinding::getStatus);
    }

    @Test
    void aRepeatIsNotHiddenByABurstOfFailuresInOneRound() {
        request(500, 50);
        clock.move(Duration.ofSeconds(11));
        for (int i = 0; i < WatchActivityLog.FAILURES_PER_ROUTE; i++) {
            activityLog.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 50);
        }
        roundAfter(1);
        assertThat(only().getOccurrences()).isEqualTo(WatchActivityLog.FAILURES_PER_ROUTE);
        workingRequests();
        roundAfter(31);
        assertThat(only().getOccurrences()).as("read once").isEqualTo(WatchActivityLog.FAILURES_PER_ROUTE);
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
    void failuresAtTheSameMomentAreNotARepeat() {
        request(500, 50);
        request(500, 50);
        roundAfter(1);
        workingRequests();
        roundAfter(31);
        assertThat(only().getOccurrences()).isEqualTo(2);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aFailureNearlyADayAfterItWasDismissedIsStillARepeat() {
        aFailureNobodyMeetsAgainIsDismissedOnceTheFunctionWorked();
        clock.move(Duration.ofHours(24).minusSeconds(20));
        request(500, 50);
        roundAfter(1);
        workingRequests();
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aFailureThatReturnsAfterItsFixIsConfirmedAndOneFromBeforeIsNotReported() {
        request(500, 50);
        clock.move(Duration.ofSeconds(10));
        request(500, 50);
        roundAfter(1);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);

        request(500, 50);
        clock.move(Duration.ofSeconds(1));
        only().setStatus(WatchFindingStatus.RESOLVED);
        only().setResolvedAt(LocalDateTime.now(clock));
        roundAfter(1);
        assertThat(saved).as("it failed before the fix").hasSize(1);

        request(500, 50);
        roundAfter(1);
        workingRequests();
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void whatNobodyMeetsAgainForADayIsClosed() {
        request(500, 50);
        roundAfter(1);
        roundAfter(23 * 3600);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CHECKING);
        roundAfter(3600);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);

        request(200, 14_000);
        roundAfter(1);
        clock.move(Duration.ofHours(23));
        request(200, 14_000);
        roundAfter(3600);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).as("slow again an hour ago").isEqualTo(WatchFindingStatus.CHECKING);
        roundAfter(24 * 3600);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    private void workingRequests() {
        for (int i = 0; i < 3; i++) {
            request(200, 50);
        }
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
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, new BigDecimal("5000"), "CASH", null, cashier, now));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, new BigDecimal("5000.00"), "CASH", null, cashier, now.plusSeconds(1)));
        roundAfter(20);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.CRITICAL);

        payments.remove(1);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aDismissedPaymentThatThenRepeatsAnotherOneIsReportedAgain() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        PaymentRow first = transfer(invoice, null, cashier, now);
        PaymentRow second = transfer(invoice, null, cashier, now.plusSeconds(4));
        PaymentRow third = transfer(invoice, null, cashier, now.plusSeconds(8));
        payments.addAll(List.of(second, third)); // the first is declared, not confirmed yet
        roundAfter(20);
        assertThat(only().getPairedWithId()).isEqualTo(second.id());

        payments.remove(second); // reversed
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
        payments.add(second);
        roundAfter(15);
        assertThat(only().getStatus()).as("the same pair is not reported twice").isEqualTo(WatchFindingStatus.DISMISSED);

        payments.remove(second);
        payments.add(first); // confirmed now
        roundAfter(15);
        roundAfter(31);
        roundAfter(15);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getReferenceId()).isEqualTo(third.id());
        assertThat(saved.get(1).getPairedWithId()).isEqualTo(first.id());
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aPaymentThatRepeatsAnotherOneByItsSecondCheckIsReportedWithThatOne() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        PaymentRow reversed = transfer(invoice, null, cashier, now);
        PaymentRow confirmedLate = transfer(invoice, null, cashier, now.plusSeconds(2));
        PaymentRow repeated = transfer(invoice, null, cashier, now.plusSeconds(4));
        payments.addAll(List.of(reversed, repeated));
        roundAfter(20);
        assertThat(only().getPairedWithId()).isEqualTo(reversed.id());

        payments.remove(reversed);
        payments.add(confirmedLate);
        roundAfter(40 * 60); // the rounds stopped for longer than they look back
        assertThat(saved).extracting(WatchFinding::getStatus)
            .containsExactly(WatchFindingStatus.DISMISSED, WatchFindingStatus.REPORTED);
        // Two rounds and one second check: a dismissal reads nothing more.
        verify(repository, times(3)).invoicePayments(any(), any());
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getPairedWithId()).isEqualTo(confirmedLate.id());
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aDuplicateReportedBeforeItsPairWasStoredIsStillCheckedAgain() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(clock);
        payments.addAll(List.of(transfer(invoice, null, cashier, now), transfer(invoice, null, cashier, now.plusSeconds(4))));
        roundAfter(20);
        only().setPairedWithId(null);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void paymentsThatOnlyLookAlikeAreNotReported() {
        UUID cashier = UUID.randomUUID();
        UUID invoice = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("5000");
        LocalDateTime now = LocalDateTime.now(clock);
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "CASH", null, cashier, now));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "CASH", null, cashier, now.plusMinutes(1)));
        payments.add(new PaymentRow(UUID.randomUUID(), UUID.randomUUID(), amount, "CASH", null, cashier, now.plusSeconds(1)));
        payments.add(new PaymentRow(UUID.randomUUID(), invoice, amount, "MOBILE_MONEY", null, cashier, now.plusSeconds(2)));
        roundAfter(120);
        assertThat(saved).isEmpty();
    }

    @Test
    void twoReferencesAreTwoPaymentsAndOneReferenceTypedTwiceIsNot() {
        LocalDateTime now = LocalDateTime.now(clock);
        UUID invoice = UUID.randomUUID();
        UUID cashier = UUID.randomUUID();
        payments.add(transfer(invoice, "OM 1201", cashier, now));
        payments.add(transfer(invoice, "OM 1202", cashier, now.plusSeconds(3)));
        roundAfter(20);
        assertThat(saved).isEmpty();

        payments.add(transfer(invoice, "om1202", cashier, now.plusSeconds(6)));
        roundAfter(1);
        assertThat(only().getReferenceId()).isEqualTo(payments.get(2).id());
    }

    private static PaymentRow transfer(UUID invoice, String reference, UUID cashier, LocalDateTime at) {
        return new PaymentRow(UUID.randomUUID(), invoice, new BigDecimal("5000"), "MOBILE_MONEY", reference, cashier, at);
    }

    @Test
    void twoPaymentsOfTheSameInstantAreNamedTheSameWhateverTheirOrder() {
        LocalDateTime now = LocalDateTime.now(clock);
        UUID invoice = UUID.randomUUID();
        UUID cashier = UUID.randomUUID();
        PaymentRow first = transfer(invoice, null, cashier, now);
        PaymentRow second = transfer(invoice, " ", cashier, now);

        assertThat(WatchAgent.duplicatePayments(WatchFunction.CASH_DESK, List.of(first, second), WatchAgent.DOUBLE_CLICK))
            .hasSize(1)
            .isEqualTo(WatchAgent.duplicatePayments(WatchFunction.CASH_DESK, List.of(second, first), WatchAgent.DOUBLE_CLICK));
    }

    @Test
    void aCounterSaleRecordedTwiceIsReportedAndTwoCustomersInTurnAreNot() {
        LocalDateTime now = LocalDateTime.now(clock);
        UUID pharmacy = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        sales.add(new PaymentRow(UUID.randomUUID(), pharmacy, new BigDecimal("500"), "CASH", null, seller, now));
        sales.add(new PaymentRow(UUID.randomUUID(), pharmacy, new BigDecimal("500"), "CASH", null, seller, now.plusSeconds(10)));
        roundAfter(20);
        assertThat(saved).isEmpty();

        sales.add(new PaymentRow(UUID.randomUUID(), pharmacy, new BigDecimal("500"), "CASH", null, seller, now.plusSeconds(12)));
        roundAfter(10);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.PHARMACY_SALES);
        assertThat(only().getReferenceId()).isEqualTo(sales.get(2).id());
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
    }

    @Test
    void aSignatureWithoutItsProofIsConfirmedAndOneRepairedMeanwhileIsDismissed() {
        UUID order = UUID.randomUUID();
        signedWithoutProof.add(new RecordRow(order, LocalDateTime.now(clock)));
        roundAfter(20);
        assertThat(only().getRule()).isEqualTo(WatchRule.SIGNED_WITHOUT_SIGNATURE);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.PRESCRIPTIONS);
        assertThat(only().getReferenceId()).isEqualTo(order);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.HIGH);

        UUID repaired = UUID.randomUUID();
        signedWithoutProof.add(new RecordRow(repaired, LocalDateTime.now(clock)));
        roundAfter(20);
        signedWithoutProof.removeIf(row -> row.id().equals(repaired));
        roundAfter(31);
        assertThat(saved).hasSize(2);
        assertThat(saved.get(1).getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aMedicineCheckThatBrokeOnceIsConfirmedByItsCodeAndCountsAsNoUse() {
        clock.move(Duration.ofSeconds(1));
        activityLog.noteCheckFailed("adult-paracetamol");
        roundAfter(5);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.REPORTED);
        roundAfter(31);

        WatchFinding finding = only();
        assertThat(finding.getStatus()).as("one order written without its check is enough").isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(finding.getRule()).isEqualTo(WatchRule.CHECK_FAILED);
        assertThat(finding.getFunction()).isEqualTo(WatchFunction.MEDICINE_CHECKS);
        assertThat(finding.getSeverity()).isEqualTo(WatchSeverity.HIGH);
        assertThat(finding.getHttpMethod()).isEqualTo("CHECK");
        assertThat(finding.getRoute()).isEqualTo("adult-paracetamol");
        assertThat(finding.getResponseCode()).as("no request was answered").isNull();
        assertThat(activityLog.unsavedUses()).isEmpty();

        clock.move(Duration.ofSeconds(1));
        activityLog.noteCheckFailed("adult-paracetamol");
        roundAfter(5);
        assertThat(only().getOccurrences()).as("the same check again is the same issue").isEqualTo(2);
    }

    @Test
    void aCriticalResultReleasedWithoutItsAlertIsCriticalAndOneAlertedMeanwhileIsDismissed() {
        UUID result = UUID.randomUUID();
        unalerted.add(new RecordRow(result, LocalDateTime.now(clock)));
        roundAfter(20);
        assertThat(only().getRule()).isEqualTo(WatchRule.CRITICAL_RESULT_WITHOUT_ALERT);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.LAB_RESULTS);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.CRITICAL);
        assertThat(only().getReferenceId()).isEqualTo(result);

        UUID late = UUID.randomUUID();
        unalerted.add(new RecordRow(late, LocalDateTime.now(clock)));
        roundAfter(20);
        unalerted.removeIf(row -> row.id().equals(late));
        roundAfter(31);
        assertThat(saved.get(1).getStatus()).as("its alert was written meanwhile").isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aClosedStayThatStillHoldsItsBedIsConfirmedOnceHoweverLongItStays() {
        UUID stay = UUID.randomUUID();
        holdingABed.add(new RecordRow(stay, LocalDateTime.now(clock).minusDays(3)));
        roundAfter(20);
        assertThat(only().getRule()).isEqualTo(WatchRule.CLOSED_STAY_HOLDS_BED);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.DISCHARGES);
        roundAfter(31);
        assertThat(only().getStatus()).as("closed three days ago and still found").isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.HIGH);
        roundAfter(31);
        assertThat(saved).as("one stay is one finding").hasSize(1);

        UUID released = UUID.randomUUID();
        holdingABed.add(new RecordRow(released, LocalDateTime.now(clock)));
        roundAfter(20);
        holdingABed.removeIf(row -> row.id().equals(released));
        roundAfter(31);
        assertThat(saved.get(1).getStatus()).as("its bed was released meanwhile").isEqualTo(WatchFindingStatus.DISMISSED);
    }

    @Test
    void aTransfusionWithoutItsSafeguardIsCriticalAndIsOneFinding() {
        UUID transfusion = UUID.randomUUID();
        unsafeTransfusions.add(new RecordRow(transfusion, LocalDateTime.now(clock)));
        roundAfter(20);
        assertThat(only().getRule()).isEqualTo(WatchRule.TRANSFUSION_WITHOUT_SAFEGUARD);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.TRANSFUSIONS);
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.CRITICAL);
        assertThat(only().getReferenceId()).isEqualTo(transfusion);
        roundAfter(31);
        assertThat(saved).as("one transfusion is one finding").hasSize(1);
    }

    @Test
    void afewLockedAccountsAreOrdinaryAndABurstIsOneConfirmedIssue() {
        for (int lock = 0; lock < SignInWatchAgent.BURST - 1; lock++) {
            clock.move(Duration.ofSeconds(20));
            activityLog.noteLock();
        }
        roundAfter(5);
        assertThat(saved).as("people forget passwords").isEmpty();

        clock.move(Duration.ofSeconds(20));
        activityLog.noteLock();
        roundAfter(5);
        assertThat(only().getRule()).isEqualTo(WatchRule.LOCKOUT_BURST);
        assertThat(only().getFunction()).isEqualTo(WatchFunction.SIGNING_IN);
        assertThat(only().getRoute()).as("a count, never an account").isEqualTo("account-locks");
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getSeverity()).isEqualTo(WatchSeverity.HIGH);
        roundAfter(31);
        assertThat(only().getOccurrences()).as("the same locks read again add nothing").isEqualTo(1);

        clock.move(Duration.ofSeconds(5));
        activityLog.noteLock();
        roundAfter(5);
        assertThat(only().getOccurrences()).as("one more lock in the same burst").isEqualTo(2);

        roundAfter(700);
        assertThat(only().getOccurrences()).as("the burst is over").isEqualTo(2);
    }

    @Test
    void aBurstThatWasOverBeforeTheRoundIsStillReported() {
        for (int lock = 0; lock < SignInWatchAgent.BURST - 1; lock++) {
            activityLog.noteLock();
            clock.move(Duration.ofSeconds(30));
        }
        // The fifth lock just inside the ten minutes of the first; the round comes once the first has left them.
        clock.move(SignInWatchAgent.BURST_WINDOW.minusSeconds(30L * (SignInWatchAgent.BURST - 1) + 5));
        activityLog.noteLock();
        roundAfter(10);

        assertThat(only().getRule()).isEqualTo(WatchRule.LOCKOUT_BURST);
    }

    @Test
    void everyLockThatGoesOnWithABurstBetweenTwoRoundsCounts() {
        for (int lock = 0; lock < SignInWatchAgent.BURST; lock++) {
            clock.move(Duration.ofSeconds(1));
            activityLog.noteLock();
        }
        roundAfter(1);
        assertThat(only().getOccurrences()).isEqualTo(1);

        for (int lock = 0; lock < 3; lock++) {
            clock.move(Duration.ofSeconds(1));
            activityLog.noteLock();
        }
        roundAfter(1);
        assertThat(only().getOccurrences()).as("three more accounts locked since the last round").isEqualTo(4);
    }

    /** A deployment stops a server after it saved and before it ran a round: the server that stays reports it. */
    @Test
    void aFailureSavedByAServerThatStoppedIsReportedByTheOneThatRunsTheRound() {
        WatchActivityLog stopping = new WatchActivityLog(clock);
        clock.move(Duration.ofSeconds(1));
        stopping.note(WatchFunction.INVOICES, "POST", false, ROUTE, 500, 40);
        serverWith(stopping).saveFailures();
        assertThat(stopping.unsavedFailures()).as("saved, it no longer waits in memory").isEmpty();

        roundAfter(1);

        assertThat(only().getRule()).isEqualTo(WatchRule.SERVER_ERROR);
        assertThat(only().getRoute()).isEqualTo(ROUTE);
        assertThat(only().getResponseCode()).isEqualTo(500);
        assertThat(only().getSeverity()).as("it changed something, as the server that met it noted").isEqualTo(
            WatchRule.SERVER_ERROR.severity(false));
        assertThat(waiting).as("read, it is deleted").isEmpty();
        roundAfter(1);
        assertThat(only().getOccurrences()).as("read once").isEqualTo(1);
    }

    @Test
    void failuresThatCouldNotBeSavedStayInMemoryForTheNextSave() {
        request(500, 50);
        when(repository.countFailuresWaiting()).thenThrow(new IllegalStateException("down")).thenAnswer(call -> 0L);
        assertThatThrownBy(() -> mainAgent.saveFailures()).isInstanceOf(IllegalStateException.class);
        assertThat(activityLog.unsavedFailures()).hasSize(1);

        mainAgent.saveFailures();
        assertThat(activityLog.unsavedFailures()).isEmpty();
        assertThat(waiting).hasSize(1);
    }

    /** A round that cannot run must not fill a table: above the limit a server keeps what it noted, bounded, in memory. */
    @Test
    void aTableNobodyReadsIsNotFilledFurther() {
        request(500, 50);
        activityLog.noteLock();
        when(repository.countFailuresWaiting()).thenReturn(MainWatchAgent.MOST_WAITING);
        when(repository.countLocks()).thenReturn(MainWatchAgent.MOST_WAITING);

        mainAgent.saveFailures();

        verify(repository, never()).keepFailure(any(), any(), any(), any(), anyInt(), anyBoolean(), any());
        verify(repository, never()).keepLock(any());
        assertThat(activityLog.unsavedFailures()).hasSize(1);
        assertThat(activityLog.unsavedLocks()).hasSize(1);
    }

    /** A row written by a version that knows a rule this one does not: dropped and deleted, the round goes on. */
    @Test
    void aWaitingFailureWithACodeThisVersionDoesNotKnowIsDroppedAndTheRoundGoesOn() {
        LocalDateTime at = WatchActivityLog.now(clock);
        waiting.add(new WatchFailureWaiting(UUID.randomUUID(), "A_RULE_OF_TOMORROW", "INVOICES", "GET", ROUTE, 500, true, at));
        waiting.add(new WatchFailureWaiting(UUID.randomUUID(), "SERVER_ERROR", "INVOICES", "GET", ROUTE, 500, true, at));

        roundAfter(1);

        assertThat(only().getRule()).isEqualTo(WatchRule.SERVER_ERROR);
        assertThat(waiting).isEmpty();
    }

    /** Another server saves an earlier failure after this one's later failure was read. */
    @Test
    void anEarlierFailureSavedLateCountsAndDoesNotMoveTheLatestBack() {
        WatchActivityLog other = new WatchActivityLog(clock);
        clock.move(Duration.ofSeconds(1));
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        request(500, 50);
        roundAfter(1);
        LocalDateTime latest = only().getLastSeenAt();

        serverWith(other).saveFailures();
        roundAfter(1);

        assertThat(only().getOccurrences()).isEqualTo(2);
        assertThat(only().getLastSeenAt()).isEqualTo(latest);
    }

    /** Three accounts locked on one server and two on another are five: neither server sees a burst alone. */
    @Test
    void locksSpreadOverTwoServersAreOneBurst() {
        WatchActivityLog other = new WatchActivityLog(clock);
        for (int lock = 0; lock < SignInWatchAgent.BURST; lock++) {
            clock.move(Duration.ofSeconds(5));
            (lock % 2 == 0 ? activityLog : other).noteLock();
        }
        serverWith(other).saveFailures();
        assertThat(other.unsavedLocks()).isEmpty();

        roundAfter(1);

        assertThat(only().getRule()).isEqualTo(WatchRule.LOCKOUT_BURST);
        assertThat(only().getOccurrences()).isEqualTo(1);
    }

    /** The later failure was read first. Fifteen seconds apart is a problem that lasted, whichever was saved first. */
    @Test
    void aRepeatSavedNewestFirstIsStillARepeat() {
        WatchActivityLog other = new WatchActivityLog(clock);
        clock.move(Duration.ofSeconds(1));
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        LocalDateTime first = WatchActivityLog.now(clock);
        clock.move(Duration.ofSeconds(14));
        request(500, 50);
        roundAfter(1);
        serverWith(other).saveFailures();
        for (int worked = 0; worked < WatchAgent.CLEAN_REQUESTS; worked++) {
            request(200, 50);
        }

        roundAfter(31);

        assertThat(only().getFirstSeenAt()).isEqualTo(first);
        assertThat(only().getStatus()).as("it came back: not dismissed by what worked since").isEqualTo(
            WatchFindingStatus.CONFIRMED);
    }

    /** A round that outlasted its lock: another one read the same rows and committed. This one must be undone whole. */
    @Test
    void aRoundWhoseWaitingFailuresAnotherRoundReadIsUndone() {
        request(500, 50);
        when(repository.forgetFailures(any())).thenReturn(0);

        assertThatThrownBy(() -> roundAfter(1)).isInstanceOf(java.util.ConcurrentModificationException.class);
    }

    /** Two servers met the failure at one moment. One's was dismissed before the other saved its own: it is no return. */
    @Test
    void aFailureFromBeforeADismissalSavedLateDoesNotBringTheIssueBack() {
        WatchActivityLog other = new WatchActivityLog(clock);
        request(500, 50);
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        roundAfter(1);
        for (int worked = 0; worked < WatchAgent.CLEAN_REQUESTS; worked++) {
            request(200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);

        // The round runs on the other server, which saw none of the requests that worked.
        clock.move(Duration.ofSeconds(1));
        serverWith(other).round();

        assertThat(saved).as("it belongs to the issue that was dismissed").hasSize(1);
        assertThat(only().getStatus()).as("the same moment: the dismissal stands").isEqualTo(WatchFindingStatus.DISMISSED);
        assertThat(only().getOccurrences()).isEqualTo(2);
        request(500, 50);
        roundAfter(1);
        assertThat(saved).as("one that fails after the dismissal is a return").hasSize(2);
    }

    /**
     * The read failed again fifteen seconds later, on another server that saved it only after three requests that worked
     * had the issue dismissed. Dismissed without it, the issue is checked again with it, and it did come back.
     */
    @Test
    void aRepeatSavedAfterTheIssueWasDismissedHasItCheckedAgainAndConfirmed() {
        WatchActivityLog other = new WatchActivityLog(clock);
        request(500, 50);
        roundAfter(1);
        clock.move(Duration.ofSeconds(15));
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        for (int worked = 0; worked < WatchAgent.CLEAN_REQUESTS; worked++) {
            request(200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);

        serverWith(other).saveFailures();
        roundAfter(1);

        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getOccurrences()).isEqualTo(2);
        assertThat(only().getFindingNumber()).isEqualTo(1);
    }

    /** The other way round: the earlier of two failures fifteen seconds apart is the one saved after the dismissal. */
    @Test
    void anEarlierFailureSavedAfterTheIssueWasDismissedHasItCheckedAgainAndConfirmed() {
        WatchActivityLog other = new WatchActivityLog(clock);
        clock.move(Duration.ofSeconds(1));
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        LocalDateTime first = WatchActivityLog.now(clock);
        clock.move(Duration.ofSeconds(14));
        request(500, 50);
        roundAfter(1);
        for (int worked = 0; worked < WatchAgent.CLEAN_REQUESTS; worked++) {
            request(200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);

        serverWith(other).saveFailures();
        roundAfter(1);

        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        assertThat(only().getFirstSeenAt()).isEqualTo(first);
    }

    /** Dismissed, then back, confirmed and marked as fixed: a repeat of the dismissed one, saved after the fix, is of before it. */
    @Test
    void aRepeatOfADismissedIssueSavedAfterTheLaterFixBringsNothingBack() {
        WatchActivityLog other = new WatchActivityLog(clock);
        request(500, 50);
        roundAfter(1);
        clock.move(Duration.ofSeconds(15));
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        for (int worked = 0; worked < WatchAgent.CLEAN_REQUESTS; worked++) {
            request(200, 50);
        }
        roundAfter(31);
        assertThat(only().getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
        request(500, 50);
        roundAfter(1);
        roundAfter(31);
        WatchFinding back = saved.get(1);
        assertThat(back.getStatus()).isEqualTo(WatchFindingStatus.CONFIRMED);
        clock.move(Duration.ofSeconds(1));
        back.setStatus(WatchFindingStatus.RESOLVED);
        back.setResolvedAt(LocalDateTime.now(clock));

        serverWith(other).saveFailures();
        roundAfter(1);

        assertThat(saved).hasSize(2);
        assertThat(saved.get(0).getStatus()).isEqualTo(WatchFindingStatus.DISMISSED);
        assertThat(saved.get(0).getOccurrences()).isEqualTo(1);
    }

    /** One place left: one failure and one lock are saved, and only those leave memory. */
    @Test
    void onlyWhatTheTableHasRoomForIsSavedAndLeavesMemory() {
        request(500, 50);
        request(500, 50);
        activityLog.noteLock();
        clock.move(Duration.ofSeconds(1));
        activityLog.noteLock();
        when(repository.countFailuresWaiting()).thenReturn(MainWatchAgent.MOST_WAITING - 1);
        when(repository.countLocks()).thenReturn(MainWatchAgent.MOST_WAITING - 1);

        mainAgent.saveFailures();

        assertThat(waiting).hasSize(1);
        assertThat(lockTimes).hasSize(1);
        assertThat(activityLog.unsavedFailures()).as("the later one waits").hasSize(1);
        assertThat(activityLog.unsavedLocks()).hasSize(1);
    }

    /** Another server saves a failure from before the fix after the problem came back: it belongs to the fixed issue. */
    @Test
    void aFailureFromBeforeTheFixSavedLateAddsNothingToTheIssueThatCameBack() {
        WatchActivityLog other = new WatchActivityLog(clock);
        request(500, 50);
        other.note(WatchFunction.INVOICES, "GET", true, ROUTE, 500, 40);
        roundAfter(1);
        roundAfter(31);
        clock.move(Duration.ofSeconds(1));
        only().setStatus(WatchFindingStatus.RESOLVED);
        only().setResolvedAt(LocalDateTime.now(clock));
        request(500, 50);
        roundAfter(1);
        WatchFinding back = saved.get(1);
        LocalDateTime first = back.getFirstSeenAt();

        serverWith(other).saveFailures();
        roundAfter(1);

        assertThat(saved).hasSize(2);
        assertThat(back.getOccurrences()).isEqualTo(1);
        assertThat(back.getFirstSeenAt()).isEqualTo(first);
    }

    /** Old lock times must not keep new ones out: they are deleted before the limit is counted, round or no round. */
    @Test
    void lockTimesTooOldToReadAreDeletedBeforeTheLimitIsCounted() {
        lockTimes.add(WatchActivityLog.now(clock));
        clock.move(properties.lookback().plus(MainWatchAgent.LOCKS_KEPT_PAST_LOOKBACK).plusSeconds(1));
        when(repository.countLocks()).thenAnswer(call -> lockTimes.isEmpty() ? 0L : MainWatchAgent.MOST_WAITING);
        activityLog.noteLock();

        mainAgent.saveFailures();

        assertThat(lockTimes).containsExactly(WatchActivityLog.now(clock));
        assertThat(activityLog.unsavedLocks()).isEmpty();
    }

    @Test
    void theTimeOfALockIsDeletedOnceNoRuleCanReadItAnyMore() {
        activityLog.noteLock();
        roundAfter(1);
        assertThat(lockTimes).hasSize(1);

        clock.move(properties.lookback().plus(MainWatchAgent.LOCKS_KEPT_PAST_LOOKBACK));
        roundAfter(1);

        assertThat(lockTimes).isEmpty();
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
