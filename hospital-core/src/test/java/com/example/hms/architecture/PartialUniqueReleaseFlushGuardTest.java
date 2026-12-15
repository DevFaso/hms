package com.example.hms.architecture;

import com.example.hms.testsupport.GuardAllowlist;
import com.example.hms.testsupport.GuardAllowlist.Allowance;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA CX-011 guard: Hibernate flushes INSERTs before UPDATEs and DELETEs. So a
 * method that releases a row from a partial unique index with a plain
 * {@code save()} or {@code delete()} and then builds the row that takes its slot
 * fails on PostgreSQL with a unique violation, every time. H2 tables are built
 * from the entities and carry no such index, so no H2 test can see it: every
 * repeat type and screen was refused as "this record already exists".
 *
 * <p>Two checks:
 * <ul>
 *   <li>every partial unique index in the migrations is listed below with the
 *       entity it guards, so a new one cannot arrive without this scan knowing
 *       it;</li>
 *   <li>for those entities, a method that writes a releasing setter or deletes
 *       and then calls {@code Entity.builder()} must flush between the two
 *       ({@code saveAndFlush} or {@code flush()}).</li>
 * </ul>
 * A heuristic over one method body: a release in a helper or a row built by a
 * mapper needs the integration test of that service. It catches the two shapes
 * this repo has had, the blood group and the organization subscription.
 */
@DisplayName("A row released from a partial unique index is flushed before its replacement is built")
class PartialUniqueReleaseFlushGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path MIGRATIONS = Paths.get("src/main/resources/db/migration");

    /** Table of each partial unique index -> the entity that writes it. */
    private static final Map<String, String> ENTITY_OF_TABLE = Map.ofEntries(
        // X2 (V320): cancelling a formerly-live legacy booking releases its request identity.
        Map.entry("appointments", "Appointment"),
        // QA D4803 (r82, V483): one active family-access grant per grantor and holder.
        Map.entry("patient_proxies", "PatientProxy"),
        Map.entry("identity_aliases", "EmpiIdentityAlias"),
        Map.entry("death_records", "DeathRecord"),
        Map.entry("fetal_death_events", "FetalDeathEvent"),
        // r53: one open safeguarding review per patient and hospital; recording it releases the slot.
        Map.entry("safeguarding_reviews", "SafeguardingReview"),
        Map.entry("death_disputes", "DeathDispute"),
        Map.entry("order_review_holds", "OrderReviewHold"),
        Map.entry("patient_blood_groups", "PatientBloodGroup"),
        Map.entry("transfer_orders", "TransferOrder"),
        Map.entry("patient_recalls", "PatientRecall"),
        Map.entry("panel_assignments", "PanelAssignment"),
        Map.entry("organization_subscriptions", "OrganizationSubscription"),
        Map.entry("program_enrollments", "ProgramEnrollment"),
        Map.entry("hospitals", "Hospital"),
        Map.entry("provider_verifications", "ProviderVerification"),
        Map.entry("lab_results", "LabResult"),
        Map.entry("isolation_precautions", "IsolationPrecaution"),
        Map.entry("stock_lots", "StockLot"),
        Map.entry("users", "User"),
        Map.entry("dispenses", "Dispense"),
        Map.entry("user_mfa_enrollments", "UserMfaEnrollment"),
        Map.entry("patient_hospital_registrations", "PatientHospitalRegistration"),
        Map.entry("admissions", "Admission"),
        Map.entry("medication_catalog_items", "MedicationCatalogItem"),
        Map.entry("encounters", "Encounter"),
        Map.entry("user_role_hospital_assignment", "UserRoleHospitalAssignment"),
        Map.entry("billing_invoices", "BillingInvoice"),
        // QA D1613 (V288): one live claim per dispense; a rejection releases the slot.
        Map.entry("pharmacy_claims", "PharmacyClaim"),
        // V290: one active labour per patient; a transfer closes the source before it opens the next.
        Map.entry("labor_episodes", "LaborEpisode"),
        Map.entry("smart_phrases", "SmartPhrase"),
        // Billing-money plan PR 2 (V302): one active item per link (deactivating releases it) and one live
        // price version per start / one open-ended version per item (closing effective_to releases it).
        Map.entry("price_list_items", "PriceListItem"),
        Map.entry("price_list_prices", "PriceListPrice"),
        // Billing-money plan PR 6 (V305): one live rule per target and start / one open-ended rule per target
        // (closing effective_to releases it; the service flushes the closes before the insert).
        Map.entry("payer_plan_rules", "PayerPlanRule"),
        // Review of #1202: plan terms versioned like prices (one live version per start, one open-ended).
        Map.entry("payer_plan_terms", "PayerPlanTerms"),
        // Billing-money plan PR 4 (V304): a file applies once per hospital; a trace row is never edited.
        Map.entry("price_list_imports", "PriceListImport"),
        // Billing-money plan PR 8 (V307): one refund per client request key and hospital; the key never moves.
        Map.entry("invoice_refunds", "InvoiceRefund"),
        // Billing-money plan PR 7 (V306): one live share per invoice and coverage; a decision (REJECTED, CANCELLED)
        // releases it through the conditional UPDATE, and the replacement is inserted after it in the same flush order.
        Map.entry("invoice_payer_shares", "InvoicePayerShare"),
        // Billing plan PR 11 (V310, QA D2430): one payment per client request key and hospital; the key never moves.
        Map.entry("payment_transactions", "PaymentTransaction"),
        Map.entry("pharmacy_payments", "PharmacyPayment"),
        Map.entry("pharmacy_sales", "PharmacySale"),
        // QA D4712 (V474): one row per provider message id; the id is set once, at insert, and never moves.
        Map.entry("sms_delivery_receipts", "SmsDeliveryReceipt"),
        // QA D2676 (V311): one live refund per return movement; a refund is never replaced, a new one is asked.
        Map.entry("pharmacy_refunds", "PharmacyRefund"),
        // V356: one live sign-off per hospital, rule set and version; a revocation releases it, and a new
        // sign-off is a separate request (never built in the revoking method).
        Map.entry("hospital_rule_signoffs", "HospitalRuleSignoff"),
        // V364 (QA r70, C5): one OPEN incident per critical result; closing it (a read-back, an amendment, a
        // result no longer critical) releases the slot with saveAndFlush, and the next incident is opened by a
        // later sweep, never in the closing method.
        Map.entry("critical_result_incidents", "CriticalResultIncident"),
        // V385 (go-live D2): one version awaiting approval and one in force per catalogue entry and kind. An
        // approval supersedes the version in force with saveAndFlush, in its own method, before the new one is
        // marked approved; a version is never built in a method that releases one.
        Map.entry("medication_catalog_versions", "MedicationCatalogVersion"),
        // V386: one open incident per unresolved urgent alert.
        Map.entry("urgent_alert_incidents", "UrgentAlertIncident"),
        // V455: a bordereau's number and creation key (never released), and one live line per claimed act: a line
        // is released or deleted by a bulk statement that runs at once, before any new line is built.
        Map.entry("insurer_claim_batches", "InsurerClaimBatch"),
        Map.entry("insurer_claim_lines", "InsurerClaimLine"),
        // V456: one recorded payment per payer and reference; a reversed payment is saved and flushed on its own.
        Map.entry("insurer_payments", "InsurerPayment"),
        // V680 (QA R101-04): one open bed period per stay; leaving the bed ends it with saveAndFlush (in
        // closeBedStay) before the next period is inserted.
        Map.entry("admission_bed_stays", "AdmissionBedStay"));

    /** Indexes whose rows no setter can release: the slot is the row's own key, not its state. */
    private static final Set<String> KEY_ONLY_ENTITIES =
        Set.of("Hospital", "User", "LabResult", "StockLot", "Encounter", "BillingInvoice", "MedicationCatalogItem",
            "PriceListImport", "InvoiceRefund", "PaymentTransaction", "PharmacyPayment", "PharmacySale");

    private static final Map<String, Allowance> ALLOWED = GuardAllowlist.allow();

    private static final Pattern PARTIAL_UNIQUE = Pattern.compile(
        "CREATE\\s+UNIQUE\\s+INDEX[^;]*?\\bON\\s+(?:[a-z_]+\\.)?([a-z_]+)\\s*\\([^;]*?\\bWHERE\\b[^;]*?;",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RELEASE = Pattern.compile(
        "\\.set(?:Superseded|Status|Active|IsActive|EndedAt|Current|EffectiveTo)\\(|[Rr]epository\\.delete(?:All)?\\(");
    private static final Pattern FLUSH = Pattern.compile("saveAndFlush\\(|\\.flush\\(\\)");
    /** A method's header: a modifier, a return type, a name, a parameter list and an opening brace. */
    private static final Pattern METHOD = Pattern.compile(
        "(?:public|private|protected)\\s+(?:static\\s+)?[\\w<>\\[\\], .?]+\\s+(\\w+)\\s*\\([^)]*\\)[^;{]*\\{");

    @Test
    @DisplayName("every partial unique index of the migrations is known to this scan")
    void everyPartialUniqueIndexIsKnown() throws IOException {
        Set<String> tables = new TreeSet<>();
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) {
                Matcher index = PARTIAL_UNIQUE.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (index.find()) {
                    tables.add(index.group(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        assertThat(tables).as("the scan must find the indexes it is about").contains("patient_blood_groups", "panel_assignments");
        assertThat(ENTITY_OF_TABLE.keySet())
            .as("a new partial unique index: name its entity above, so its writers are scanned (CX-011)")
            .containsAll(tables);
    }

    @Test
    @DisplayName("no method releases a slot and builds its replacement without a flush between")
    void releaseIsFlushedBeforeTheReplacement() throws IOException {
        Map<String, Integer> sites = new TreeMap<>();
        List<String> where = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("service"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                scan(MAIN.relativize(file).toString().replace('\\', '/'), source, sites, where);
            }
        }
        assertThat(GuardAllowlist.overAllowance(sites, ALLOWED))
            .as("flush the released row before building its replacement (CX-011): " + where).isEmpty();
        assertThat(GuardAllowlist.stale(sites, ALLOWED)).as("the fix landed: delete its allowance").isEmpty();
    }

    @Test
    @DisplayName("the scan sees the shape it is for")
    void scanSeesTheShape() {
        Map<String, Integer> sites = new TreeMap<>();
        scan("probe.java", """
            class P {
                public void repeat() {
                    current.setSuperseded(true);
                    repository.save(current);
                    repository.save(PatientBloodGroup.builder().build());
                }
                public void flushed() {
                    current.setSuperseded(true);
                    repository.saveAndFlush(current);
                    repository.save(PatientBloodGroup.builder().build());
                }
                public void builtFirst() {
                    repository.save(PatientBloodGroup.builder().build());
                    other.setStatus(DONE);
                }
            }
            """, sites, new ArrayList<>());
        assertThat(sites).containsOnlyKeys("probe.java#PatientBloodGroup");
        assertThat(sites.get("probe.java#PatientBloodGroup")).isOne();
    }

    @Test
    void identityAliasReleaseIsScannedAndRequiresAFlushBeforeReplacement() {
        Map<String, Integer> sites = new TreeMap<>();
        scan("empi-alias-probe.java", """
            class P {
                public void unflushed() {
                    repository.delete(previous);
                    repository.save(EmpiIdentityAlias.builder().build());
                }
                public void flushed() {
                    repository.delete(previous);
                    repository.flush();
                    repository.save(EmpiIdentityAlias.builder().build());
                }
            }
            """, sites, new ArrayList<>());
        assertThat(sites).containsOnlyKeys("empi-alias-probe.java#EmpiIdentityAlias");
        assertThat(sites.get("empi-alias-probe.java#EmpiIdentityAlias")).isOne();
    }

    @Test
    void appointmentIdentityReleaseIsScannedAndRequiresAFlushBeforeReplacement() {
        Map<String, Integer> sites = new TreeMap<>();
        scan("appointment-probe.java", """
            class P {
                public void unflushed() {
                    existing.setStatus(CANCELLED);
                    repository.save(existing);
                    repository.save(Appointment.builder().build());
                }
                public void flushed() {
                    existing.setStatus(CANCELLED);
                    repository.saveAndFlush(existing);
                    repository.save(Appointment.builder().build());
                }
            }
            """, sites, new ArrayList<>());
        assertThat(sites).containsOnlyKeys("appointment-probe.java#Appointment");
        assertThat(sites.get("appointment-probe.java#Appointment")).isOne();
    }

    private static void scan(String file, String source, Map<String, Integer> sites, List<String> where) {
        Matcher method = METHOD.matcher(source);
        while (method.find()) {
            int open = method.end() - 1;
            String body = source.substring(open, SourceScan.closingBrace(source, open) + 1);
            for (String entity : ENTITY_OF_TABLE.values()) {
                if (KEY_ONLY_ENTITIES.contains(entity)) {
                    continue;
                }
                int built = body.indexOf(entity + ".builder()");
                if (built < 0) {
                    continue;
                }
                String before = body.substring(0, built);
                if (RELEASE.matcher(before).find() && !FLUSH.matcher(before).find()) {
                    sites.merge(file + "#" + entity, 1, Integer::sum);
                    where.add(file + ":" + SourceScan.lineOf(source, open) + " " + method.group(1));
                }
            }
        }
    }
}
