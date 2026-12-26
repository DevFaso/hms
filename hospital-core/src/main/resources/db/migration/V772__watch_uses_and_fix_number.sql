-- V772: the watch agents keep their counts, and a fixed issue can name its pull request (docs/watch-agents.md).
-- watch_uses: how many requests of a watched function succeeded on a day, added up by every server, so a restart no
-- longer shows every function as unused. A day, a function and a number: no hospital, no user, no patient.
-- fixed_in_pull_request: the number of the pull request that fixed the issue, when one did. A number only, so no name
-- can be typed there.
-- Additive and idempotent. No automated rollback: both are unused where app.watch.enabled is false.
CREATE TABLE IF NOT EXISTS platform.watch_uses (
    use_day DATE NOT NULL,
    function_code VARCHAR(40) NOT NULL,
    uses BIGINT NOT NULL,
    CONSTRAINT pk_watch_uses PRIMARY KEY (use_day, function_code)
);

ALTER TABLE platform.watch_findings ADD COLUMN IF NOT EXISTS fixed_in_pull_request INTEGER;
