-- =====================================================================
-- V746: which reflex lab orders followed a VALIDATED result (QA R116 RT2-L1).
--
-- Since R116-P2-02 a reflex order is added only when its parent's result is
-- validated, and the portal says « Suite au résultat validé de la demande
-- LAB-… ». Orders added before that (backfilled by V725) fired when a result
-- was typed, never validated, and must not say so. The new code path sets
-- reflex_after_validation = TRUE on the orders it adds; a reflex order where
-- it is NULL is one from before, and the portal names its parent neutrally
-- (« Suite à la demande LAB-… »).
--
-- Additive: one nullable column, no backfill (an order added since the fix
-- and before this column only loses the word « validé »). To undo, drop it.
-- =====================================================================

ALTER TABLE lab.lab_orders ADD COLUMN IF NOT EXISTS reflex_after_validation BOOLEAN;
