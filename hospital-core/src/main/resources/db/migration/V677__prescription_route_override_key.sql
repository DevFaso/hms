-- =====================================================================
-- V677 — what a route override answered (QA r101, R101-02; review of #1671)
--
-- A prescriber who keeps a route the product's form cannot be given by
-- writes a reason. The order now also records what that reason answered:
-- the product, its form and the ordered route. At the signature the
-- route check is passed only by a reason that answered the same three;
-- a reason written for another alert, or before the product's form
-- changed, no longer stands in for it. NULL means no route mismatch
-- was overridden (every existing row).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.prescriptions
    ADD COLUMN IF NOT EXISTS route_override_key VARCHAR(160);
