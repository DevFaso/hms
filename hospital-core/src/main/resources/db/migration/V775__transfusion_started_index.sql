-- =====================================================================
-- V775: the blood bank watch agent reads, every 15 s, the transfusions
-- started in the last minutes (started_at). The column was not indexed.
--
-- CREATE INDEX holds back the writes to clinical.transfusion_administrations
-- until this migration commits; the table is small. One table, one statement.
--
-- Additive, idempotent.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_admin_started_at
    ON clinical.transfusion_administrations (started_at);
