package com.example.hms.health;

import com.example.hms.upload.ClamAvClient;
import com.example.hms.upload.ClamAvUploadScanner;
import com.example.hms.upload.FakeClamd;
import com.example.hms.upload.NoOpUploadScanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The clamd health check answers from its last probe and never waits on clamd,
 * so the public health endpoint (deploy check, "prod down" probe) stays fast
 * when clamd hangs.
 */
@DisplayName("ClamAV health: answered at once from a background probe, never DOWN")
class ClamAvHealthIndicatorTest {

    private FakeClamd clamd;

    @AfterEach
    void stop() throws IOException {
        if (clamd != null) {
            clamd.close();
        }
    }

    private ClamAvHealthIndicator indicator(int scanTimeoutMs, int probeTimeoutMs) {
        ClamAvUploadScanner scanner = new ClamAvUploadScanner(
            new ClamAvClient(clamd.host(), clamd.port(), scanTimeoutMs, 1024 * 1024));
        return new ClamAvHealthIndicator(scanner, 0, probeTimeoutMs);
    }

    /** Asks until the answer matches, for at most five seconds; each call is timed. */
    private static Health until(ClamAvHealthIndicator indicator, Predicate<Health> wanted) {
        return await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(20))
            .until(() -> timedHealth(indicator), wanted);
    }

    private static Health timedHealth(ClamAvHealthIndicator indicator) {
        long started = System.nanoTime();
        Health health = indicator.health();
        assertThat((System.nanoTime() - started) / 1_000_000).as("a health call never waits on clamd")
            .isLessThan(200);
        return health;
    }

    @Test
    @DisplayName("a reachable clamd is UP with its version line")
    void up() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, 1024 * 1024);

        Health health = until(indicator(10_000, 500), h -> Status.UP.equals(h.getStatus()));

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("reachable", true);
        assertThat(String.valueOf(health.getDetails().get("version"))).startsWith("ClamAV ");
    }

    @Test
    @DisplayName("a clamd that never answers: every health call still returns at once, then reports it unreachable")
    void aHungClamdNeverSlowsTheHealthCall() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SILENT, 1024 * 1024);
        // A scan timeout of 10 s, as in production: the probe uses its own short budget.
        ClamAvHealthIndicator indicator = indicator(10_000, 300);

        Health health = until(indicator, h -> Boolean.FALSE.equals(h.getDetails().get("reachable")));

        assertThat(health.getStatus()).as("never DOWN: the overall health is the deploy check")
            .isEqualTo(Status.UNKNOWN);
        assertThat(health.getDetails()).containsEntry("reachable", false);
    }

    @Test
    @DisplayName("with no scanner configured the health check says so")
    void notConfigured() {
        Health none = new ClamAvHealthIndicator(new NoOpUploadScanner()).health();

        assertThat(none.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(none.getDetails()).containsEntry("configured", false);
    }
}
