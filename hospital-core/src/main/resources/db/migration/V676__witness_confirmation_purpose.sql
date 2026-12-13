-- =====================================================================
-- V676 — what a witness's confirmation was given for (QA r97, R97-28).
--
-- A witness now also confirms at the bedside, for a controlled dose.
-- The confirmation keeps its purpose (STOCK_MOVEMENT or ADMINISTRATION)
-- and is looked up by it, so one given for a dose never stands for a
-- movement of the pharmacy's stock, nor the reverse.
--
-- Every existing row was given for a stock movement: the default says
-- so, for them and for any row written without the column.
--
-- Strictly additive, nullable; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.stock_witness_confirmations
    ADD COLUMN IF NOT EXISTS purpose VARCHAR(32) DEFAULT 'STOCK_MOVEMENT';
