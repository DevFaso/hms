package com.example.hms.architecture;

import com.example.hms.controller.pharmacy.DispenseBillingDeferralController;
import com.example.hms.controller.pharmacy.InventoryController;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.testsupport.SourceScan;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Policy rule 6 (provisional, owner decision 2026-11-20; V345): « à facturer » is an exception somebody else
 * approves. The class this guards: a fill that leaves the pharmacy with money due on the word of the person handing
 * it over, with nobody behind it. #1239 gave the counter a reason box; the report asks for an approver.
 *
 * <p>Three things hold it, each checked against the code:
 * <ul>
 *   <li>a fill is marked deferred in ONE place, the deferral gate, which writes it only with a deferral row
 *       (approved by another person, an urgency override that finance reviews, or the open stay);</li>
 *   <li>a fill is completed on exactly two paths (the one-step fill and the hand-over) and both go through that
 *       gate; a third path fails here until it does too;</li>
 *   <li>nobody of the pharmacy approves or reviews: the roles are read from the role checks themselves.</li>
 * </ul>
 */
@DisplayName("No fill leaves « à facturer » without a deferral somebody else answers for (policy rule 6)")
class DeferredBillingGuardTest {

    @Test
    void financePriceWriteAcceptsNoStockOrFreeSupplyFields() throws NoSuchMethodException {
        Method write = InventoryController.class.getMethod("setSalePrice", UUID.class, InventoryController.SalePrice.class);
        assertThat(write.getAnnotation(PreAuthorize.class).value())
            .isEqualTo("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'ACCOUNTANT','HOSPITAL_ADMIN')");
        assertThat(InventoryController.SalePrice.class.getRecordComponents())
            .extracting(java.lang.reflect.RecordComponent::getName)
            .containsExactlyInAnyOrder("unitPrice", "priceChangeReason");
    }


    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final String GATE = "DispenseBillingDeferralService.java";
    private static final Pattern MARKS_A_FILL_DEFERRED = Pattern.compile(
        "\\.setBillingDeferredReason\\(|\\.setBillingDeferredBy\\(|\\.setBillingDeferredAt\\(|\\.setBillingDeferralId\\("
            + "|\\.setBillingDeferredAmount\\(");

    /**
     * Review of #1244 (HIGH): what takes money off a fill's charge at the counter, by name. A claim "sent to the
     * payer" used to be one, and a pharmacist alone could create and submit a claim for the whole charge: nothing
     * was due, so the gate was never asked. Every source is listed here with who stands behind it; a new one fails
     * until somebody names it and says who.
     */
    private static final java.util.Map<String, String> COVER_SOURCES = java.util.Map.of(
        "paymentRepository.sumPostedForDispense(", "money the checkout took and posted",
        "FillClaimCover.coveredFor(", "a claim a money desk, other than the dispenser, stands behind",
        // QA R97-15: the insurer's share is a receivable once the patient paid theirs. Behind it: the desk that
        // recorded the coverage and the price roles that wrote the plan's rules; never a claim, never the dispenser.
        "fillCoverShare.planReceivable(", "the share the plan of the patient's recorded coverage pays by its rules");

    /** A call that reads money or a claim for a fill: a repository read, or the claim-cover rule. */
    private static final Pattern COVER_READ = Pattern.compile(
        "\\b(?:\\w+Repository\\.(?:sum|find|count|exists)\\w*ForDispense\\(|\\w+Repository\\.findByDispense\\w*\\("
            + "|FillClaimCover\\.coveredFor\\(|fillCoverShare\\.planReceivable\\()");
    private static final Pattern COMPLETES_A_PREPARED_FILL = Pattern.compile("\\.completePreparedFill\\(");

    /** The roles of the pharmacy: whoever holds only these never approves, grants or reviews. */
    private static final Set<String> PHARMACY_ROLES =
        Set.of("PHARMACIST", "PHARMACY_VERIFIER", "INVENTORY_CLERK", "STORE_MANAGER");

    @Test
    @DisplayName("only the deferral gate marks a fill deferred")
    void onlyTheGateMarksAFillDeferred() throws IOException {
        List<String> writers = new ArrayList<>();
        for (Path file : javaFiles()) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (MARKS_A_FILL_DEFERRED.matcher(code).find()) {
                writers.add(file.getFileName().toString());
            }
        }
        assertThat(writers)
            .as("a fill's « à facturer » columns are written outside the deferral gate: a fill could be marked "
                + "deferred with no deferral row, so with no approver (policy rule 6)" + SourceScan.MANDATE)
            .containsExactly(GATE);
    }

    @Test
    @DisplayName("both paths that complete a fill go through the gate, and there is no third")
    void everyCompletionGoesThroughTheGate() throws IOException {
        List<String> completers = new ArrayList<>();
        for (Path file : javaFiles()) {
            if (file.toString().replace('\\', '/').contains("/repository/")) {
                continue;
            }
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (COMPLETES_A_PREPARED_FILL.matcher(code).find()) {
                completers.add(file.getFileName().toString());
            }
        }
        assertThat(completers)
            .as("a new class hands a prepared fill over: it must pass the deferral gate too" + SourceScan.MANDATE)
            .containsExactly("DispenseServiceImpl.java");

        String service = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/DispenseServiceImpl.java"), StandardCharsets.UTF_8));
        String handOver = between(service, "public DispenseResponseDTO handOver(", "public DispenseResponseDTO cancelReady(");
        String oneStep = between(service, "public DispenseResponseDTO createDispenseTransactionally(",
            "dispenseRepository.save(dispense)");
        assertThat(handOver).as("the hand-over asks the gate before it completes the fill")
            .contains("requirePaidCoveredOrDeferred(")
            .matches(body -> body.indexOf("requirePaidCoveredOrDeferred(") < body.indexOf("completePreparedFill("));
        assertThat(oneStep).as("the one-step fill asks the gate before it is saved").contains("requireFreeOrDeferred(");
        assertThat(service).as("both reach the one gate").contains("billingDeferrals.admit(");
        assertThat(count(service, "billingDeferrals.admit(")).isEqualTo(1);
        // Review of #1284: the gate is told the fill's money (charge, paid by the patient), so a third-party cover
        // checks the patient share on what the patient paid, never on what a claim took off. Both paths pass it.
        assertThat(service).as("the one gate call passes the fill's money")
            .contains("billingDeferrals.admit(prescription, hospitalId, due, choice, actor, claimGap, money)");
        assertThat(count(service, "new DispenseBillingDeferralService.FillMoney("))
            .as("the hand-over and the one-step fill each tell the gate the fill's money, and the release of an "
                + "unpriced fill (review of #1380) tells it there is none").isEqualTo(3);
        assertThat(between(service, "DispenseBillingDeferral releaseUnpriced(", "private void afterUnpricedRelease("))
            .as("an unpriced fill leaves on an urgency override or an open stay, never on an approved deferral")
            .contains("new DispenseBillingDeferralService.Choice(null, urgencyReason)")
            .contains("new DispenseBillingDeferralService.FillMoney(BigDecimal.ZERO, BigDecimal.ZERO)");
        assertThat(between(service, "DispenseBillingDeferral requirePaidCoveredOrDeferred(",
                "private void closeDeferralsOfSettledOrder("))
            .contains("new DispenseBillingDeferralService.FillMoney(settlement.charge(), settlement.paid())");
    }

    @Test
    @DisplayName("whoever holds only pharmacy roles approves, grants and reviews nothing")
    void thePharmacyNeverApproves() {
        UUID user = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        for (String role : PHARMACY_ROLES) {
            RoleValidator roles = rolesOf(Set.of(role));
            assertThat(roles.canApproveThirdPartyCover(user, hospital)).as(role + " checks a third-party cover").isFalse();
            assertThat(roles.canApproveOutpatientCredit(user, hospital)).as(role + " grants a credit").isFalse();
            assertThat(roles.canReviewDispenseBillingOverride(user, hospital)).as(role + " reviews an override").isFalse();
        }
        // Billing can request a deferral, but only accounting or the hospital admin decides it.
        assertThat(rolesOf(Set.of("BILLING_SPECIALIST")).canApproveThirdPartyCover(user, hospital)).isFalse();
        assertThat(rolesOf(Set.of("BILLING_SPECIALIST")).canApproveOutpatientCredit(user, hospital)).isFalse();
        for (String role : List.of("ACCOUNTANT", "HOSPITAL_ADMIN")) {
            assertThat(rolesOf(Set.of(role)).canApproveThirdPartyCover(user, hospital)).isTrue();
            assertThat(rolesOf(Set.of(role)).canApproveOutpatientCredit(user, hospital)).isTrue();
            assertThat(rolesOf(Set.of(role)).canReviewDispenseBillingOverride(user, hospital)).isTrue();
        }
        // The override is the counter's: a pharmacist or a hospital admin, never a verifier or a clerk.
        assertThat(rolesOf(Set.of("PHARMACIST")).canOverrideDispenseBillingForUrgency(user, hospital)).isTrue();
        assertThat(rolesOf(Set.of("PHARMACY_VERIFIER")).canOverrideDispenseBillingForUrgency(user, hospital)).isFalse();
        assertThat(rolesOf(Set.of("SUPER_ADMIN")).canApproveOutpatientCredit(user, hospital))
            .as("never the super-admin alone").isFalse();
    }

    @Test
    @DisplayName("the decision endpoints admit no pharmacy role at the door")
    void theDecisionEndpointsShutThePharmacyOut() {
        Set<String> decided = new TreeSet<>();
        for (Method method : DispenseBillingDeferralController.class.getDeclaredMethods()) {
            PostMapping mapping = method.getAnnotation(PostMapping.class);
            if (mapping == null || mapping.value().length == 0) {
                continue;
            }
            String path = mapping.value()[0];
            if (path.endsWith("/approve") || path.endsWith("/reject") || path.endsWith("/review")) {
                decided.add(path);
                String gate = method.getAnnotation(PreAuthorize.class).value();
                if (!path.endsWith("/review")) {
                    assertThat(gate).contains("'ACCOUNTANT'", "'HOSPITAL_ADMIN'").doesNotContain("'BILLING_SPECIALIST'");
                }
                assertThat(PHARMACY_ROLES).as(path + " admits a pharmacy role: " + gate)
                    .noneMatch(role -> gate.contains("'" + role + "'"));
            }
        }
        assertThat(decided).containsExactly("/{id}/approve", "/{id}/reject", "/{id}/review");
    }

    /** A validator over a user who holds exactly {@code held} at the hospital asked about. */
    @Test
    @DisplayName("R107-08: pharmacy and billing actions require their listed assignment at this hospital")
    void configurationRoleMatrix() {
        UUID user = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        UUID elsewhere = UUID.randomUUID();
        for (String role : List.of("PHARMACIST", "STORE_MANAGER", "INVENTORY_CLERK", "PHARMACY_VERIFIER",
                "ACCOUNTANT", "BILLING_SPECIALIST", "HOSPITAL_ADMIN", "SUPER_ADMIN", "DOCTOR")) {
            UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
            when(assignments.existsActiveByUserAndHospitalAndAnyRoleCode(any(), any(), anySet())).thenAnswer(call -> {
                Set<String> codes = call.getArgument(2);
                return user.equals(call.getArgument(0)) && hospital.equals(call.getArgument(1)) && codes.contains(role);
            });
            RoleValidator roles = new RoleValidator(assignments, mock(ActingScopeResolver.class));
            for (UUID target : List.of(hospital, elsewhere)) {
                boolean here = target.equals(hospital);
                boolean admin = role.equals("HOSPITAL_ADMIN");
                boolean store = admin || role.equals("STORE_MANAGER");
                boolean finance = admin || role.equals("ACCOUNTANT");
                boolean billing = finance || role.equals("BILLING_SPECIALIST");
                boolean pharmacist = role.equals("PHARMACIST");
                assertThat(roles.canSetPharmacyPrice(user, target)).as("sale price: %s", role).isEqualTo(here && finance);
                assertThat(roles.canSetFreeOfCharge(user, target)).as("free supply: %s", role).isEqualTo(here && store);
                assertThat(roles.canMaintainPriceList(user, target)).as("tariffs: %s", role).isEqualTo(here && (admin || role.equals("ACCOUNTANT")));
                assertThat(roles.canOverrideTariff(user, target)).as("override: %s", role).isEqualTo(here && (admin || role.equals("BILLING_SPECIALIST")));
                assertThat(roles.canSetHospitalBillingPolicy(user, target)).as("policy: %s", role).isEqualTo(here && admin);
                assertThat(roles.canRequestDispenseBillingDeferral(user, target)).as("request: %s", role).isEqualTo(here && (billing || pharmacist));
                assertThat(roles.canApproveThirdPartyCover(user, target)).as("cover: %s", role).isEqualTo(here && finance);
                assertThat(roles.canApproveOutpatientCredit(user, target)).as("credit: %s", role).isEqualTo(here && finance);
                assertThat(roles.canReviewDispenseBillingOverride(user, target)).as("review: %s", role).isEqualTo(here && billing);
                assertThat(roles.canOverrideDispenseBillingForUrgency(user, target)).as("urgency: %s", role).isEqualTo(here && (pharmacist || admin));
            }
        }
    }

    private static RoleValidator rolesOf(Set<String> held) {
        UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
        when(assignments.existsActiveByUserAndHospitalAndAnyRoleCode(any(), any(), anySet())).thenAnswer(asked -> {
            Set<String> codes = asked.getArgument(2);
            return held.stream().anyMatch(role -> codes.contains(role) || codes.contains("ROLE_" + role));
        });
        return new RoleValidator(assignments, mock(ActingScopeResolver.class));
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }

    private static String between(String code, String from, String to) {
        int start = code.indexOf(from);
        int end = code.indexOf(to, start + from.length());
        assertThat(start).as("found: " + from).isNotNegative();
        assertThat(end).as("found: " + to).isGreaterThan(start);
        return code.substring(start, end + to.length());
    }

    private static int count(String code, String what) {
        int n = 0;
        for (int at = code.indexOf(what); at >= 0; at = code.indexOf(what, at + what.length())) {
            n++;
        }
        return n;
    }

    @Test
    @DisplayName("review of #1244: every source of cover at the counter is named, and a claim counts only through the claim-cover rule")
    void everyCoverSourceIsNamed() throws IOException {
        String service = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/DispenseServiceImpl.java"), StandardCharsets.UTF_8));
        String settlement = between(service, "private FillSettlement settlementOf(", "return new FillSettlement(");
        Set<String> read = new TreeSet<>();
        java.util.regex.Matcher calls = COVER_READ.matcher(settlement);
        while (calls.find()) {
            read.add(calls.group());
        }
        assertThat(read)
            .as("the counter takes something off a fill's charge that this guard does not name: say what it is "
                + "and who stands behind it (a claim the pharmacist sent alone covered a whole fill)"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(COVER_SOURCES.keySet());
        assertThat(service).as("what is owed is the charge less the named cover, nothing else")
            .contains("record FillSettlement(BigDecimal charge, BigDecimal paid, BigDecimal claimed, BigDecimal planShare)")
            .contains("charge.subtract(paid).subtract(claimed.max(planShare)).max(BigDecimal.ZERO)");

        // The bare sum of claims "sent" is gone, and nobody but the claim-cover rule reads a fill's claims by state.
        List<String> rawSum = new ArrayList<>();
        List<String> claimReaders = new ArrayList<>();
        for (Path file : javaFiles()) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (code.contains("sumSentForDispense")) {
                rawSum.add(file.getFileName().toString());
            }
            if (code.contains(".findByDispenseIdAndClaimStatusIn(")) {
                claimReaders.add(file.getFileName().toString());
            }
        }
        assertThat(rawSum).as("a claim sent is not cover by itself").isEmpty();
        assertThat(claimReaders).containsExactly("FillClaimCover.java");

        // The reconciliation and the « still due » balance ask the same question as the gate.
        for (String sameQuestion : List.of("service/pharmacy/PharmacyReconciliationService.java",
                "service/pharmacy/DeferredFillBalance.java")) {
            String code = SourceScan.stripComments(Files.readString(MAIN.resolve(sameQuestion), StandardCharsets.UTF_8));
            assertThat(code).as(sameQuestion).contains("FillClaimCover.coveredFor(").doesNotContain("sumLiveForDispense(");
            // QA R97-15: a day already closed reads the plan's share recorded on the fill at hand-over (V651). The
            // plan read again today is nil once the insurer refuses the claim, or after the coverage is edited: the
            // closed day's fill would turn into an unpaid hand-over after the fact.
            assertThat(code).as(sameQuestion + " reads the plan's share live: read the figure recorded on the fill "
                    + "at hand-over (Dispense.insurerShareLeftOn)" + SourceScan.MANDATE)
                .contains(".insurerShareLeftOn(").doesNotContain("planReceivable(");
        }
    }

    @Test
    @DisplayName("QA R97-15: the plan's share a fill leaves on is recorded, and its claim drafted, by the hand-over alone")
    void thePlanShareIsRecordedAndClaimedAtHandOver() throws IOException {
        List<String> writers = new ArrayList<>();
        for (Path file : javaFiles()) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (code.contains(".setInsurerShareAtHandOver(")) {
                writers.add(file.getFileName().toString());
            }
        }
        assertThat(writers).as("the share a fill left on is written once, when it leaves: a later write would "
                + "rewrite closed days" + SourceScan.MANDATE).containsExactly("HandOverInsurerReceivable.java");

        String receivable = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/HandOverInsurerReceivable.java"), StandardCharsets.UTF_8));
        assertThat(receivable).as("the claim is a draft, one per fill: a money desk sends it")
            .contains("existsByDispenseIdAndClaimStatusNot(", ".claimStatus(PharmacyClaimStatus.DRAFT)")
            .doesNotContain("SUBMITTED)", "setVouchedBy(", "setSubmittedAt(");

        // The hand-over calls it after its conditional update succeeded (never on a replay), with the counter's figures.
        String service = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/DispenseServiceImpl.java"), StandardCharsets.UTF_8));
        int completes = service.indexOf(".completePreparedFill(");
        int replay = service.indexOf("isHandOverReplay(dispense)", completes);
        int records = service.indexOf("handOverInsurerReceivable.record(dispense, settlement.charge(), "
            + "settlement.paid(), settlement.planShare(),");
        assertThat(completes).isNotNegative();
        assertThat(replay).isGreaterThan(completes);
        assertThat(records).as("the hand-over records the plan's share and drafts its claim" + SourceScan.MANDATE)
            .isGreaterThan(replay);
        assertThat(count(service, "handOverInsurerReceivable.record(")).isEqualTo(1);
    }

    @Test
    @DisplayName("review round 2 of #1244: cover reads only what was recorded, never today's roles nor who touched the claim last")
    void coverReadsOnlyWhatWasRecorded() throws IOException {
        String cover = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/FillClaimCover.java"), StandardCharsets.UTF_8));
        assertThat(cover).as("the cover reads the vouchers recorded on the claim").contains("getVouchedBy()",
            "getSecondVouchedBy()");
        // A billing clerk who left the hospital, or a pharmacist recording the insurer's payment after the
        // hand-over, turned fills of closed days into unpaid differences: a live fact was read here.
        for (String live : List.of("RoleValidator", "AssignmentRepository", "vouchesForClaimCover", "hasAnyCode",
                "getSubmittedByUser", "getUpdatedBy", "getCurrentUserId", "SecurityContextHolder")) {
            assertThat(cover).as("FillClaimCover reads a live fact (" + live + "): the cover of a closed day would "
                + "move when a role or the claim's last actor changes; record the fact in ClaimVouching when it "
                + "happens and read the stored column" + SourceScan.MANDATE).doesNotContain(live);
        }

        // One place asks the role rule (when somebody acts on a claim), one place writes the vouchers, each once.
        List<String> askTheRoleRule = new ArrayList<>();
        List<String> writeAVoucher = new ArrayList<>();
        for (Path file : javaFiles()) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (code.contains(".vouchesForClaimCover(")) {
                askTheRoleRule.add(file.getFileName().toString());
            }
            if (Pattern.compile("\\.(?:setVouchedBy|setSecondVouchedBy|setVouchedAt|setSecondVouchedAt|vouchedBy|"
                    + "secondVouchedBy)\\(").matcher(code).find()) {
                writeAVoucher.add(file.getFileName().toString());
            }
        }
        assertThat(askTheRoleRule).as("who holds a money desk is asked only when a claim is sent or answered")
            .containsExactly("ClaimVouching.java");
        assertThat(writeAVoucher).as("a claim's vouchers are written only by ClaimVouching").containsExactly(
            "ClaimVouching.java");
        String vouching = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/ClaimVouching.java"), StandardCharsets.UTF_8));
        assertThat(count(vouching, ".setVouchedBy(")).as("each voucher is written in one place").isEqualTo(1);
        assertThat(count(vouching, ".setSecondVouchedBy(")).isEqualTo(1);
        assertThat(vouching).as("a voucher is written only while its slot is empty: nobody is ever erased")
            .contains("if (claim.getVouchedBy() == null) {")
            .contains("} else if (claim.getSecondVouchedBy() == null && !claim.getVouchedBy().equals(actorId)) {")
            .doesNotContain("(null)");

        // Sending a claim and recording its acceptance or payment are the moments it is recorded.
        String claims = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/PharmacyClaimServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(count(claims, "ClaimVouching.recordVoucher(")).isEqualTo(2);
        assertThat(SourceScan.methodBody(claims, "submitClaim")).contains("ClaimVouching.recordVoucher(");
        assertThat(SourceScan.methodBody(claims, "transition")).contains("ClaimVouching.recordVoucher(");
    }

    @Test
    @DisplayName("QA D2925 (r66): the payer's decision on a claim is recorded by a money desk or a hospital admin, never the pharmacy nor the super-admin alone")
    void thePharmacyNeverRecordsThePayersDecision() throws IOException {
        UUID user = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        for (String role : PHARMACY_ROLES) {
            assertThat(rolesOf(Set.of(role)).canRecordPayerDecision(user, hospital)).as(role).isFalse();
        }
        for (String role : List.of("BILLING_SPECIALIST", "CLAIMS_REVIEWER", "ACCOUNTANT", "HOSPITAL_ADMIN")) {
            assertThat(rolesOf(Set.of(role)).canRecordPayerDecision(user, hospital)).as(role).isTrue();
        }
        assertThat(rolesOf(Set.of("SUPER_ADMIN")).canRecordPayerDecision(user, hospital)).isFalse();
        assertThat(rolesOf(Set.of("BILLING_SPECIALIST")).canRecordPayerDecision(user, null)).isFalse();

        // Accepted, rejected and paid all go through the one transition, which asks before it writes anything.
        String claims = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/PharmacyClaimServiceImpl.java"), StandardCharsets.UTF_8));
        String transition = SourceScan.methodBody(claims, "transition");
        assertThat(transition).contains("requirePayerDecisionDesk(claim)");
        assertThat(transition.indexOf("requirePayerDecisionDesk(claim)"))
            .as("the desk is asked before the claim changes state").isLessThan(transition.indexOf("setClaimStatus("));
        for (String decision : List.of("markAccepted", "markRejected", "markPaid")) {
            assertThat(SourceScan.methodBody(claims, decision)).as(decision).contains("transition(");
        }
        assertThat(SourceScan.methodBody(claims, "requirePayerDecisionDesk"))
            .contains("canRecordPayerDecision(", "claim.getHospital()");
    }

    @Test
    @DisplayName("review of #1244: who stands behind a claim as cover is a money desk or a hospital admin, never the pharmacy")
    void thePharmacyStandsBehindNoClaim() {
        UUID user = UUID.randomUUID();
        UUID hospital = UUID.randomUUID();
        for (String role : PHARMACY_ROLES) {
            assertThat(rolesOf(Set.of(role)).vouchesForClaimCover(user, hospital)).as(role).isFalse();
        }
        for (String role : List.of("BILLING_SPECIALIST", "CLAIMS_REVIEWER", "ACCOUNTANT", "HOSPITAL_ADMIN")) {
            assertThat(rolesOf(Set.of(role)).vouchesForClaimCover(user, hospital)).as(role).isTrue();
        }
        assertThat(rolesOf(Set.of("SUPER_ADMIN")).vouchesForClaimCover(user, hospital)).isFalse();
        assertThat(rolesOf(Set.of("BILLING_SPECIALIST")).vouchesForClaimCover(user, null)).isFalse();
        // The verifier reads the counter view; it approves, grants and reviews nothing (checked above).
        assertThat(rolesOf(Set.of("PHARMACY_VERIFIER")).canReadDispenseBillingCounter(user, hospital)).isTrue();
        assertThat(rolesOf(Set.of("RECEPTIONIST")).canReadDispenseBillingCounter(user, hospital)).isFalse();
    }
}
