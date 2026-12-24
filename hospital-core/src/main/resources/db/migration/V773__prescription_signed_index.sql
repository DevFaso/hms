-- =====================================================================
-- V773: the prescribing watch agent reads, every 15 s, the prescriptions
-- signed in the last minutes (signed_at). The column was not indexed, so
-- each read went through the whole table.
--
-- CREATE INDEX holds back the writes to clinical.prescriptions until this
-- migration commits: install it while prescribing is quiet. One table, one
-- statement, so it waits for no other table while holding this one.
--
-- Additive, idempotent.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_rx_signed_at
    ON clinical.prescriptions (signed_at)
    WHERE signed_at IS NOT NULL;
