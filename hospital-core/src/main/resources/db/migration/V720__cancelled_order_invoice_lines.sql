-- V720 (QA R116-P2-01): a clinical order cancelled after checkout no longer stays billed in silence.
--
-- 1. billing.invoice_items.source_order_cancelled_at: when the order a line bills was cancelled (or voided) while
--    the line stood on an invoice already issued. An issued invoice is never rewritten: the line keeps its amount,
--    and this stamp marks it for a credit note under the existing refund rules. Null for every other line.
-- 2. billing.invoice_line_removals.source_order_type / source_order_id: a draft line taken off because its order
--    was cancelled names that order, so the cashier sees why the line left the invoice. Both set or both null.
-- 3. The removals of one invoice, read when the invoice is opened.
-- Additive, plain statements, no DO block. Idempotent.

ALTER TABLE billing.invoice_items ADD COLUMN IF NOT EXISTS source_order_cancelled_at TIMESTAMP;

ALTER TABLE billing.invoice_line_removals ADD COLUMN IF NOT EXISTS source_order_type VARCHAR(30);
ALTER TABLE billing.invoice_line_removals ADD COLUMN IF NOT EXISTS source_order_id UUID;

ALTER TABLE billing.invoice_line_removals DROP CONSTRAINT IF EXISTS ck_line_removal_source_order;
ALTER TABLE billing.invoice_line_removals
    ADD CONSTRAINT ck_line_removal_source_order
    CHECK ((source_order_type IS NULL) = (source_order_id IS NULL));

CREATE INDEX IF NOT EXISTS idx_line_removal_invoice ON billing.invoice_line_removals (invoice_id);

-- The flagged lines of a hospital, listed until a credit note settles them.
CREATE INDEX IF NOT EXISTS idx_item_source_order_cancelled
    ON billing.invoice_items (source_order_cancelled_at)
    WHERE source_order_cancelled_at IS NOT NULL;
