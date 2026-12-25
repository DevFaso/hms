package com.example.hms.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * The watch agents' data checks ({@code app.watch.data-checks.*}); they run only where {@code app.watch.enabled} is true.
 *
 * @param every    the pause between two rounds of checks
 * @param lookback how far back a check bounded by a period reads
 * @param overdue  how long after it was due a message still waiting is reported
 * @param reviewDue how long after its closing a till with a difference may wait for its review
 */
@ConfigurationProperties(prefix = "app.watch.data-checks")
public record WatchDataCheckProperties(
    @DefaultValue("5m") Duration every,
    @DefaultValue("14d") Duration lookback,
    @DefaultValue("15m") Duration overdue,
    @DefaultValue("48h") Duration reviewDue) {
}
