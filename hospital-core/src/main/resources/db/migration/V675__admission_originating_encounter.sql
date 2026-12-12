-- =====================================================================
-- V675 — the visit an admission came from
-- (QA r97, R97-31; owner decision 2026-12-12).
--
-- A patient seen at the desk and admitted the same day is one episode.
-- The stay keeps its own encounter; the admission now records the open
-- visit it ended (the walk-in, the consultation, the emergency visit),
-- so billing and the chart can read the two as one episode. NULL means
-- a direct admission, or a row from before this column (every existing
-- row).
--
-- Strictly additive, nullable, no backfill; guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- V676–V679 are reserved for the same branch and unused.
-- =====================================================================
ALTER TABLE public.admissions
    ADD COLUMN IF NOT EXISTS originating_encounter_id UUID;
