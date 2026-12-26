-- =====================================================================
-- V750: the watch agents (#1765) read the last minutes of four tables
-- every 15 s, by created_at and, for payments, also by confirmed_at
-- (declared earlier, confirmed since). None of these columns was indexed,
-- so each read went through the whole table. V750 to V753 index them.
-- clinical.stock_transactions already has idx_st_date and idx_st_lot.
--
-- One migration per table, on purpose: CREATE INDEX holds back the writes
-- to its table until its migration commits. Holding one table while
-- waiting for the next deadlocks with a dispense cancellation, which
-- changes the dispense and then its payments.
--
-- Additive, plain statements, idempotent.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_pt_created_at ON billing.payment_transactions (created_at);

CREATE INDEX IF NOT EXISTS idx_pt_confirmed_at
    ON billing.payment_transactions (confirmed_at)
    WHERE confirmed_at IS NOT NULL;
