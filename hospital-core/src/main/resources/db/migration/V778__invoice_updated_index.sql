-- =====================================================================
-- V778: the watch agents' data checks read, every 5 minutes, the invoices
-- written in the last days (updated_at) and compare each total with its
-- lines. The column was not indexed, so that read every invoice.
--
-- CREATE INDEX holds back the writes to billing.billing_invoices until
-- this migration commits; the table is small. One table, one statement.
--
-- Additive, idempotent.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_bi_updated_at
    ON billing.billing_invoices (updated_at);
