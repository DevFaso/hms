package com.example.hms.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * The watch agents' settings ({@code app.watch.*}). Off unless an environment turns them on; only dev does.
 *
 * @param enabled       whether requests are watched and the agents run
 * @param recheckDelay  how long after a report the main agent asks for the second check
 * @param slowThreshold a successful request longer than this is reported as slow
 * @param lookback      how far back the data rules read
 */
@ConfigurationProperties(prefix = "app.watch")
public record WatchAgentsProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("30s") Duration recheckDelay,
    @DefaultValue("8s") Duration slowThreshold,
    @DefaultValue("30m") Duration lookback) {
}
