-- V831 (running-app check of #1949): a counted invoice that is cancelled and issued again was billed twice, on the
-- corrected invoice and on the visit's draft. billing.counted_care_recharges (V830) kept only the charge a visit is
-- owed when a counted line stops billing. It now also keeps the opposite work owed: care the visit's draft took
-- that an invoice naming no visit, issued since, bills (BILLED_ELSEWHERE), to be taken off the draft. Such a row
-- names a line of the invoice issued and counts no act (acts_before = 0).
--
-- Additive: one column with a default (every existing row is a STOPPED one), and the act check widened for the new
-- reason. Idempotent, plain DDL.
ALTER TABLE billing.counted_care_recharges
    ADD COLUMN IF NOT EXISTS reason VARCHAR(30) NOT NULL DEFAULT 'STOPPED';

ALTER TABLE billing.counted_care_recharges DROP CONSTRAINT IF EXISTS ck_counted_care_recharge_acts;
ALTER TABLE billing.counted_care_recharges
    ADD CONSTRAINT ck_counted_care_recharge_acts
    CHECK ((reason = 'STOPPED' AND acts_before > 0) OR (reason = 'BILLED_ELSEWHERE' AND acts_before = 0));

COMMENT ON COLUMN billing.counted_care_recharges.reason IS
    'STOPPED: a counted line stopped billing, the visit is charged. BILLED_ELSEWHERE: an invoice naming no visit was issued, what it bills leaves the visit''s draft.';
