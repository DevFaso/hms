package com.example.hms.model.platform;

import com.example.hms.enums.WatchFindingStatus;
import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;
import com.example.hms.enums.WatchSeverity;
import com.example.hms.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One issue a watch agent reported (V745). It names the route pattern, the response code and at most the ids of
 * the records concerned: never a patient, a user, a request body or a query string.
 */
@Entity
@Table(
    name = "watch_findings",
    schema = "platform",
    indexes = {
        @Index(name = "idx_watch_finding_status", columnList = "status"),
        @Index(name = "idx_watch_finding_rule_ref", columnList = "rule_code,reference_id")
    }
)
@Getter
@Setter
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class WatchFinding extends BaseEntity {

    /** A round and « Mark as fixed » can meet on one row: the later write fails instead of undoing the first. */
    @Version
    @Column(name = "version", nullable = false)
    private long version;

    /** Given when the finding is confirmed; the number people quote. */
    @Column(name = "finding_number", unique = true)
    private Integer findingNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "function_code", nullable = false, length = 40)
    private WatchFunction function;

    @Enumerated(EnumType.STRING)
    @Column(name = "rule_code", nullable = false, length = 60)
    private WatchRule rule;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 20)
    private WatchSeverity severity;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private WatchFindingStatus status;

    /** HTTP method, for the request rules. */
    @Column(name = "http_method", length = 10)
    private String httpMethod;

    /** Matched route pattern, ids left as placeholders. */
    @Column(name = "route", length = 255)
    private String route;

    @Column(name = "response_code")
    private Integer responseCode;

    /** The dispense, payment or counter sale concerned, for the data rules. */
    @Column(name = "reference_id")
    private UUID referenceId;

    /** The payment or counter sale that {@link #referenceId} repeats, for the duplicate rule (V754). */
    @Column(name = "paired_with_id")
    private UUID pairedWithId;

    @Column(name = "occurrences", nullable = false)
    private int occurrences;

    @Column(name = "checks", nullable = false)
    private int checks;

    @Column(name = "first_seen_at", nullable = false)
    private LocalDateTime firstSeenAt;

    @Column(name = "last_seen_at", nullable = false)
    private LocalDateTime lastSeenAt;

    @Column(name = "next_check_at")
    private LocalDateTime nextCheckAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    /** The pull request that fixed it, when one did (V772). A number, so no name can be typed there. */
    @Column(name = "fixed_in_pull_request")
    private Integer fixedInPullRequest;
}
