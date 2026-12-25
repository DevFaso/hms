-- V756 (review of #1829): why the quantity of an invoice line was changed, beside override_reason (why its price is what
-- it is, or why it was added by hand). One column for both lost one of the two: a quantity changed on a line replaced the
-- reason it already had. The reasons kept until now stay where they are, shown as before.
-- Additive: a nullable column, no row rewritten; an application one version older still inserts and updates lines.
-- Forward-only, no rollback declared.
ALTER TABLE billing.invoice_items ADD COLUMN IF NOT EXISTS quantity_reason VARCHAR(500);
