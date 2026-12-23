-- =====================================================================
-- V750: indexes for the reads the watch agents (#1765) repeat every 15 s.
--
-- Each read asks for the rows of the last minutes by created_at, and for
-- payments also by confirmed_at (declared earlier, confirmed since). None
-- of these columns was indexed, so each read went through the whole table.
-- clinical.stock_transactions already has idx_st_date and idx_st_lot.
--
-- Additive, plain statements, idempotent. Each CREATE INDEX holds back the
-- writes to its table until the migration ends (all five together: under a
-- second on 500 000 rows a table).
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_pt_created_at ON billing.payment_transactions (created_at);

CREATE INDEX IF NOT EXISTS idx_pt_confirmed_at
    ON billing.payment_transactions (confirmed_at)
    WHERE confirmed_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_pp_created_at ON billing.pharmacy_payments (created_at);

CREATE INDEX IF NOT EXISTS idx_psale_created_at ON clinical.pharmacy_sales (created_at);

CREATE INDEX IF NOT EXISTS idx_disp_created_at ON clinical.dispenses (created_at);
