package com.example.hms.architecture;

import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.service.billing.CancelledOrderBilling;
import com.example.hms.service.billing.VisitChargeSource;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * QA R116-P2-01 guard: a lab order billed at checkout was cancelled, and its line stayed on the draft invoice with
 * nothing to tell the cashier. The class this guards, for every kind of order an invoice line can bill:
 * <ul>
 *   <li>every {@link BillableOrderType} is either withdrawable (and {@link CancelledOrderBilling} can tell when its
 *       order is withdrawn) or declared never withdrawn, with the reason - a new order type must choose;</li>
 *   <li>every withdrawable type charged at checkout names its order on the line ({@code forOrder}), or a cancellation
 *       could never find the line;</li>
 *   <li>every method of main code that writes a withdrawn status of such an order (a literal CANCELLED or
 *       ENTERED_IN_ERROR, or one of the generic status endpoints) settles the invoice lines in that same method.</li>
 * </ul>
 */
@DisplayName("QA R116-P2-01: every cancellable order type takes its lines off a draft or flags them on an issued invoice")
class CancelledOrderBillingGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path BILLING = MAIN.resolve("service/billing");

    /** A literal write of a withdrawn status of an order that can be billed on an invoice. */
    private static final Pattern WITHDRAWS = Pattern.compile(
        "\\.(?:setStatus|status)\\(\\s*(?:LabOrderStatus\\.(?:CANCELLED|ENTERED_IN_ERROR)"
            + "|ImagingOrderStatus\\.CANCELLED|ProcedureOrderStatus\\.CANCELLED|TransfusionRequestStatus\\.CANCELLED)"
            + "\\s*\\)");

    /** The status endpoints that write whatever status they are sent, CANCELLED included. */
    private static final Map<String, String> GENERIC_TRANSITIONS = Map.of(
        "service/LabOrderServiceImpl.java", "public LabOrderResponseDTO transitionLabOrderStatus(",
        "service/impl/ImagingOrderServiceImpl.java", "public ImagingOrderResponseDTO updateOrderStatus(",
        "service/impl/ProcedureOrderServiceImpl.java", "public ProcedureOrderResponseDTO updateProcedureOrder(");

    /** Where test or seed data is built directly: nothing there is a cancellation. */
    private static final Pattern NOT_A_PATH = Pattern.compile("^(?:bootstrap|seed)/");

    /** What settles the lines: the shared hook, or each service's helper that calls it. */
    private static final Pattern SETTLES = Pattern.compile("releaseInvoiceLines\\(|\\.orderWithdrawn\\(");

    private static final Pattern METHOD_START = Pattern.compile(
        "\\n    (?:public|private|protected)[^\\n;=]*\\(");

    @Test
    @DisplayName("each billable order type is withdrawable or declared never withdrawn, with why")
    void everyTypeChooses() throws Exception {
        CancelledOrderBilling billing = built();
        Set<BillableOrderType> withdrawable = billing.withdrawableTypes();
        Map<BillableOrderType, String> never = neverWithdrawn();
        List<String> problems = new ArrayList<>();
        for (BillableOrderType type : BillableOrderType.values()) {
            boolean w = withdrawable.contains(type);
            boolean n = never.containsKey(type);
            if (w == n) {
                problems.add(type + (w ? " is both withdrawable and declared never withdrawn"
                    : " is neither withdrawable nor declared never withdrawn"));
            }
            if (n && (never.get(type) == null || never.get(type).isBlank())) {
                problems.add(type + " is declared never withdrawn without a reason");
            }
        }
        assertThat(withdrawable).as("the hook knows the lab order of the defect").contains(BillableOrderType.LAB_ORDER);
        assertThat(problems).as("a billable order type with no cancellation rule (QA R116-P2-01)"
            + SourceScan.MANDATE).isEmpty();
    }

    @Test
    @DisplayName("every withdrawable type charged at checkout names its order on the line")
    void everyWithdrawableLineNamesItsOrder() throws Exception {
        Map<BillableOrderType, String> sourceFiles = new EnumMap<>(BillableOrderType.class);
        for (VisitChargeSource source : BillableOrderRegistryGuardTest.allSources()) {
            sourceFiles.put(source.type(), source.getClass().getSimpleName());
        }
        List<String> problems = new ArrayList<>();
        for (BillableOrderType type : built().withdrawableTypes()) {
            if (!type.onVisitInvoice()) {
                problems.add(type + " is withdrawable but not charged at checkout: wire its own charge to name the order");
                continue;
            }
            Path file = BILLING.resolve(sourceFiles.get(type) + ".java");
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (!code.contains(".forOrder(")) {
                problems.add(type + " (" + file.getFileName() + ") posts lines that do not name their order");
            }
        }
        assertThat(problems).as("a cancellable order whose invoice line cannot be found (QA R116-P2-01)"
            + SourceScan.MANDATE).isEmpty();
    }

    @Test
    @DisplayName("every method that cancels or voids a billable order settles its invoice lines")
    void everyWithdrawalSettlesItsLines() throws IOException {
        List<String> withdrawing = new ArrayList<>();
        List<String> silent = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                if (NOT_A_PATH.matcher(name).find()) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))
                    .replace("\r\n", "\n");
                List<Integer> sites = new ArrayList<>();
                Matcher literal = WITHDRAWS.matcher(source);
                while (literal.find()) {
                    sites.add(literal.start());
                }
                String generic = GENERIC_TRANSITIONS.get(name);
                if (generic != null) {
                    int at = source.indexOf(generic);
                    assertThat(at).as(name + " still declares " + generic).isPositive();
                    sites.add(at + 1);
                }
                for (int site : sites) {
                    String method = enclosingMethod(source, site);
                    String label = name + " :: " + method.strip().lines().findFirst().orElse("").trim();
                    withdrawing.add(label);
                    if (!SETTLES.matcher(method).find()) {
                        silent.add(label);
                    }
                }
            }
        }
        assertThat(withdrawing).as("the scan sees the known cancellation paths, or it is scanning nothing")
            .anyMatch(path -> path.startsWith("service/LabOrderServiceImpl.java"))
            .anyMatch(path -> path.startsWith("service/impl/ImagingOrderServiceImpl.java"))
            .anyMatch(path -> path.startsWith("service/impl/ProcedureOrderServiceImpl.java"))
            .anyMatch(path -> path.startsWith("service/impl/TransfusionServiceImpl.java"));
        assertThat(silent)
            .as("cancels or voids a billable order and leaves its invoice line (QA R116-P2-01): call "
                + "CancelledOrderBilling.orderWithdrawn in the same method" + SourceScan.MANDATE)
            .isEmpty();
    }

    /** The body of the method around {@code at}: from its signature to its closing brace at class indentation. */
    static String enclosingMethod(String source, int at) {
        int start = 0;
        Matcher m = METHOD_START.matcher(source);
        while (m.find() && m.start() < at) {
            start = m.start();
        }
        int end = source.indexOf("\n    }\n", at);
        return source.substring(start, end < 0 ? source.length() : end);
    }

    private static CancelledOrderBilling built() throws Exception {
        Constructor<?> constructor = CancelledOrderBilling.class.getDeclaredConstructors()[0];
        Object[] args = new Object[constructor.getParameterCount()];
        for (int i = 0; i < args.length; i++) {
            args[i] = mock(constructor.getParameterTypes()[i]);
        }
        return (CancelledOrderBilling) constructor.newInstance(args);
    }

    @SuppressWarnings("unchecked")
    private static Map<BillableOrderType, String> neverWithdrawn() throws Exception {
        Field field = CancelledOrderBilling.class.getDeclaredField("NEVER_WITHDRAWN");
        field.setAccessible(true);
        return (Map<BillableOrderType, String>) field.get(null);
    }
}
