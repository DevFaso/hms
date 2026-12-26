-- V754: a duplicate names both payments, the one reported and the one it repeats (review of #1765). Known by the later
-- payment alone, a dismissed duplicate hid any new pair with that payment. Holds an id only; null for the other rules
-- and for what was reported before. Additive and idempotent.
ALTER TABLE platform.watch_findings ADD COLUMN IF NOT EXISTS paired_with_id UUID;
