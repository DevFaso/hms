package com.example.hms.model.platform;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A failure a server noted and the round has not read yet (V776). What a finding names and no more: the rule, the
 * function, the method, the route pattern, the response code and the time. Never a patient, a user or a body. The codes
 * are kept as text: a row written by another version of the server must never stop the round.
 */
@Entity
@Table(name = "watch_failures_waiting", schema = "platform")
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class WatchFailureWaiting {

    @Id
    private UUID id;

    @Column(name = "rule_code", nullable = false, length = 60)
    private String ruleCode;

    @Column(name = "function_code", nullable = false, length = 40)
    private String functionCode;

    @Column(name = "http_method", nullable = false, length = 10)
    private String httpMethod;

    @Column(name = "route", nullable = false, length = 255)
    private String route;

    /** 0 where nothing was answered: a medicine check that broke. */
    @Column(name = "response_code", nullable = false)
    private int responseCode;

    @Column(name = "reads_only", nullable = false)
    private boolean readsOnly;

    @Column(name = "seen_at", nullable = false)
    private LocalDateTime seenAt;
}
