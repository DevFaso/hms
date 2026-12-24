-- V744 (review of #1801): whether a person typed an invoice line at the till, or the server posted it (the visit's
-- checkout, a delivery, bed days). The price-link check counts the consultations the checkout posted. The line's reason
-- cannot say it: the checkout's own line gets one when it is issued at 0 F or priced from 0 F, and a line typed at the
-- till loses its reason when an overridden price goes back to the price list.
-- Set once, when the line is created. Every line written before this is false: the line did not say who made it, and the
-- check goes on counting it as it did.
-- Additive: a constant default, so the table is not rewritten and an application one version older still inserts lines.
-- Forward-only, no rollback declared.
ALTER TABLE billing.invoice_items ADD COLUMN IF NOT EXISTS added_by_hand BOOLEAN NOT NULL DEFAULT FALSE;
