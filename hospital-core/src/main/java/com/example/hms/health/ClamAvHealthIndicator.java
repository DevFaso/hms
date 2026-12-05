package com.example.hms.health;

import com.example.hms.upload.ClamAvClient;
import com.example.hms.upload.ClamAvUploadScanner;
import com.example.hms.upload.UploadScanner;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The upload malware scanner under {@code /api/actuator/health/clamav}
 * (docs/runbooks/clamav.md).
 *
 * <ul>
 *   <li>{@code UP}: clamd answered the last probe; the details carry its
 *       version line (engine, signature database version and date), so a
 *       stalled freshclam shows as an old date.</li>
 *   <li>{@code UNKNOWN}: clamd did not answer ({@code reachable=false}), no
 *       probe has finished yet, or no scanner is configured
 *       ({@code configured=false}).</li>
 * </ul>
 *
 * <p>A health call never talks to clamd: it answers the last result at once
 * and, when that result is older than {@value #REFRESH_MS} ms, starts one probe
 * on a background thread, bounded by {@value #PROBE_TIMEOUT_MS} ms. The public
 * {@code /api/actuator/health} (the Railway deploy check and the "prod down"
 * probe) therefore never waits on a hung clamd, and anonymous callers cannot
 * hold request threads through it.
 *
 * <p>Never {@code DOWN}: a scanner outage does not take the API down. It only
 * stops uploads (they fail closed), so it is reported here and alerted on
 * separately. Opt out with {@code management.health.clamav.enabled=false}.
 */
@Component("clamav")
@ConditionalOnEnabledHealthIndicator("clamav")
public class ClamAvHealthIndicator implements HealthIndicator {

    static final long REFRESH_MS = 30_000;
    static final int PROBE_TIMEOUT_MS = 2_000;
    static final String DETAIL_CONFIGURED = "configured";

    private static final ExecutorService PROBES = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "clamd-health-probe");
        thread.setDaemon(true);
        return thread;
    });

    private final UploadScanner scanner;
    private final long refreshMs;
    private final int probeTimeoutMs;
    private final AtomicReference<Health> last = new AtomicReference<>();
    private final AtomicBoolean probing = new AtomicBoolean();
    private volatile long lastProbeStartedNanos;
    private volatile boolean probedOnce;

    @org.springframework.beans.factory.annotation.Autowired
    public ClamAvHealthIndicator(UploadScanner scanner) {
        this(scanner, REFRESH_MS, PROBE_TIMEOUT_MS);
    }

    ClamAvHealthIndicator(UploadScanner scanner, long refreshMs, int probeTimeoutMs) {
        this.scanner = scanner;
        this.refreshMs = refreshMs;
        this.probeTimeoutMs = probeTimeoutMs;
    }

    @Override
    public Health health() {
        if (!(scanner instanceof ClamAvUploadScanner clamAv)) {
            return Health.unknown()
                .withDetail(DETAIL_CONFIGURED, false)
                .withDetail("engine", scanner.engine())
                .withDetail("uploadsScanned", false)
                .build();
        }
        refreshIfStale(clamAv.client());
        Health known = last.get();
        if (known != null) {
            return known;
        }
        return Health.unknown()
            .withDetail(DETAIL_CONFIGURED, true)
            .withDetail("checking", "the first probe has not finished yet")
            .build();
    }

    private void refreshIfStale(ClamAvClient client) {
        long now = System.nanoTime();
        boolean stale = !probedOnce || TimeUnit.NANOSECONDS.toMillis(now - lastProbeStartedNanos) >= refreshMs;
        if (!stale || !probing.compareAndSet(false, true)) {
            return;
        }
        lastProbeStartedNanos = now;
        probedOnce = true;
        try {
            PROBES.execute(() -> probe(client));
        } catch (RuntimeException rejected) {
            probing.set(false);
        }
    }

    private void probe(ClamAvClient client) {
        try {
            String version = client.version(probeTimeoutMs);
            last.set(Health.up()
                .withDetail(DETAIL_CONFIGURED, true)
                .withDetail("reachable", true)
                .withDetail("version", version)
                .withDetail("checkedAt", Instant.now().toString())
                .build());
        } catch (IOException | RuntimeException unreachable) {
            last.set(Health.unknown()
                .withDetail(DETAIL_CONFIGURED, true)
                .withDetail("reachable", false)
                .withDetail("error", unreachable.getClass().getSimpleName())
                .withDetail("uploads", "refused until the scanner answers")
                .withDetail("checkedAt", Instant.now().toString())
                .build());
        } finally {
            probing.set(false);
        }
    }
}
