ALTER TABLE lab.lab_results
    ADD COLUMN IF NOT EXISTS return_reason varchar(500),
    ADD COLUMN IF NOT EXISTS workflow_version bigint NOT NULL DEFAULT 0;

-- A panel correction records both sets of values as JSON, which can exceed 2048 characters.
ALTER TABLE support.audit_event_logs ALTER COLUMN details TYPE text;
