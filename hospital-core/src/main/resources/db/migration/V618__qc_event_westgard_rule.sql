-- =====================================================================
-- V618 — the Westgard rule a quality-control run broke.
--
-- A control was read alone: only a control beyond 3 SD (1-3s) rejected a
-- run, so two consecutive controls beyond 2 SD on the same side were both
-- stored as accepted. The service now reads each control with the ones
-- before it (2-2s, R-4s, 4-1s) and records which rule it broke, so the
-- dashboard can name it.
--
-- Adds:   lab.qc_events.westgard_rule (nullable; 1_3S, 2_2S, R_4S, 4_1S
--         reject the run, 1_2S is the warning, NULL is no rule).
-- Data:   the runs already recorded get the rule their own SD flag
--         states (beyond 3 SD = 1_3S, beyond 2 SD = 1_2S). Nothing else is
--         re-read: no stored decision (passed) is changed, and no past run
--         is rejected after the fact.
-- Idempotent: ADD COLUMN IF NOT EXISTS; the update only fills NULLs.
-- Rollback: forward-only; the column is additive and nullable.
-- =====================================================================

ALTER TABLE lab.qc_events
    ADD COLUMN IF NOT EXISTS westgard_rule VARCHAR(20);

UPDATE lab.qc_events
   SET westgard_rule = CASE sd_flag WHEN 'OUTSIDE_3SD' THEN '1_3S' ELSE '1_2S' END
 WHERE westgard_rule IS NULL
   AND sd_flag IN ('OUTSIDE_3SD', 'OUTSIDE_2SD');
