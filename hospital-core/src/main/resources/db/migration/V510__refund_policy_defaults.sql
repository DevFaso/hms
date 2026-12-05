-- V510 (owner decision 2026-12-05, refunds and returns): the refund policy a
-- hospital sets for itself, and the listed reason of a medicine refund.
--
-- hospital.hospital_billing_policies
--   medicine_refund_reasons  the reasons a medicine refund may give, as a
--     comma-separated list of MedicineRefundReason names. NULL = the default
--     list (DISPENSING_ERROR, DEFECTIVE_PRODUCT, RECALLED_BATCH, OVERCHARGE).
--     RECALLED_BATCH and OVERCHARGE are always allowed: the service adds them
--     back whatever is stored.
--   refund_admin_threshold   the amount (whole francs CFA) above which only a
--     hospital administrator approves a refund. NULL = the default, 50 000.
--   A hospital with no row uses both defaults.
--
-- clinical.pharmacy_refunds.reason_code  the listed reason of a medicine
--   refund. NULL on refunds asked before this migration (they keep their
--   free-text reason); required by the service from now on.
--
-- Additive and idempotent (IF NOT EXISTS, DROP CONSTRAINT IF EXISTS before
-- each ADD). Plain DDL, no DO block. Forward-only.

ALTER TABLE hospital.hospital_billing_policies
    ADD COLUMN IF NOT EXISTS medicine_refund_reasons VARCHAR(200);
ALTER TABLE hospital.hospital_billing_policies
    ADD COLUMN IF NOT EXISTS refund_admin_threshold NUMERIC(12, 2);

ALTER TABLE hospital.hospital_billing_policies DROP CONSTRAINT IF EXISTS ck_hbpolicy_refund_threshold;
ALTER TABLE hospital.hospital_billing_policies ADD CONSTRAINT ck_hbpolicy_refund_threshold
    CHECK (refund_admin_threshold IS NULL OR refund_admin_threshold >= 0);

ALTER TABLE clinical.pharmacy_refunds
    ADD COLUMN IF NOT EXISTS reason_code VARCHAR(30);

ALTER TABLE clinical.pharmacy_refunds DROP CONSTRAINT IF EXISTS ck_pharmacy_refund_reason_code;
ALTER TABLE clinical.pharmacy_refunds ADD CONSTRAINT ck_pharmacy_refund_reason_code
    CHECK (reason_code IS NULL OR reason_code IN
        ('DISPENSING_ERROR', 'DEFECTIVE_PRODUCT', 'RECALLED_BATCH', 'OVERCHARGE', 'GOODWILL'));
