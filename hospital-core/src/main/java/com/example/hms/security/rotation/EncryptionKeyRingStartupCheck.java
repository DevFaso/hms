package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Checks at startup that every key id the stored data names is configured.
 *
 * <p>The check reads every encrypted column (up to two table scans each), which is too much to hold
 * every deploy's readiness on. So, by {@code app.encryption.startup-check}
 * ({@code APP_ENCRYPTION_STARTUP_CHECK}):
 * <ul>
 *   <li>{@code warn} (default): the scan runs on a background thread after startup. A missing key id is
 *       logged as an error and shown, with the ids, in the details of
 *       {@code /api/actuator/health/encryptionKeyRing}.</li>
 *   <li>{@code strict}: the scan runs before the application accepts traffic and a missing key id stops
 *       the boot. For the deploy that retires a key.</li>
 *   <li>{@code off}: no scan at startup; the status endpoint can still run one.</li>
 * </ul>
 *
 * <p>What does not depend on the data is always checked at boot, in every mode: a malformed key, an
 * unknown active key id or a duplicate id stops the application when the rings are built.
 */
@Component
@Slf4j
public class EncryptionKeyRingStartupCheck implements ApplicationRunner {

    enum Mode { WARN, STRICT, OFF }

    private final EncryptionKeyUsageScanner scanner;
    private final Mode mode;
    private final AtomicReference<KeyUsageReport> last = new AtomicReference<>();

    public EncryptionKeyRingStartupCheck(EncryptionKeyUsageScanner scanner,
                                         @Value("${app.encryption.startup-check:warn}") String mode) {
        this.scanner = scanner;
        this.mode = parse(mode);
    }

    private static Mode parse(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "STRICT" -> Mode.STRICT;
            case "OFF" -> Mode.OFF;
            default -> Mode.WARN;
        };
    }

    @Override
    public void run(ApplicationArguments args) {
        if (mode == Mode.OFF) {
            return;
        }
        if (mode == Mode.STRICT) {
            KeyUsageReport report = refresh();
            if (report.hasMissingKeys()) {
                throw new EncryptionKeyRingException("Stored data names key ids that are not configured: "
                    + describeMissing(report));
            }
            return;
        }
        Thread worker = new Thread(this::scanQuietly, "encryption-key-ring-check");
        worker.setDaemon(true);
        worker.start();
    }

    private void scanQuietly() {
        try {
            refresh();
        } catch (RuntimeException ex) {
            log.warn("Encryption key ring check did not finish ({})", ex.getClass().getSimpleName());
        }
    }

    /** Runs the scan now, keeps its result for the health details and returns it. */
    public KeyUsageReport refresh() {
        KeyUsageReport report = scanner.scan();
        last.set(report);
        if (report.hasMissingKeys()) {
            log.error("Stored data names key ids that are not configured: {}", describeMissing(report));
        }
        return report;
    }

    /** The last scan's result, {@code null} when none has finished. */
    public KeyUsageReport last() {
        return last.get();
    }

    private static String describeMissing(KeyUsageReport report) {
        StringBuilder text = new StringBuilder();
        report.families().forEach((family, usage) -> {
            if (!usage.missingKeyIds().isEmpty()) {
                if (!text.isEmpty()) {
                    text.append("; ");
                }
                text.append(family.name()).append(' ').append(usage.missingKeyIds());
            }
        });
        return text.toString();
    }
}
