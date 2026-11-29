-- V485: the dates of an insurer claim are checked against the care they cover (QA D4850, D4851, r82).
--
-- billing.insurer_claim_batches - a sent bordereau's send date can be corrected by finance once the payer
--   has answered (it can no longer be cancelled then). The corrected date replaces submitted_on, so the
--   ageing runs from it; the date first typed, who corrected it, when, and why are kept beside it. The
--   amounts and the number never change. Each correction is also written to the audit log.
--
-- billing.insurer_claim_refusals - the day of the payer's decision, as printed on its statement. Required
--   for every refusal recorded from now on, never before the bordereau was sent; NULL on the refusals
--   recorded before this migration (their entry time stays the only date known).
--
-- Additive and idempotent (IF NOT EXISTS). Plain DDL, no DO block. No automated rollback (forward-only).

ALTER TABLE billing.insurer_claim_batches ADD COLUMN IF NOT EXISTS submitted_on_first DATE;
ALTER TABLE billing.insurer_claim_batches ADD COLUMN IF NOT EXISTS send_date_corrected_at TIMESTAMP;
ALTER TABLE billing.insurer_claim_batches ADD COLUMN IF NOT EXISTS send_date_corrected_by UUID;
ALTER TABLE billing.insurer_claim_batches ADD COLUMN IF NOT EXISTS send_date_correction_reason VARCHAR(500);

ALTER TABLE billing.insurer_claim_refusals ADD COLUMN IF NOT EXISTS decided_on DATE;
