package com.example.hms.health;

import com.example.hms.upload.ClamAvClient;
import com.example.hms.upload.ClamAvUploadScanner;
import com.example.hms.upload.UploadScanner;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * The upload malware scanner under {@code /api/actuator/health/clamav}
 * (docs/runbooks/clamav.md).
 *
 * <ul>
 *   <li>{@code UP}: clamd answers; the details carry its version line
 *       (engine, signature database version and date), so a stalled
 *       freshclam shows as an old date.</li>
 *   <li>{@code UNKNOWN}: clamd does not answer ({@code reachable=false}), or no
 *       scanner is configured ({@code configured=false}).</li>
 * </ul>
 *
 * <p>Never {@code DOWN}: the overall {@code /api/actuator/health} is the
 * Railway deploy check and the "prod down" probe, and a scanner outage does not
 * take the API down. It only stops uploads (they fail closed), so it is reported
 * here and alerted on separately. Opt out with
 * {@code management.health.clamav.enabled=false}.
 */
@Component("clamav")
@ConditionalOnEnabledHealthIndicator("clamav")
public class ClamAvHealthIndicator implements HealthIndicator {

    private final UploadScanner scanner;

    public ClamAvHealthIndicator(UploadScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public Health health() {
        if (!(scanner instanceof ClamAvUploadScanner clamAv)) {
            return Health.unknown()
                .withDetail("configured", false)
                .withDetail("engine", scanner.engine())
                .withDetail("uploadsScanned", false)
                .build();
        }
        ClamAvClient client = clamAv.client();
        try {
            String version = client.version();
            return Health.up()
                .withDetail("configured", true)
                .withDetail("reachable", true)
                .withDetail("version", version)
                .build();
        } catch (IOException | RuntimeException unreachable) {
            return Health.unknown()
                .withDetail("configured", true)
                .withDetail("reachable", false)
                .withDetail("error", unreachable.getClass().getSimpleName())
                .withDetail("uploads", "refused until the scanner answers")
                .build();
        }
    }
}
