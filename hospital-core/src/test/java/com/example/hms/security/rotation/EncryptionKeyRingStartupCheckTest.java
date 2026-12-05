package com.example.hms.security.rotation;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Startup check: strict refuses a scan with gaps, warn names them and starts")
class EncryptionKeyRingStartupCheckTest {

    private static final String UNREAD_COLUMN = "clinical_notes.body";

    private final EncryptionKeyUsageScanner scanner = mock(EncryptionKeyUsageScanner.class);
    private final Logger logger = (Logger) LoggerFactory.getLogger(EncryptionKeyRingStartupCheck.class);
    private final SafeAppender appender = new SafeAppender();

    /** The warn mode logs from its own thread, so the list the test reads is a concurrent one. */
    private static final class SafeAppender extends ListAppender<ILoggingEvent> {
        private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

        @Override
        protected void append(ILoggingEvent event) {
            events.add(event);
        }
    }

    @BeforeEach
    void attach() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private static KeyUsageReport report(List<String> missingField, List<String> fieldNotScanned,
                                         List<String> unsupported) {
        return new KeyUsageReport(Instant.parse("2026-12-05T10:00:00Z"), Map.of(
            EncryptedColumn.Family.FIELD, new KeyUsageReport.FamilyUsage("legacy", List.of("legacy"),
                List.of("legacy"), missingField, List.of(), 40, fieldNotScanned),
            EncryptedColumn.Family.TOTP, new KeyUsageReport.FamilyUsage("legacy", List.of("legacy"),
                List.of("legacy"), List.of(), List.of(), 2, List.of())), unsupported);
    }

    private List<ILoggingEvent> warnings() {
        return appender.events.stream().filter(event -> event.getLevel() == Level.WARN).toList();
    }

    private void awaitWarning() throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (warnings().isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }

    @Test
    @DisplayName("strict, a column's scan failed: the boot stops and the message names the column")
    void strictRefusesAScanError() {
        when(scanner.scan()).thenReturn(report(List.of(), List.of(UNREAD_COLUMN), List.of()));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "strict");

        assertThatThrownBy(() -> check.run(null))
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining(UNREAD_COLUMN);
    }

    @Test
    @DisplayName("strict, an encrypted attribute the scan cannot reach: the boot stops")
    void strictRefusesAnUnsupportedMapping() {
        when(scanner.scan()).thenReturn(report(List.of(), List.of(), List.of("Patient.notes")));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "strict");

        assertThatThrownBy(() -> check.run(null))
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("Patient.notes");
    }

    @Test
    @DisplayName("strict, a missing key id: the boot stops, as before")
    void strictRefusesAMissingKey() {
        when(scanner.scan()).thenReturn(report(List.of("k7"), List.of(), List.of()));
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "strict");

        assertThatThrownBy(() -> check.run(null))
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("k7");
    }

    @Test
    @DisplayName("strict, every column read and every key present: the application starts, with no warning")
    void strictStartsOnACleanScan() {
        KeyUsageReport clean = report(List.of(), List.of(), List.of());
        when(scanner.scan()).thenReturn(clean);
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "strict");

        assertThatCode(() -> check.run(null)).doesNotThrowAnyException();

        assertThat(check.last()).isSameAs(clean);
        assertThat(appender.events).isEmpty();
    }

    @Test
    @DisplayName("warn, a column's scan failed: the application starts and a WARN names the column")
    void warnModeWarnsAndStarts() throws InterruptedException {
        KeyUsageReport gaps = report(List.of(), List.of(UNREAD_COLUMN), List.of());
        when(scanner.scan()).thenReturn(gaps);
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "warn");

        assertThatCode(() -> check.run(null)).doesNotThrowAnyException();
        awaitWarning();

        assertThat(check.last()).isSameAs(gaps);
        assertThat(warnings()).singleElement().satisfies(event ->
            assertThat(event.getFormattedMessage()).contains("incomplete").contains(UNREAD_COLUMN));
    }

    @Test
    @DisplayName("off: no scan")
    void offDoesNotScan() {
        EncryptionKeyRingStartupCheck check = new EncryptionKeyRingStartupCheck(scanner, "off");

        check.run(null);

        verify(scanner, never()).scan();
        assertThat(check.last()).isNull();
    }
}
