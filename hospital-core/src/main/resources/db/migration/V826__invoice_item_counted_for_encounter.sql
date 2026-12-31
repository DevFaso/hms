-- V826: checkout de-duplication across invoices that name no visit (QA r127).
--
-- A cashier can bill and take payment for care on an invoice that names no visit. The checkout of the
-- patient's visit then billed the same care again on the visit's draft. The checkout now counts such a
-- line as billing the visit's care, and records here which visit it was counted for, so one paid line
-- is never counted for two visits (the second visit's care would otherwise be left unbilled).
--
-- Additive and nullable: no existing row is changed; a line never counted for a visit stays NULL.
-- A plain id like source_order_id: nothing is loaded through it and no amount depends on it.

ALTER TABLE billing.invoice_items
    ADD COLUMN IF NOT EXISTS counted_for_encounter_id UUID;

COMMENT ON COLUMN billing.invoice_items.counted_for_encounter_id IS
    'The visit whose checkout counted this line (on an invoice that names no visit) as already billing its care; NULL otherwise. Written once.';
