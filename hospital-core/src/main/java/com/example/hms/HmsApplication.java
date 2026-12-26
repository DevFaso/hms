package com.example.hms;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

// Redis is only used as a shared token-blacklist via RedisTemplate, not as a
// Spring Data repository store. Excluding RedisRepositoriesAutoConfiguration
// prevents Spring Data Redis from scanning every JPA repository on startup
// (which produced hundreds of INFO warnings and slowed boot enough to risk
// Railway's healthcheck timeout).
@SpringBootApplication(exclude = { DataRedisRepositoriesAutoConfiguration.class })
@ConfigurationPropertiesScan
@EnableScheduling
public class HmsApplication {

    public static void main(String[] args) {
        // The server's zone is UTC, set before anything reads the clock. A zone-less time on the wire and in
        // the database is UTC, and the server reads "now" in its default zone (LocalDateTime.now(), the shared
        // Clock bean, the clinical-timestamp validator): the two agree only in UTC. The containers already
        // run in UTC; this makes it a fact of the application, not of the machine it starts on.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(HmsApplication.class, args);
    }
}
