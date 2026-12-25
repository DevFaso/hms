package com.example.hms.service.watch;

import com.example.hms.HmsApplication;
import com.example.hms.enums.WatchDataCheck;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO;
import com.example.hms.payload.dto.watch.WatchDataCheckDTO.State;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every data check against one record that keeps its rule and one that breaks it, on the schema the migrations build.
 * Each check finds the broken record, names it and its hospital by id, and leaves the sound one alone.
 */
@Testcontainers
@SpringBootTest(classes = HmsApplication.class)
@ActiveProfiles("test")
@DisplayName("Watch data checks on PostgreSQL")
class WatchDataChecksIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_watch_checks").withUsername("hms_test_user").withPassword("hms_test_pass");

    @DynamicPropertySource
    static void dev(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("app.watch.enabled", () -> "true");
        registry.add("app.watch.round", () -> "PT1H");
        registry.add("app.watch.data-checks.first", () -> "PT1H");
    }

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();

    @Autowired
    private WatchDataCheckRunner runner;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Clock clock;

    @Test
    void anIssuedInvoiceWhoseTotalIsNotItsLinesIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            // 1 500 of lines, issued at 1 500.
            line(jdbc, invoice(jdbc, UUID.randomUUID(), "SENT", 1500, 0, 0), 1500);
            // 3 000 of lines less a standing discount of 500 and a reversed one, issued at 2 500.
            UUID discounted = invoice(jdbc, UUID.randomUUID(), "PAID", 2500, 2500, 0);
            line(jdbc, discounted, 1000);
            line(jdbc, discounted, 2000);
            adjustment(jdbc, discounted, 500, false);
            adjustment(jdbc, discounted, 300, true);
            // A draft is still being written, and an invoice with no line keeps the total typed for it.
            line(jdbc, invoice(jdbc, UUID.randomUUID(), "DRAFT", 9999, 0, 0), 1500);
            invoice(jdbc, UUID.randomUUID(), "SENT", 4000, 0, 0);
            // 1 500 of lines, issued at 2 000.
            line(jdbc, invoice(jdbc, wrong, "SENT", 2000, 0, 0), 1500);

            assertThat(found(WatchDataCheck.INVOICE_TOTAL_NOT_ITS_LINES)).containsExactly(wrong);
        });
    }

    @Test
    void anInvoiceRefundedAboveWhatWasReceivedIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            invoice(jdbc, UUID.randomUUID(), "PAID", 2000, 2000, 2000);
            invoice(jdbc, wrong, "PAID", 2000, 2000, 3000);

            assertThat(found(WatchDataCheck.INVOICE_REFUNDED_ABOVE_RECEIVED)).containsExactly(wrong);
        });
    }

    @Test
    void aTransfusionAboveTheVolumeOfItsBagIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            transfusion(jdbc, UUID.randomUUID(), 280, 280);
            transfusion(jdbc, UUID.randomUUID(), 280, null);
            transfusion(jdbc, wrong, 280, 999);

            assertThat(found(WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)).containsExactly(wrong);
        });
    }

    @Test
    void aControlAcceptedAgainstWhatIsStoredOnItIsFound() {
        UUID beyondThreeSd = UUID.randomUUID();
        UUID rejectedByAMultirule = UUID.randomUUID();
        withoutParents(jdbc -> {
            // Accepted inside its limits, or with a warning only: the operator's decision.
            qcRun(jdbc, UUID.randomUUID(), true, 5.0, "WITHIN_2SD", null);
            qcRun(jdbc, UUID.randomUUID(), true, 5.0, "OUTSIDE_2SD", "1_2S");
            // Accepted with no target: nothing is stored that could reject it, and the product allows it.
            qcRun(jdbc, UUID.randomUUID(), true, null, null, null);
            // Out by rule and recorded as rejected: as it should be.
            qcRun(jdbc, UUID.randomUUID(), false, 5.0, "OUTSIDE_3SD", "1_3S");
            qcRun(jdbc, UUID.randomUUID(), false, 5.0, "OUTSIDE_2SD", "2_2S");
            qcRun(jdbc, beyondThreeSd, true, 5.0, "OUTSIDE_3SD", null);
            qcRun(jdbc, rejectedByAMultirule, true, 5.0, "OUTSIDE_2SD", "R_4S");

            assertThat(found(WatchDataCheck.QC_ACCEPTED_AGAINST_ITS_OWN_RULE))
                .containsExactlyInAnyOrder(beyondThreeSd, rejectedByAMultirule);
        });
    }

    @Test
    void aDischargeBeforeTheAdmissionIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "DISCHARGED", "now() - interval '2 days'",
                "now() - interval '1 day'");
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "ACTIVE", "now() - interval '2 days'", null);
            admission(jdbc, wrong, UUID.randomUUID(), "DISCHARGED", "now() - interval '2 days'",
                "now() - interval '3 days'");

            assertThat(found(WatchDataCheck.DISCHARGED_BEFORE_ADMITTED)).containsExactly(wrong);
        });
    }

    @Test
    void theSecondOpenStayOfAPatientAtOneHospitalIsFound() {
        UUID second = UUID.randomUUID();
        UUID twice = UUID.randomUUID();
        UUID secondBackdated = UUID.randomUUID();
        UUID backdated = UUID.randomUUID();
        withoutParents(jdbc -> {
            // V771 refuses the pair; the check is for a database where that index could not be built.
            jdbc.execute("DROP INDEX IF EXISTS public.ux_admissions_one_open_per_patient_hospital");
            admission(jdbc, UUID.randomUUID(), UUID.randomUUID(), "ACTIVE", "now() - interval '2 days'", null);
            admission(jdbc, UUID.randomUUID(), twice, "ACTIVE", "now() - interval '40 days'", null);
            recordedAt(jdbc, twice, "now() - interval '40 days'");
            admission(jdbc, UUID.randomUUID(), twice, "DISCHARGED", "now() - interval '9 days'",
                "now() - interval '8 days'");
            admission(jdbc, second, twice, "PENDING", "now() - interval '1 day'", null);
            // An open stay recorded 30 days ago, then a second one recorded today with an admission time typed 40
            // days back: the one recorded today is the second of the pair, whatever admission time it carries.
            admission(jdbc, UUID.randomUUID(), backdated, "ACTIVE", "now() - interval '30 days'", null);
            recordedAt(jdbc, backdated, "now() - interval '30 days'");
            admission(jdbc, secondBackdated, backdated, "ACTIVE", "now() - interval '40 days'", null);

            assertThat(found(WatchDataCheck.TWO_OPEN_STAYS)).containsExactlyInAnyOrder(second, secondBackdated);
        });
    }

    @Test
    void aStockBelowZeroIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID pharmacy = UUID.randomUUID();
            jdbc.update("INSERT INTO clinical.pharmacies (id, hospital_id, name) VALUES (?, ?, 'test')", pharmacy, HOSPITAL);
            stock(jdbc, UUID.randomUUID(), pharmacy, 0);
            stock(jdbc, UUID.randomUUID(), pharmacy, 12);
            stock(jdbc, wrong, pharmacy, -3);

            assertThat(found(WatchDataCheck.STOCK_BELOW_ZERO)).containsExactly(wrong);
        });
    }

    @Test
    void aMessageStillWaitingLongAfterItWasDueIsFound() {
        UUID wrong = UUID.randomUUID();
        UUID retried = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        withoutParents(jdbc -> {
            message(jdbc, UUID.randomUUID(), "PENDING", now.minusMinutes(5));
            message(jdbc, UUID.randomUUID(), "RETRYING", now.plusHours(1));
            message(jdbc, UUID.randomUUID(), "SENT", now.minusHours(2));
            message(jdbc, UUID.randomUUID(), "FAILED", now.minusHours(2));
            message(jdbc, wrong, "PENDING", now.minusMinutes(20));
            message(jdbc, retried, "RETRYING", now.minusHours(2));

            assertThat(found(WatchDataCheck.MESSAGE_NOT_SENT)).containsExactlyInAnyOrder(wrong, retried);
        });
    }

    @Test
    void aBagThatWasHungAndIsStillOfferedByTheStockIsFound() {
        UUID onHand = UUID.randomUUID();
        UUID reservedAgain = UUID.randomUUID();
        UUID returned = UUID.randomUUID();
        withoutParents(jdbc -> {
            // Given and marked so; being given (issued until it ends); stopped and kept for the workup.
            hungBag(jdbc, UUID.randomUUID(), "TRANSFUSED", "COMPLETED");
            hungBag(jdbc, UUID.randomUUID(), "ISSUED", "IN_PROGRESS");
            hungBag(jdbc, UUID.randomUUID(), "QUARANTINED", "STOPPED");
            hungBag(jdbc, UUID.randomUUID(), "DISCARDED", "STOPPED");
            hungBag(jdbc, onHand, "AVAILABLE", "COMPLETED");
            hungBag(jdbc, reservedAgain, "CROSSMATCHED", "COMPLETED");
            hungBag(jdbc, returned, "RETURNED", "STOPPED");

            assertThat(found(WatchDataCheck.BLOOD_UNIT_GIVEN_YET_IN_STOCK))
                .containsExactlyInAnyOrder(onHand, reservedAgain, returned);
        });
    }

    @Test
    void aBagHungOnACrossmatchThatNoLongerStoodIsFound() {
        UUID wrong = UUID.randomUUID();
        UUID releasedBeforeTheMark = UUID.randomUUID();
        withoutParents(jdbc -> {
            LocalDateTime now = LocalDateTime.now();
            // The result stands.
            hungOnCrossmatch(jdbc, UUID.randomUUID(), now.minusHours(2), null, null);
            // Marked after the bag was hung: nobody could have known at the bedside.
            hungOnCrossmatch(jdbc, UUID.randomUUID(), now.minusHours(2), now.minusHours(1), null);
            // Marked, then let out by an emergency release decided knowing it.
            hungOnCrossmatch(jdbc, UUID.randomUUID(), now.minusHours(2), now.minusHours(4), now.minusHours(3));
            hungOnCrossmatch(jdbc, wrong, now.minusHours(2), now.minusHours(4), null);
            // A release made before the mark knew nothing of the correction.
            hungOnCrossmatch(jdbc, releasedBeforeTheMark, now.minusHours(2), now.minusHours(4), now.minusHours(5));

            assertThat(found(WatchDataCheck.CROSSMATCH_USED_AFTER_INVALIDATED))
                .containsExactlyInAnyOrder(wrong, releasedBeforeTheMark);
        });
    }

    @Test
    void aDoseGivenAtNoTimeIsFoundAndOneWithNoGiverIsOnlyNoted() {
        UUID nobody = UUID.randomUUID();
        UUID noTime = UUID.randomUUID();
        withoutParents(jdbc -> {
            dose(jdbc, UUID.randomUUID(), "GIVEN", UUID.randomUUID(), "now() - interval '1 hour'");
            // Not given: nobody gave it and it has no time, as it should.
            dose(jdbc, UUID.randomUUID(), "PENDING", null, null);
            dose(jdbc, UUID.randomUUID(), "MISSED", null, null);
            dose(jdbc, UUID.randomUUID(), "REFUSED", UUID.randomUUID(), null);
            dose(jdbc, nobody, "GIVEN", null, "now() - interval '1 hour'");
            dose(jdbc, noTime, "GIVEN", UUID.randomUUID(), null);

            // No time: no path saves that. No giver: the product accepts it (an account with no staff record there).
            assertThat(found(WatchDataCheck.DOSE_GIVEN_WITHOUT_TIME)).containsExactly(noTime);
            assertThat(found(WatchDataCheck.DOSE_GIVEN_WITHOUT_GIVER)).containsExactly(nobody);

            runner.round();

            assertThat(WatchDataCheckStates.of(runner))
                .filteredOn(state -> state.check() == WatchDataCheck.DOSE_GIVEN_WITHOUT_GIVER)
                .singleElement().satisfies(state -> {
                    assertThat(state.state()).isEqualTo(State.NOTED);
                    assertThat(state.hospitals()).singleElement()
                        .satisfies(hospital -> assertThat(hospital.recordIds()).containsExactly(nobody));
                });
            assertThat(WatchDataCheckStates.of(runner))
                .filteredOn(state -> state.check() == WatchDataCheck.DOSE_GIVEN_WITHOUT_TIME)
                .singleElement().satisfies(state -> {
                    assertThat(state.state()).isEqualTo(State.FOUND);
                    assertThat(state.hospitals()).singleElement()
                        .satisfies(hospital -> assertThat(hospital.recordIds()).containsExactly(noTime));
                });
        });
        runner.round();
    }

    @Test
    void aPersonNoLongerActiveWhoStillHasWorkLeftIsFound() {
        UUID accessOff = UUID.randomUUID();
        UUID recordOff = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID role = role(jdbc, "ROLE_NURSE");
            // The days as the runner counts them.
            LocalDate today = LocalDate.now(clock);
            String yesterday = "DATE '" + today.minusDays(1) + "'";
            String tomorrow = "DATE '" + today.plusDays(1) + "'";
            // Works here, with a shift tomorrow.
            UUID works = UUID.randomUUID();
            staff(jdbc, works, true, assignment(jdbc, role, true, null, null, null, null));
            shift(jdbc, works, "SCHEDULED", tomorrow);
            // An administrator switched the assignment off (inactive, no code left) and the work was handed over: the
            // staff record stays on, the shift to come is cancelled, and only past work is left. As it should be.
            UUID handedOver = UUID.randomUUID();
            staff(jdbc, handedOver, true, assignment(jdbc, role, false, null, "now() - interval '300 days'", null, null));
            shift(jdbc, handedOver, "CANCELLED", tomorrow);
            shift(jdbc, handedOver, "SCHEDULED", "current_date - 20");
            // A new hire who typed wrong codes: the code is gone, never verified, no work planned. Still an invitation.
            staff(jdbc, UUID.randomUUID(), true, assignment(jdbc, role, false, null, "now() - interval '1 day'", null, null));
            // Switched off during today's shift: a shift already started is not cancelled and nothing completes it, so
            // today's and yesterday's stay scheduled. An ordinary departure.
            UUID leftToday = UUID.randomUUID();
            staff(jdbc, leftToday, false, assignment(jdbc, role, false, null, "now() - interval '300 days'", null, null));
            shift(jdbc, leftToday, "SCHEDULED", "DATE '" + today + "'");
            shift(jdbc, leftToday, "SCHEDULED", yesterday);
            // The same switched-off assignment, with a shift to come nobody took over.
            staff(jdbc, accessOff, true, assignment(jdbc, role, false, null, "now() - interval '300 days'", null, null));
            shift(jdbc, accessOff, "SCHEDULED", tomorrow);
            // The staff record itself switched off, with a shift to come.
            staff(jdbc, recordOff, false, assignment(jdbc, role, true, null, null, null, null));
            shift(jdbc, recordOff, "SCHEDULED", "current_date + 3");

            assertThat(found(WatchDataCheck.STAFF_GONE_WITH_WORK_LEFT)).containsExactlyInAnyOrder(accessOff, recordOff);
        });
    }

    @Test
    void aTillClosedWithADifferenceAndLeftUnreviewedIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            // Closed three days ago and balanced; closed three days ago with a difference and reviewed; closed an hour ago
            // with a difference (its review is not late yet); a difference in an earlier closing, balanced in the last one.
            count(jdbc, till(jdbc, UUID.randomUUID(), "CLOSED", "now() - interval '3 days'", 1), 1, 0);
            count(jdbc, till(jdbc, UUID.randomUUID(), "REVIEWED", "now() - interval '3 days'", 1), 1, -500);
            count(jdbc, till(jdbc, UUID.randomUUID(), "CLOSED", "now() - interval '1 hour'", 1), 1, -500);
            UUID recounted = till(jdbc, UUID.randomUUID(), "CLOSED", "now() - interval '3 days'", 2);
            count(jdbc, recounted, 1, -500);
            count(jdbc, recounted, 2, 0);
            count(jdbc, till(jdbc, UUID.randomUUID(), "OPEN", null, 0), 0, 0);
            count(jdbc, till(jdbc, wrong, "CLOSED", "now() - interval '3 days'", 1), 1, 0);
            count(jdbc, wrong, 1, -500);

            assertThat(found(WatchDataCheck.TILL_DIFFERENCE_NOT_REVIEWED)).containsExactly(wrong);
        });
    }

    @Test
    void aFillAboveWhatWasAskedOrAboveItsPrescriptionIsFound() {
        UUID aboveAsked = UUID.randomUUID();
        UUID aboveOrder = UUID.randomUUID();
        UUID aboveOrderInPacks = UUID.randomUUID();
        withoutParents(jdbc -> {
            UUID pharmacy = UUID.randomUUID();
            jdbc.update("INSERT INTO clinical.pharmacies (id, hospital_id, name) VALUES (?, ?, 'test')", pharmacy, HOSPITAL);
            UUID twenty = prescription(jdbc, 20, "comprimé", 0);
            UUID twentyRefilledOnce = prescription(jdbc, 20, "comprimé", 1);
            UUID threePacks = prescription(jdbc, 3, "plaquette", 0);
            UUID noQuantity = prescription(jdbc, null, null, 0);
            fill(jdbc, UUID.randomUUID(), pharmacy, twenty, "COMPLETED", 20, 20, "comprimé", null, null);
            // What is left rounded up to a whole unit: allowed.
            fill(jdbc, UUID.randomUUID(), pharmacy, twenty, "COMPLETED", 20.5, 20.5, "comprimé", null, null);
            // The second fill of a refilled order: the order allows 40 in all.
            fill(jdbc, UUID.randomUUID(), pharmacy, twentyRefilledOnce, "COMPLETED", 40, 40, "comprimé", null, null);
            // 30 tablets for 3 packs: counted in the order's unit, 3 of 3.
            fill(jdbc, UUID.randomUUID(), pharmacy, threePacks, "COMPLETED", 30, 30, "comprimé", 3, "plaquette");
            // Another unit than the order's, and no count in the order's unit: not comparable, not reported.
            fill(jdbc, UUID.randomUUID(), pharmacy, threePacks, "COMPLETED", 30, 30, "comprimé", null, null);
            fill(jdbc, UUID.randomUUID(), pharmacy, noQuantity, "COMPLETED", 99, 99, "comprimé", null, null);
            fill(jdbc, UUID.randomUUID(), pharmacy, twenty, "CANCELLED", 20, 60, "comprimé", null, null);
            fill(jdbc, aboveAsked, pharmacy, noQuantity, "COMPLETED", 10, 12, "comprimé", null, null);
            fill(jdbc, aboveOrder, pharmacy, twenty, "COMPLETED", 60, 60, "comprimé", null, null);
            fill(jdbc, aboveOrderInPacks, pharmacy, threePacks, "PARTIAL", 50, 50, "comprimé", 5, "plaquette");

            assertThat(found(WatchDataCheck.DISPENSED_ABOVE_PRESCRIBED))
                .containsExactlyInAnyOrder(aboveAsked, aboveOrder, aboveOrderInPacks);
        });
    }

    @Test
    void aRejectedControlRunFollowedByAResultReleasedWithoutOverrideIsFound() {
        UUID wrong = UUID.randomUUID();
        UUID wrongElsewhere = UUID.randomUUID();
        UUID wrongThenNotJudged = UUID.randomUUID();
        withoutParents(jdbc -> {
            LocalDateTime now = LocalDateTime.now();
            UUID glucose = testDefinition(jdbc, false, null);
            UUID sodium = testDefinition(jdbc, false, null);
            UUID potassium = testDefinition(jdbc, false, null);
            UUID urea = testDefinition(jdbc, false, null);
            UUID calcium = testDefinition(jdbc, false, null);
            UUID culture = testDefinition(jdbc, true, null);
            UUID qualitative = testDefinition(jdbc, false, "Négatif");
            UUID sentOut = testDefinition(jdbc, false, null);
            UUID sentIn = testDefinition(jdbc, false, null);
            UUID notJudged = testDefinition(jdbc, false, null);
            UUID magnesium = testDefinition(jdbc, false, null);
            UUID notJudgedRun = UUID.randomUUID();
            UUID otherLaboratory = UUID.randomUUID();

            // Rejected, then accepted, then released: the gate was open.
            controlRun(jdbc, UUID.randomUUID(), glucose, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            controlRun(jdbc, UUID.randomUUID(), glucose, HOSPITAL, "LOW_CONTROL", true, now.minusHours(4));
            result(jdbc, glucose, HOSPITAL, null, now.minusHours(3), null);
            // Rejected, and an accepted rerun given the same time but entered after it: the gate reads the rerun.
            UUID sameTime = testDefinition(jdbc, false, null);
            UUID rejectedAtThatTime = UUID.randomUUID();
            UUID rerunAtThatTime = UUID.randomUUID();
            controlRun(jdbc, rejectedAtThatTime, sameTime, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            controlRun(jdbc, rerunAtThatTime, sameTime, HOSPITAL, "LOW_CONTROL", true, now.minusHours(5));
            enteredAt(jdbc, rejectedAtThatTime, now.minusHours(5));
            enteredAt(jdbc, rerunAtThatTime, now.minusHours(5).plusMinutes(2));
            result(jdbc, sameTime, HOSPITAL, null, now.minusHours(3), null);
            // The other way round: the rejected run was entered after the accepted one of the same time, so it stands.
            UUID sameTimeRejectedLast = testDefinition(jdbc, false, null);
            UUID rejectedLast = UUID.randomUUID();
            UUID acceptedFirst = UUID.randomUUID();
            controlRun(jdbc, acceptedFirst, sameTimeRejectedLast, HOSPITAL, "LOW_CONTROL", true, now.minusHours(5));
            controlRun(jdbc, rejectedLast, sameTimeRejectedLast, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            enteredAt(jdbc, acceptedFirst, now.minusHours(5));
            enteredAt(jdbc, rejectedLast, now.minusHours(5).plusMinutes(2));
            result(jdbc, sameTimeRejectedLast, HOSPITAL, null, now.minusHours(3), null);
            // Rejected, then released with a recorded override: a person's documented decision.
            controlRun(jdbc, UUID.randomUUID(), sodium, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            result(jdbc, sodium, HOSPITAL, null, now.minusHours(3), "test");
            // Released before the run was rejected, and nothing after.
            controlRun(jdbc, UUID.randomUUID(), potassium, HOSPITAL, "LOW_CONTROL", false, now.minusHours(2));
            result(jdbc, potassium, HOSPITAL, null, now.minusHours(3), null);
            // Rejected, nothing released; and a result not released at all.
            controlRun(jdbc, UUID.randomUUID(), urea, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            result(jdbc, urea, HOSPITAL, null, null, null);
            // A culture, or a test with an expected answer, takes no control run: an old one on it holds nothing.
            controlRun(jdbc, UUID.randomUUID(), culture, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            result(jdbc, culture, HOSPITAL, null, now.minusHours(3), null);
            controlRun(jdbc, UUID.randomUUID(), qualitative, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            result(jdbc, qualitative, HOSPITAL, null, now.minusHours(3), null);
            // Rejected at this laboratory; the result was run at another one.
            controlRun(jdbc, UUID.randomUUID(), sentOut, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            result(jdbc, sentOut, HOSPITAL, otherLaboratory, now.minusHours(3), null);

            // A run that could not be judged (no target) is not a rejected run: it holds nothing.
            controlRun(jdbc, UUID.randomUUID(), notJudged, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            jdbc.update("UPDATE lab.qc_events SET evaluable = false WHERE test_definition_id = ?", notJudged);
            result(jdbc, notJudged, HOSPITAL, null, now.minusHours(3), null);

            // Rejected, then a run that could not be judged (not an accepted one), then released.
            controlRun(jdbc, wrongThenNotJudged, magnesium, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            controlRun(jdbc, notJudgedRun, magnesium, HOSPITAL, "LOW_CONTROL", true, now.minusHours(4));
            jdbc.update("UPDATE lab.qc_events SET evaluable = false WHERE id = ?", notJudgedRun);
            result(jdbc, magnesium, HOSPITAL, null, now.minusHours(3), null);
            // Rejected, an accepted run of the OTHER level only, then released.
            controlRun(jdbc, wrong, calcium, HOSPITAL, "LOW_CONTROL", false, now.minusHours(5));
            controlRun(jdbc, UUID.randomUUID(), calcium, HOSPITAL, "HIGH_CONTROL", true, now.minusHours(4));
            result(jdbc, calcium, HOSPITAL, null, now.minusHours(3), null);
            // Ordered elsewhere, run here, where the control was rejected; accepted only after the release.
            controlRun(jdbc, wrongElsewhere, sentIn, HOSPITAL, "HIGH_CONTROL", false, now.minusHours(5));
            result(jdbc, sentIn, otherLaboratory, HOSPITAL, now.minusHours(3), null);
            controlRun(jdbc, UUID.randomUUID(), sentIn, HOSPITAL, "HIGH_CONTROL", true, now.minusHours(1));

            assertThat(found(WatchDataCheck.RESULT_RELEASED_AFTER_REJECTED_QC))
                .containsExactlyInAnyOrder(wrong, wrongElsewhere, wrongThenNotJudged, rejectedLast);
        });
    }

    @Test
    void anActivationSmsTheOperatorCouldNotDeliverIsFound() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            LocalDateTime now = LocalDateTime.now();
            UUID role = role(jdbc, "ROLE_NURSE");
            // Every time of this case on the clock Hibernate stores, so that an hour apart is an hour apart.
            String sent = at(now.minusHours(3));
            // Accepted and delivered; accepted, no word since.
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, false, "123456", sent, null, null),
                "DELIVERED_TO_TERMINAL", now.minusHours(2), "ACTIVATION");
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, false, "123456", sent, null, null), "ACCEPTED",
                now.minusHours(2), "ACTIVATION");
            // Not delivered, but the person is in all the same; or the invitation was withdrawn.
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, true, null, sent, at(now), null), "DELIVERY_IMPOSSIBLE",
                now.minusHours(2), "ACTIVATION");
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, false, null, sent, null, null), "DELIVERY_IMPOSSIBLE",
                now.minusHours(2), "ACTIVATION");
            // Not delivered, and a newer code was sent since.
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, false, "123456", at(now.minusHours(1)), null, null),
                "DELIVERY_IMPOSSIBLE", now.minusHours(2), "ACTIVATION");
            // Not delivered, and the same code was sent again and accepted.
            UUID sentAgain = assignment(jdbc, role, false, "123456", sent, null, null);
            receipt(jdbc, UUID.randomUUID(), sentAgain, "DELIVERY_IMPOSSIBLE", now.minusHours(2), "ACTIVATION");
            receipt(jdbc, UUID.randomUUID(), sentAgain, "ACCEPTED", now.minusHours(1), "ACTIVATION");
            // Not delivered, and dealt with: the code was shown at the desk.
            UUID shown = assignment(jdbc, role, false, "123456", sent, null, null);
            receipt(jdbc, UUID.randomUUID(), shown, "DELIVERY_IMPOSSIBLE", now.minusHours(2), "ACTIVATION");
            delivery(jdbc, UUID.randomUUID(), shown, "SMS", "FAILED", true);
            jdbc.update("UPDATE security.activation_delivery_state SET resolved_at = " + at(now.minusMinutes(30))
                + " WHERE assignment_id = ?", shown);
            // Another kind of SMS.
            receipt(jdbc, UUID.randomUUID(), assignment(jdbc, role, false, "123456", sent, null, null),
                "DELIVERY_IMPOSSIBLE", now.minusHours(2), "OTHER");
            receipt(jdbc, wrong, assignment(jdbc, role, false, "123456", sent, null, null), "DELIVERY_IMPOSSIBLE",
                now.minusHours(2), "ACTIVATION");

            assertThat(found(WatchDataCheck.ACTIVATION_SMS_NOT_DELIVERED)).containsExactly(wrong);
        });
    }

    @Test
    void aStaffInvitationWhoseCodeIsDeadIsListedForInformation() {
        withoutParents(jdbc -> {
            UUID nurse = role(jdbc, "ROLE_NURSE");
            UUID patient = role(jdbc, "ROLE_PATIENT");
            // Sent an hour ago: the code still works. Taken up. Withdrawn (no code left). A patient's.
            UUID fresh = assignment(jdbc, nurse, false, "123456", "now() - interval '1 hour'", null, null);
            UUID takenUp = assignment(jdbc, nurse, true, null, "now() - interval '5 days'", "now() - interval '4 days'", null);
            UUID withdrawn = assignment(jdbc, nurse, false, null, "now() - interval '5 days'", null, null);
            UUID ofAPatient = assignment(jdbc, patient, false, "123456", "now() - interval '5 days'", null, null);
            UUID dead = assignment(jdbc, nurse, false, "123456", "now() - interval '5 days'", null, null);

            assertThat(found(WatchDataCheck.INVITATION_PAST_ITS_CODE)).contains(dead)
                .doesNotContain(fresh, takenUp, withdrawn, ofAPatient);
            assertThat(WatchDataCheck.INVITATION_PAST_ITS_CODE.kind()).isEqualTo(WatchDataCheck.Kind.INFORMATION);
        });
    }

    @Test
    void anActiveMedicineThatRecordsNoStrengthIsListedForInformation() {
        UUID none = UUID.randomUUID();
        UUID blank = UUID.randomUUID();
        withoutParents(jdbc -> {
            // The catalogue the migrations load is set aside: only these four are read.
            jdbc.update("UPDATE clinical.medication_catalog_items SET active = false");
            medicine(jdbc, UUID.randomUUID(), true, "500");
            medicine(jdbc, UUID.randomUUID(), false, null);
            medicine(jdbc, none, true, null);
            medicine(jdbc, blank, true, "  ");

            assertThat(found(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH)).containsExactlyInAnyOrder(none, blank);
            assertThat(WatchDataCheck.MEDICINE_WITHOUT_STRENGTH.kind()).isEqualTo(WatchDataCheck.Kind.INFORMATION);
        });
    }

    @Test
    void aRecordListedForInformationIsNotedAndNeverSaidToBeWrong() {
        UUID none = UUID.randomUUID();
        withoutParents(jdbc -> {
            jdbc.update("UPDATE clinical.medication_catalog_items SET active = false");
            medicine(jdbc, none, true, null);

            runner.round();

            assertThat(WatchDataCheckStates.of(runner))
                .filteredOn(state -> state.check() == WatchDataCheck.MEDICINE_WITHOUT_STRENGTH)
                .singleElement().satisfies(state -> {
                    assertThat(state.state()).isEqualTo(State.NOTED);
                    assertThat(state.hospitals()).singleElement()
                        .satisfies(hospital -> assertThat(hospital.recordIds()).containsExactly(none));
                });
        });
        runner.round();
    }

    @Test
    void aRoundSaysWhatEachCheckFoundByHospitalAndACleanCheckSaysClean() {
        UUID wrong = UUID.randomUUID();
        withoutParents(jdbc -> {
            transfusion(jdbc, wrong, 280, 999);

            runner.round();

            List<WatchDataCheckDTO> states = WatchDataCheckStates.of(runner);
            assertThat(states).extracting(WatchDataCheckDTO::check).containsExactly(WatchDataCheck.values());
            assertThat(states).filteredOn(state -> state.check() == WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)
                .singleElement().satisfies(state -> {
                    assertThat(state.state()).isEqualTo(State.FOUND);
                    assertThat(state.found()).isEqualTo(1);
                    assertThat(state.hospitals()).singleElement().satisfies(hospital -> {
                        assertThat(hospital.hospitalId()).isEqualTo(HOSPITAL);
                        assertThat(hospital.recordIds()).containsExactly(wrong);
                    });
                });
            assertThat(states).filteredOn(state -> state.check() != WatchDataCheck.TRANSFUSED_ABOVE_THE_BAG)
                .allSatisfy(WatchDataChecksIT::foundNothingWrong);
        });
        // Read again once the record is gone: the finding goes with it.
        runner.round();
        assertThat(WatchDataCheckStates.of(runner)).allSatisfy(WatchDataChecksIT::foundNothingWrong);
    }

    /**
     * Read, with no wrong record. A check that lists for information may list what the migrations load (a medicine of
     * the loaded catalogue with no strength): that is NOTED, and never FOUND.
     */
    private static void foundNothingWrong(WatchDataCheckDTO state) {
        if (state.check().kind() == WatchDataCheck.Kind.INFORMATION) {
            assertThat(state.state()).as(state.check().name()).isIn(State.CLEAN, State.NOTED);
        } else {
            assertThat(state.state()).as(state.check().name()).isEqualTo(State.CLEAN);
        }
    }

    /** The ids a check finds, each with the test hospital. */
    private List<UUID> found(WatchDataCheck check) {
        WatchDataCheckResult result = runner.read(check);
        assertThat(result.failed()).as("the check could be read").isFalse();
        assertThat(result.rows()).allSatisfy(row -> assertThat(row.hospitalId()).isEqualTo(HOSPITAL));
        return result.rows().stream().map(WatchDataCheckRow::recordId).toList();
    }

    private static UUID invoice(JdbcTemplate jdbc, UUID id, String status, int total, int paid, int refunded) {
        jdbc.update("INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, "
            + "due_date, total_amount, amount_paid, amount_refunded, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, current_date, current_date, ?, ?, ?, ?, now(), now())", id, PATIENT, HOSPITAL,
            id.toString(), total, paid, refunded, status);
        return id;
    }

    private static void line(JdbcTemplate jdbc, UUID invoice, int price) {
        jdbc.update("INSERT INTO billing.invoice_items (id, billing_invoice_id, assignment_id, item_description, "
            + "item_category, quantity, unit_price, total_price, created_at, updated_at) "
            + "VALUES (?, ?, ?, 'test', 'GENERAL', 1, ?, ?, now(), now())", UUID.randomUUID(), invoice, UUID.randomUUID(),
            price, price);
    }

    private static void adjustment(JdbcTemplate jdbc, UUID invoice, int amount, boolean reversed) {
        jdbc.update("INSERT INTO billing.invoice_adjustments (id, invoice_id, adjustment_type, amount, reason, reversed_at) "
            + "VALUES (?, ?, 'DISCOUNT', ?, 'test', " + (reversed ? "now()" : "NULL") + ")", UUID.randomUUID(), invoice,
            amount);
    }

    private static void transfusion(JdbcTemplate jdbc, UUID id, int bagMl, Integer givenMl) {
        UUID bag = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.blood_units (id, hospital_id, unit_number, product_type, abo_group, rh_factor, "
            + "volume_ml, expires_on, status) VALUES (?, ?, ?, 'RED_CELLS', 'O', 'POSITIVE', ?, current_date + 10, "
            + "'TRANSFUSED')", bag, HOSPITAL, bag.toString().substring(0, 20), bagMl);
        jdbc.update("INSERT INTO clinical.transfusion_administrations (id, request_id, blood_unit_id, patient_id, "
            + "hospital_id, status, started_at, volume_transfused_ml) VALUES (?, ?, ?, ?, ?, 'COMPLETED', "
            + "now() - interval '1 hour', ?)", id, UUID.randomUUID(), bag, PATIENT, HOSPITAL, givenMl);
    }

    private static void qcRun(JdbcTemplate jdbc, UUID id, boolean accepted, Double targetMean, String sdFlag,
                              String westgardRule) {
        jdbc.update("INSERT INTO lab.qc_events (id, hospital_id, qc_level, measured_value, expected_value, passed, "
            + "recorded_at, target_mean, target_sd, sd_flag, westgard_rule) VALUES (?, ?, 'LOW_CONTROL', 5.1, 5.0, ?, "
            + "now() - interval '1 hour', ?, ?, ?, ?)", id, HOSPITAL, accepted, targetMean, targetMean == null ? null : 0.2,
            sdFlag, westgardRule);
    }

    private static void admission(JdbcTemplate jdbc, UUID id, UUID patient, String status, String admittedAt,
                                  String dischargedAt) {
        jdbc.update("INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time, "
            + "actual_discharge_date_time, chief_complaint, acuity_level, admission_type, status, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, " + admittedAt + ", " + (dischargedAt == null ? "NULL" : dischargedAt)
            + ", 'test', 'LEVEL_3_MAJOR', 'EMERGENCY', ?, now(), now())", id, patient, HOSPITAL, UUID.randomUUID(), status);
    }

    /** Dates the stays a patient has so far as recorded then: a stay is otherwise recorded now. */
    private static void recordedAt(JdbcTemplate jdbc, UUID patient, String when) {
        jdbc.update("UPDATE public.admissions SET created_at = " + when + " WHERE patient_id = ?", patient);
    }

    private static void stock(JdbcTemplate jdbc, UUID id, UUID pharmacy, int onHand) {
        jdbc.update("INSERT INTO clinical.inventory_items (id, pharmacy_id, medication_catalog_id, quantity_on_hand) "
            + "VALUES (?, ?, ?, ?)", id, pharmacy, UUID.randomUUID(), onHand);
    }

    private static void message(JdbcTemplate jdbc, UUID id, String status, LocalDateTime dueAt) {
        jdbc.update("INSERT INTO clinical.patient_notification_deliveries (id, hospital_id, patient_id, event_type, "
            + "subject_id, channel, idempotency_key, status, next_attempt_at, created_at, updated_at) "
            + "VALUES (?, ?, ?, 'APPOINTMENT_REMINDER', ?, 'SMS', ?, ?, ?, now(), now())", id, HOSPITAL,
            PATIENT, UUID.randomUUID(), id.toString(), status, stored(dueAt));
    }

    private static void hungBag(JdbcTemplate jdbc, UUID id, String bagStatus, String status) {
        UUID bag = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.blood_units (id, hospital_id, unit_number, product_type, abo_group, rh_factor, "
            + "volume_ml, expires_on, status) VALUES (?, ?, ?, 'RED_CELLS', 'O', 'POSITIVE', 280, current_date + 10, ?)",
            bag, HOSPITAL, bag.toString().substring(0, 20), bagStatus);
        jdbc.update("INSERT INTO clinical.transfusion_administrations (id, request_id, blood_unit_id, patient_id, "
            + "hospital_id, status, started_at, volume_transfused_ml) VALUES (?, ?, ?, ?, ?, ?, "
            + "now() - interval '1 hour', 100)", id, UUID.randomUUID(), bag, PATIENT, HOSPITAL, status);
    }

    /** A bag hung at that time on a crossmatch marked (or not) at another, with or without an emergency release. */
    private static void hungOnCrossmatch(JdbcTemplate jdbc, UUID id, LocalDateTime hungAt, LocalDateTime markedAt,
                                         LocalDateTime releasedAt) {
        UUID bag = UUID.randomUUID();
        UUID request = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.blood_units (id, hospital_id, unit_number, product_type, abo_group, rh_factor, "
            + "volume_ml, expires_on, status) VALUES (?, ?, ?, 'RED_CELLS', 'O', 'POSITIVE', 280, current_date + 10, "
            + "'TRANSFUSED')", bag, HOSPITAL, bag.toString().substring(0, 20));
        jdbc.update("INSERT INTO clinical.transfusion_crossmatches (id, request_id, blood_unit_id, hospital_id, compatible, "
            + "performed_at, invalidated_at, invalidation_reason) VALUES (?, ?, ?, ?, true, ?, ?, ?)", UUID.randomUUID(),
            request, bag, HOSPITAL, stored(hungAt.minusHours(10)), markedAt == null ? null : stored(markedAt),
            markedAt == null ? null : "PATIENT_GROUP_CHANGED");
        if (releasedAt != null) {
            jdbc.update("INSERT INTO clinical.emergency_blood_releases (id, request_id, blood_unit_id, hospital_id, "
                + "release_type, issued_at) VALUES (?, ?, ?, ?, 'UNCROSSMATCHED', ?)", UUID.randomUUID(), request, bag,
                HOSPITAL, stored(releasedAt));
        }
        jdbc.update("INSERT INTO clinical.transfusion_administrations (id, request_id, blood_unit_id, patient_id, "
            + "hospital_id, status, started_at, volume_transfused_ml) VALUES (?, ?, ?, ?, ?, 'COMPLETED', ?, 100)", id,
            request, bag, PATIENT, HOSPITAL, stored(hungAt));
    }

    private static void dose(JdbcTemplate jdbc, UUID id, String status, UUID giver, String givenAt) {
        jdbc.update("INSERT INTO clinical.medication_administration_records (id, prescription_id, patient_id, hospital_id, "
            + "medication_name, scheduled_time, status, administered_by_staff_id, administered_at, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, 'test', now() - interval '2 hours', ?, ?, " + (givenAt == null ? "NULL" : givenAt)
            + ", now(), now())", id, UUID.randomUUID(), PATIENT, HOSPITAL, status, giver);
    }

    /** The role of that code: the one the migrations load, else a new one. */
    private static UUID role(JdbcTemplate jdbc, String code) {
        List<UUID> known = jdbc.queryForList("SELECT id FROM security.roles WHERE upper(code) = ?", UUID.class, code);
        if (!known.isEmpty()) {
            return known.get(0);
        }
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO security.roles (id, code, name, created_at, updated_at) VALUES (?, ?, ?, now(), now())",
            id, code, code);
        return id;
    }

    private static UUID assignment(JdbcTemplate jdbc, UUID role, boolean active, String code, String codeSentAt,
                                   String verifiedAt, String smsAcceptedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, assigned_at, "
            + "is_active, confirmation_code, confirmation_sent_at, confirmation_verified_at, activation_sms_accepted_at, "
            + "created_at, updated_at) VALUES (?, ?, ?, ?, now(), ?, ?, " + orNull(codeSentAt) + ", " + orNull(verifiedAt)
            + ", " + orNull(smsAcceptedAt) + ", now(), now())", id, UUID.randomUUID(), role, HOSPITAL, active, code);
        return id;
    }

    private static String orNull(String sql) {
        return sql == null ? "NULL" : sql;
    }

    private static void staff(JdbcTemplate jdbc, UUID id, boolean active, UUID assignment) {
        jdbc.update("INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, job_title, employment_type, "
            + "license_number, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'TECHNICIAN', 'FULL_TIME', ?, now(), now())",
            id, UUID.randomUUID(), HOSPITAL, assignment, active, id.toString().substring(0, 20));
    }

    private static void shift(JdbcTemplate jdbc, UUID staff, String status, String day) {
        jdbc.update("INSERT INTO hospital.staff_shifts (id, staff_id, hospital_id, scheduled_by_user_id, shift_date, "
            + "start_time, end_time, shift_type, status, published, created_at, updated_at) VALUES (?, ?, ?, ?, " + day
            + ", '08:00', '16:00', 'FLEX', ?, true, now(), now())", UUID.randomUUID(), staff, HOSPITAL, UUID.randomUUID(),
            status);
    }

    private static void receipt(JdbcTemplate jdbc, UUID id, UUID assignment, String state, LocalDateTime acceptedAt,
                                String purpose) {
        jdbc.update("INSERT INTO platform.sms_delivery_receipts (id, provider, provider_message_id, purpose, hospital_id, "
            + "assignment_id, state, accepted_at, state_changed_at, receipt_count, created_at, updated_at) "
            + "VALUES (?, 'TEST', ?, ?, ?, ?, ?, ?, ?, 1, now(), now())", id, id.toString(), purpose, HOSPITAL, assignment,
            state, stored(acceptedAt), stored(acceptedAt));
    }

    private static UUID till(JdbcTemplate jdbc, UUID id, String status, String closedAt, int round) {
        jdbc.update("INSERT INTO billing.cash_sessions (id, hospital_id, cashier_user_id, till, business_date, status, "
            + "opened_at, close_round, closed_at) VALUES (?, ?, ?, 'BILLING', current_date - 3, ?, now() - interval '4 days', "
            + "?, " + orNull(closedAt) + ")", id, HOSPITAL, UUID.randomUUID(), status, round);
        return id;
    }

    private static void count(JdbcTemplate jdbc, UUID till, int round, int difference) {
        jdbc.update("INSERT INTO billing.cash_session_counts (id, session_id, close_round, method, expected_amount, "
            + "counted_amount, difference, counted_by) VALUES (?, ?, ?, 'CASH', ?, 1000, ?, ?)", UUID.randomUUID(), till,
            round, 1000 - difference, difference, UUID.randomUUID());
    }

    private static UUID prescription(JdbcTemplate jdbc, Integer quantity, String unit, int refillsUsed) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO clinical.prescriptions (id, patient_id, staff_id, encounter_id, hospital_id, assignment_id, "
            + "medication_name, status, quantity, quantity_unit, refills_used, allergies_reviewed, "
            + "contraindications_reviewed, controlled_substance, inpatient_order, interactions_reviewed, requires_cosign, "
            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, 'test', 'SIGNED', ?, ?, ?, false, false, false, false, "
            + "false, false, now(), now())", id, PATIENT, UUID.randomUUID(), UUID.randomUUID(), HOSPITAL, UUID.randomUUID(),
            quantity, unit, refillsUsed);
        return id;
    }

    private static void fill(JdbcTemplate jdbc, UUID id, UUID pharmacy, UUID prescription, String status, double asked,
                             double given, String unit, Integer orderQuantity, String orderUnit) {
        jdbc.update("INSERT INTO clinical.dispenses (id, prescription_id, patient_id, pharmacy_id, dispensed_by, "
            + "medication_name, quantity_requested, quantity_dispensed, unit, order_quantity, order_unit, status, "
            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'test', ?, ?, ?, ?, ?, ?, now(), now())", id, prescription,
            PATIENT, pharmacy, UUID.randomUUID(), asked, given, unit, orderQuantity, orderUnit,
            status);
    }

    private static UUID testDefinition(JdbcTemplate jdbc, boolean culture, String expectedResult) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO lab.lab_test_definitions (id, test_code, name, is_active, culture, expected_result, "
            + "created_at, updated_at) VALUES (?, ?, 'test', true, ?, ?, now(), now())", id,
            id.toString().substring(0, 30), culture, expectedResult);
        return id;
    }

    private static void controlRun(JdbcTemplate jdbc, UUID id, UUID test, UUID laboratory, String level, boolean accepted,
                                   LocalDateTime at) {
        jdbc.update("INSERT INTO lab.qc_events (id, hospital_id, test_definition_id, qc_level, measured_value, "
            + "expected_value, passed, recorded_at) VALUES (?, ?, ?, ?, 5.1, 5.0, ?, ?)", id, laboratory, test, level,
            accepted, stored(at));
    }

    /** When the row of that control run was created: what the gate falls back on between two runs of one time. */
    private static void enteredAt(JdbcTemplate jdbc, UUID run, LocalDateTime at) {
        jdbc.update("UPDATE lab.qc_events SET created_at = ? WHERE id = ?", stored(at), run);
    }

    /** A result of that test ordered at one hospital and, when named, run at another; released at that time or not at all. */
    private static void result(JdbcTemplate jdbc, UUID test, UUID orderedAt, UUID performedAt, LocalDateTime releasedAt,
                               String override) {
        UUID order = UUID.randomUUID();
        jdbc.update("INSERT INTO lab.lab_orders (id, patient_id, ordering_staff_id, lab_test_definition_id, order_datetime, "
            + "status, priority, clinical_indication, order_channel, documentation_shared_with_lab, standing_order, "
            + "assignment_id, hospital_id, performing_hospital_id, created_at, updated_at) VALUES (?, ?, ?, ?, now(), "
            + "'COMPLETED', 'ROUTINE', 'test', 'ELECTRONIC', false, false, ?, ?, ?, now(), now())", order, PATIENT,
            UUID.randomUUID(), test, UUID.randomUUID(), orderedAt, performedAt);
        jdbc.update("INSERT INTO lab.lab_results (id, lab_order_id, result_value, result_date, assignment_id, actor_type, "
            + "acknowledged, released, released_at, qc_override_reason, created_at, updated_at) VALUES (?, ?, '5', now(), ?, "
            + "'USER', false, ?, ?, ?, now(), now())", UUID.randomUUID(), order, UUID.randomUUID(), releasedAt != null,
            releasedAt == null ? null : stored(releasedAt), override);
    }

    private static void delivery(JdbcTemplate jdbc, UUID id, UUID assignment, String channel, String outcome,
                                 boolean resolved) {
        jdbc.update("INSERT INTO security.activation_delivery_state (id, assignment_id, hospital_id, channel, outcome, "
            + "attempted_at, attempt_count, resolved_at, resolution, created_at, updated_at) VALUES (?, ?, ?, ?, ?, "
            + "now() - interval '90 minutes', 1, " + (resolved ? "now(), 'CODE_SHOWN'" : "NULL, NULL") + ", now(), now())",
            id, assignment, HOSPITAL, channel, outcome);
    }

    private static void medicine(JdbcTemplate jdbc, UUID id, boolean active, String strength) {
        jdbc.update("INSERT INTO clinical.medication_catalog_items (id, hospital_id, code, name_fr, generic_name, active, "
            + "strength, created_at, updated_at) VALUES (?, ?, ?, 'test', 'test', ?, ?, now(), now())", id, HOSPITAL,
            id.toString().substring(0, 20), active, strength);
    }

    /** That time as SQL, on the clock Hibernate stores. */
    private static String at(LocalDateTime time) {
        return "TIMESTAMP '" + stored(time).withNano(0) + "'";
    }

    /** Hibernate keeps times in UTC (hibernate.jdbc.time_zone); a plain insert has to do the same. */
    private static LocalDateTime stored(LocalDateTime at) {
        return at.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /** Rows without the patients, hospitals and people they name, gone again at the end. */
    private void withoutParents(Consumer<JdbcTemplate> work) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute("SET LOCAL session_replication_role = replica");
            work.accept(jdbcTemplate);
        });
    }
}
