-- V745: the watch agents' findings (platform.watch_findings).
-- One row per issue a watch agent reported, with the main agent's decision. Holds a route pattern, a response code and
-- at most the id of a dispense, a payment or a counter sale: no patient, no user, no request content.
-- Additive and idempotent. No automated rollback: the table is unused where app.watch.enabled is false.
CREATE TABLE IF NOT EXISTS platform.watch_findings (
    id UUID PRIMARY KEY,
    finding_number INTEGER,
    function_code VARCHAR(40) NOT NULL,
    rule_code VARCHAR(60) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    http_method VARCHAR(10),
    route VARCHAR(255),
    response_code INTEGER,
    reference_id UUID,
    occurrences INTEGER NOT NULL,
    checks INTEGER NOT NULL,
    first_seen_at TIMESTAMP NOT NULL,
    last_seen_at TIMESTAMP NOT NULL,
    next_check_at TIMESTAMP,
    decided_at TIMESTAMP,
    resolved_at TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT uq_watch_finding_number UNIQUE (finding_number)
);

CREATE INDEX IF NOT EXISTS idx_watch_finding_status ON platform.watch_findings (status);
CREATE INDEX IF NOT EXISTS idx_watch_finding_rule_ref ON platform.watch_findings (rule_code, reference_id);
