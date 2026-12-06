package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-05 (refunds and returns): a credit note is a document of its own, numbered in an unbroken
 * series per hospital and year. This guard holds the class: the number comes from the one allocator, inside the
 * write, and nothing changes it afterwards.
 */
@DisplayName("Credit notes: one series, numbered inside the write, never renumbered")
class CreditNoteNumberGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** The only places that may put a number on an adjustment: the write, and the mailed copy of a stored row. */
    private static final Set<String> NUMBER_WRITERS = Set.of("BillingInvoiceServiceImpl.java", "InvoiceEmailService.java");

    private static String read(String relative) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8));
    }

    private static List<Path> mainSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    @Test
    void theNumberIsWrittenOnceAndOnlyByTheKnownWriters() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : mainSources()) {
            String name = file.getFileName().toString();
            String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (source.contains("setCreditNoteNumber(")) {
                offenders.add(name + ": a credit-note number is never set after the row is written");
            }
            if (source.contains(".creditNoteNumber(") && !NUMBER_WRITERS.contains(name)) {
                offenders.add(name + ": a credit-note number comes from CreditNoteNumberAllocator, in addAdjustment");
            }
        }
        assertThat(offenders).isEmpty();
        assertThat(read("model/InvoiceAdjustment.java"))
            .as("the column is never updated")
            .containsPattern("name = \"credit_note_number\"[^)]*updatable = false");
    }

    @Test
    void aCreditNoteTakesItsNumberFromTheAllocatorInsideTheWrite() throws IOException {
        String service = read("service/BillingInvoiceServiceImpl.java");
        assertThat(service)
            .as("the adjustment row of a credit note is built with the next number of the series")
            .contains(".creditNoteNumber(creditNote ? creditNoteNumber(invoice) : null)")
            .contains("creditNoteNumberAllocator.next(");
        String allocator = read("service/CreditNoteNumberAllocator.java");
        assertThat(allocator)
            .as("the number is taken in the caller's transaction: a refused credit note leaves no gap")
            .contains("Propagation.MANDATORY")
            .doesNotContain("REQUIRES_NEW")
            .contains("ensureRow(")
            .contains("findForUpdate(");
    }

    @Test
    void everyWriterOfAnAdjustmentRowIsAKnownWriter() throws IOException {
        // A second path that stored a CREDIT_NOTE row would bypass the series.
        List<String> offenders = new ArrayList<>();
        for (Path file : mainSources()) {
            String name = file.getFileName().toString();
            String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (source.contains("InvoiceAdjustment.builder()") && !NUMBER_WRITERS.contains(name)) {
                offenders.add(name);
            }
        }
        assertThat(offenders)
            .as("an adjustment row is built only where the credit-note number is handled")
            .isEmpty();
    }
}
