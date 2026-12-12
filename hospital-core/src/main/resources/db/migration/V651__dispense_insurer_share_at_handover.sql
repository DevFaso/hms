-- =====================================================================
-- V651 — the insurer's share a fill left the counter on
-- (QA r97, R97-15).
--
-- An insured patient who has paid their share takes the medicine; the
-- share the plan's rules put on the insurer is a receivable. It was
-- recomputed from the coverage and the claims on every read, so a closed
-- day's reconciliation could move after the fact. The amount is now
-- recorded on the fill when it is handed over, and the claim for it is
-- drafted at the same moment. NULL means the fill left on no plan share
-- (every existing row).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- V652–V654 are reserved for the same branch and unused.
-- =====================================================================
ALTER TABLE clinical.dispenses
    ADD COLUMN IF NOT EXISTS insurer_share_at_handover NUMERIC(12, 2);
