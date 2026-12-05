package com.example.hms.architecture;

import com.example.hms.enums.MedicineRefundReason;
import com.example.hms.service.billing.RefundPolicy;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-05 (refunds and returns). Two classes of gap, each closed for every path at once:
 *
 * <ul>
 *   <li><b>Approval tiers.</b> Any code that moves a refund to APPROVED checks the hospital's threshold first
 *       ({@code RefundPolicy.requireTier}): above it only a hospital administrator approves. A new refund kind, or a
 *       second approval path, that forgets the tier fails here.</li>
 *   <li><b>Vente ferme.</b> A medicine refund is written only by {@code PharmacyRefundService.request}, after the
 *       listed reason was checked against the hospital's list.</li>
 * </ul>
 */
@DisplayName("refund policy: every approval applies the tier, every medicine refund gives a listed reason")
class RefundPolicyGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /** A refund moved to APPROVED: by a setter, or by the conditional UPDATE of the invoice refunds. */
    private static final Pattern APPROVES_A_REFUND = Pattern.compile(
        "(?:Pharmacy|Invoice)RefundStatus\\.APPROVED\\s*+[,)]");
    /** A read or a comparison of the status approves nothing. */
    private static final Pattern READS_THE_STATUS = Pattern.compile(
        "(?:==|!=)\\s*+(?:Pharmacy|Invoice)RefundStatus\\.APPROVED|EnumSet\\.of\\([^;]*RefundStatus\\.APPROVED");

    @Test
    void everyRefundApprovalChecksTheTierFirst() throws IOException {
        List<String> approvers = new ArrayList<>();
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith("Repository.java") || file.toString().replace('\\', '/').contains("/enums/")) {
                    continue;
                }
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                String writes = READS_THE_STATUS.matcher(code).replaceAll("");
                if (!APPROVES_A_REFUND.matcher(writes).find()) {
                    continue;
                }
                approvers.add(name);
                String approve = SourceScan.methodBody(code, "approve");
                int tier = approve == null ? -1 : approve.indexOf("RefundPolicy.requireTier(");
                int moved = approve == null ? -1 : firstMatch(APPROVES_A_REFUND, approve);
                if (tier < 0 || moved < 0 || tier > moved) {
                    offenders.add(name);
                }
                // The approval is written in approve() and nowhere else in the file.
                String outside = approve == null ? writes : writes.replace(approve, "");
                if (APPROVES_A_REFUND.matcher(READS_THE_STATUS.matcher(outside).replaceAll("")).find()) {
                    offenders.add(name + " (approves outside approve())");
                }
            }
        }
        assertThat(approvers).as("the scan finds both refund services")
            .contains("InvoiceRefundService.java", "PharmacyRefundService.java");
        assertThat(offenders).as("refund approvals that do not check the tier before approving").isEmpty();
    }

    private static int firstMatch(Pattern pattern, String text) {
        java.util.regex.Matcher m = pattern.matcher(text);
        return m.find() ? m.start() : -1;
    }

    @Test
    void aMedicineRefundIsWrittenOnlyAfterItsListedReasonWasChecked() throws IOException {
        List<String> builders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (code.contains("PharmacyRefund.builder()")) {
                    builders.add(file.getFileName().toString());
                }
            }
        }
        assertThat(builders).as("the one writer of a medicine refund").containsExactly("PharmacyRefundService.java");
        String code = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/pharmacy/PharmacyRefundService.java"), StandardCharsets.UTF_8));
        String request = SourceScan.methodBody(code, "request");
        assertThat(request).contains("requireAllowedReason(").contains(".reasonCode(request.getReasonCode())");
        assertThat(request.indexOf("requireAllowedReason("))
            .as("the reason is checked before the refund is built")
            .isLessThan(request.indexOf("PharmacyRefund.builder()"));
    }

    @Test
    @DisplayName("the defaults: four listed reasons, goodwill off, a recall and an overcharge never switched off, 50 000")
    void theDefaultsAreTheOwnersDecision() {
        assertThat(MedicineRefundReason.defaults()).containsExactlyInAnyOrder(MedicineRefundReason.DISPENSING_ERROR,
            MedicineRefundReason.DEFECTIVE_PRODUCT, MedicineRefundReason.RECALLED_BATCH,
            MedicineRefundReason.OVERCHARGE);
        assertThat(RefundPolicy.DEFAULT_ADMIN_THRESHOLD).isEqualByComparingTo("50000");
        assertThat(RefundPolicy.Settings.DEFAULTS.medicineReasons()).doesNotContain(MedicineRefundReason.GOODWILL);
        // Whatever a hospital stores, the two reasons the law imposes stay.
        for (String stored : new String[] {"", "GOODWILL", "DISPENSING_ERROR", "nonsense,,"}) {
            assertThat(RefundPolicy.parseReasons(stored))
                .contains(MedicineRefundReason.RECALLED_BATCH, MedicineRefundReason.OVERCHARGE);
        }
        assertThat(RefundPolicy.parseReasons(RefundPolicy.store(EnumSet.of(MedicineRefundReason.GOODWILL))))
            .containsExactlyInAnyOrder(MedicineRefundReason.GOODWILL, MedicineRefundReason.RECALLED_BATCH,
                MedicineRefundReason.OVERCHARGE);
        // The tier is strict above the threshold, and an unset threshold is the default, never none.
        assertThat(RefundPolicy.needsAdministrator(new BigDecimal("50000"), null)).isFalse();
        assertThat(RefundPolicy.needsAdministrator(new BigDecimal("50001"), null)).isTrue();
        assertThat(RefundPolicy.needsAdministrator(new BigDecimal("1"), BigDecimal.ZERO)).isTrue();
        assertThat(RefundPolicy.thresholdOf(null, java.util.UUID.randomUUID())).isEqualByComparingTo("50000");
    }
}
