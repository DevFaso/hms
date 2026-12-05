-- V491: an insured pharmacy fill that the patient returns in part gives back the insurer's share of it too
-- (QA D5041, r83), and a pharmacy receipt names who paid what (QA D5040, r83).
--
-- billing.pharmacy_claims.returned_amount - what patient returns took off the claim since it was made: the claim's
--   amount stays the figure first asked of the payer, and amount - returned_amount is what the payer still owes.
--   Zero on every claim made before this migration (no claim is changed here: claims are financial records; a
--   return recorded before it is listed by the pharmacy reconciliation as CLAIM_RETURN_MISMATCH).
--
-- billing.pharmacy_claims.version - optimistic lock: a return that takes part of a claim off and a payer decision
--   recorded at the same moment never overwrite each other (every claim writer also takes the fill's row lock).
--
-- billing.pharmacy_claims.credit_cleared_amount / credit_cleared_at / credit_cleared_by - a return recorded after
--   the payer PAID the claim leaves the hospital owing the payer that part back. The pharmacy reconciliation lists
--   it (CLAIM_CREDIT_DUE) until a money desk records it settled with the payer; zero / NULL until then.
--
-- billing.pharmacy_claim_adjustments - one row per change a return made to a claim: the return movement, the
--   amount taken off (negative), the claim's status at that moment (a claim already sent, accepted or paid is never
--   edited, it is adjusted) and who recorded the return. One row per claim and return movement.
--
-- billing.pharmacy_payments.insurer_share / previously_paid - the insurer's share of the fill and what the patient
--   had already paid on it when this payment was taken, so the receipt prints them as they were. NULL on the
--   payments taken before this migration (the receipt then reads them from the payments before it).
--
-- Additive and idempotent (IF NOT EXISTS). Plain DDL, no DO block. No automated rollback (forward-only).

ALTER TABLE billing.pharmacy_claims ADD COLUMN IF NOT EXISTS returned_amount NUMERIC(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE billing.pharmacy_claims ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE billing.pharmacy_claims ADD COLUMN IF NOT EXISTS credit_cleared_amount NUMERIC(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE billing.pharmacy_claims ADD COLUMN IF NOT EXISTS credit_cleared_at TIMESTAMP WITHOUT TIME ZONE;
ALTER TABLE billing.pharmacy_claims ADD COLUMN IF NOT EXISTS credit_cleared_by UUID;

CREATE TABLE IF NOT EXISTS billing.pharmacy_claim_adjustments (
    id                     UUID            NOT NULL DEFAULT gen_random_uuid(),
    claim_id               UUID            NOT NULL,
    dispense_id            UUID            NOT NULL,
    hospital_id            UUID            NOT NULL,
    return_transaction_id  UUID,
    amount                 NUMERIC(12, 2)  NOT NULL,
    claim_status           VARCHAR(30)     NOT NULL,
    reason                 VARCHAR(255)    NOT NULL,
    recorded_by            UUID,
    created_at             TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT now(),
    updated_at             TIMESTAMP WITHOUT TIME ZONE NOT NULL DEFAULT now(),
    PRIMARY KEY (id),
    CONSTRAINT fk_pca_claim    FOREIGN KEY (claim_id)    REFERENCES billing.pharmacy_claims(id),
    CONSTRAINT fk_pca_dispense FOREIGN KEY (dispense_id) REFERENCES clinical.dispenses(id),
    CONSTRAINT fk_pca_hospital FOREIGN KEY (hospital_id) REFERENCES hospital.hospitals(id)
);

CREATE INDEX IF NOT EXISTS idx_pca_claim ON billing.pharmacy_claim_adjustments (claim_id);
CREATE INDEX IF NOT EXISTS idx_pca_dispense ON billing.pharmacy_claim_adjustments (dispense_id);
-- One adjustment per claim and return movement (NULLs are distinct: a claim made after the returns, a cancel).
CREATE UNIQUE INDEX IF NOT EXISTS uq_pca_claim_return
    ON billing.pharmacy_claim_adjustments (claim_id, return_transaction_id);

ALTER TABLE billing.pharmacy_payments ADD COLUMN IF NOT EXISTS insurer_share NUMERIC(12, 2);
ALTER TABLE billing.pharmacy_payments ADD COLUMN IF NOT EXISTS previously_paid NUMERIC(12, 2);
