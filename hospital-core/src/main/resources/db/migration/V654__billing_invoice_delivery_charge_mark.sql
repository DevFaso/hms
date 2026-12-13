-- =====================================================================
-- V654 — the birth charge is marked as such on its invoice
-- (QA r97, R97-38).
--
-- The birth charge is now raised on the visit of the labour stay. A
-- visit has one visit invoice, opened at checkout; the birth charge is
-- its own invoice beside it (as the check-in copay is) and must not be
-- taken for the visit invoice. TRUE marks an invoice opened by the
-- delivery charge; NULL is every other invoice (and every existing row).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE billing.billing_invoices
    ADD COLUMN IF NOT EXISTS delivery_charge BOOLEAN;
