-- =====================================================================
-- V653 — the hospital stay a labour episode belongs to
-- (QA r97, R97-38).
--
-- The birth charge was raised with no visit, so it stayed outside the
-- stay's billing. A labour episode now names the labour admission it
-- belongs to, set when the episode is opened during that stay or when
-- the woman is admitted in labour after it was opened. The charge reads
-- the stay's visit through it. NULL means no stay was known at that
-- moment (every existing row): nothing is linked after the fact, and
-- such a charge stays without a visit.
--
-- A bare identifier, like clinical.encounters.admission_id: no foreign
-- key. Strictly additive, nullable, no backfill; guarded with
-- IF NOT EXISTS. Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.labor_episodes
    ADD COLUMN IF NOT EXISTS admission_id UUID;
