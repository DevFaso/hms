-- Owner decision 2026-12-14 (go-live line D3): a release-of-information request must no longer pass its
-- internal response target silently. Each reminder is sent once per request: the day it is sent is recorded.
-- Additive and nullable: legacy rows keep NULL, which only means "not yet reminded".
ALTER TABLE clinical.roi_requests ADD COLUMN IF NOT EXISTS due_soon_reminded_on DATE;
ALTER TABLE clinical.roi_requests ADD COLUMN IF NOT EXISTS due_reminded_on DATE;
