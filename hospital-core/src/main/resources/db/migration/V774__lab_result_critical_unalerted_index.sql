-- =====================================================================
-- V774: the lab watch agent reads, every 15 s, the lab results released
-- in the last minutes that are flagged critical and carry no alert stamp.
-- The index holds only those rows: none when the alerts work, so it costs
-- a write nothing in the normal case.
--
-- CREATE INDEX holds back the writes to lab.lab_results until this
-- migration commits: install it while the laboratory is quiet. One table,
-- one statement.
--
-- Additive, idempotent.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_lab_results_critical_unalerted
    ON lab.lab_results (released_at)
    WHERE released AND abnormal_flag = 'CRITICAL' AND critical_notified_at IS NULL;
