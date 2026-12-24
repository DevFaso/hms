-- V776: what a server's watch agents noted waits in the database, not in that server's memory (docs/watch-agents.md).
-- watch_failures_waiting: a failed request or a medicine check that broke, saved by the server that met it and read by
-- the round, whichever server runs it. A row is deleted once the round has read it. It carries what a finding names and
-- no more: rule, function, method, route pattern, response code, time. No hospital, no user, no patient.
-- watch_account_locks: when an account was locked, so a burst spread over several servers is counted as one. The time
-- only, never whose account. The round deletes the old ones.
-- Additive and idempotent. No automated rollback: both are unused where app.watch.enabled is false.
CREATE TABLE IF NOT EXISTS platform.watch_failures_waiting (
    id UUID NOT NULL,
    rule_code VARCHAR(60) NOT NULL,
    function_code VARCHAR(40) NOT NULL,
    http_method VARCHAR(10) NOT NULL,
    route VARCHAR(255) NOT NULL,
    response_code INTEGER NOT NULL,
    reads_only BOOLEAN NOT NULL,
    seen_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_watch_failures_waiting PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_watch_failures_waiting_seen ON platform.watch_failures_waiting (seen_at, id);

CREATE TABLE IF NOT EXISTS platform.watch_account_locks (
    id UUID NOT NULL,
    locked_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_watch_account_locks PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_watch_account_locks_at ON platform.watch_account_locks (locked_at);
