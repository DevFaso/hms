-- V520 (scorecard M6): a hospital's tax attachment, which decides whether the invoices and receipts e-Keneya
-- prints must say they are management documents and not the certified invoice (FEC) the hospital's own approved
-- billing unit issues. DGE and DME: notice « ne vaut pas facture certifiée ». UNKNOWN (the default): the softer
-- « Document de gestion ». RSI and CME: no notice. Additive; a hospital with no row is UNKNOWN.
ALTER TABLE hospital.hospital_billing_policies
    ADD COLUMN IF NOT EXISTS tax_attachment VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN';

ALTER TABLE hospital.hospital_billing_policies
    DROP CONSTRAINT IF EXISTS ck_hbpolicy_tax_attachment;

ALTER TABLE hospital.hospital_billing_policies
    ADD CONSTRAINT ck_hbpolicy_tax_attachment CHECK (tax_attachment IN ('DGE', 'DME', 'RSI', 'CME', 'UNKNOWN'));
