-- V514: credit notes carry their own sequential number (owner decision 2026-12-05, refunds and returns).
--
-- A credit note is a document of its own: it cites the invoice it corrects and is numbered in an unbroken
-- series per hospital and year, CODE-AV-YYYY-000001, like the invoices (V190). A number is never reused: a
-- reversed credit note keeps its number.
--
-- 1. billing.invoice_adjustments.credit_note_number: null for a discount or a waiver.
-- 2. billing.credit_note_number_sequences: one counter per hospital and year, read under a row lock.
-- 3. The credit notes already written are numbered in the order they were made, and each counter starts
--    after the last number given. Idempotent: a numbered row is not numbered again.
--
-- No DO block.

ALTER TABLE billing.invoice_adjustments
    ADD COLUMN IF NOT EXISTS credit_note_number VARCHAR(40);

CREATE INDEX IF NOT EXISTS idx_ia_credit_note_number
    ON billing.invoice_adjustments (credit_note_number);

CREATE TABLE IF NOT EXISTS billing.credit_note_number_sequences (
    id            UUID         NOT NULL,
    hospital_id   UUID         NOT NULL,
    sequence_year INTEGER      NOT NULL,
    last_value    BIGINT       NOT NULL,
    created_at    TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    updated_at    TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    CONSTRAINT pk_credit_note_number_sequences PRIMARY KEY (id),
    CONSTRAINT uk_cns_hospital_year UNIQUE (hospital_id, sequence_year),
    CONSTRAINT fk_cns_hospital FOREIGN KEY (hospital_id) REFERENCES hospital.hospitals (id) ON DELETE CASCADE
);

UPDATE billing.invoice_adjustments a
   SET credit_note_number = d.prefix || '-AV-' || CAST(d.yr AS VARCHAR) || '-' || LPAD(CAST(d.n AS VARCHAR), 6, '0')
  FROM (
        SELECT ia.id,
               CAST(EXTRACT(YEAR FROM ia.created_at) AS INTEGER) AS yr,
               ROW_NUMBER() OVER (PARTITION BY bi.hospital_id, EXTRACT(YEAR FROM ia.created_at)
                                  ORDER BY ia.created_at, ia.id) AS n,
               COALESCE(NULLIF(LEFT(UPPER(REGEXP_REPLACE(COALESCE(h.code, ''), '[^A-Za-z0-9]', '', 'g')), 20), ''),
                        'INV') AS prefix
          FROM billing.invoice_adjustments ia
          JOIN billing.billing_invoices bi ON bi.id = ia.invoice_id
          JOIN hospital.hospitals h ON h.id = bi.hospital_id
         WHERE ia.adjustment_type = 'CREDIT_NOTE'
           AND NOT EXISTS (SELECT 1 FROM billing.invoice_adjustments done
                            WHERE done.credit_note_number IS NOT NULL)
       ) d
 WHERE d.id = a.id
   AND a.credit_note_number IS NULL;

INSERT INTO billing.credit_note_number_sequences (id, hospital_id, sequence_year, last_value, created_at, updated_at)
SELECT gen_random_uuid(), bi.hospital_id, CAST(EXTRACT(YEAR FROM ia.created_at) AS INTEGER), COUNT(*),
       CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
  FROM billing.invoice_adjustments ia
  JOIN billing.billing_invoices bi ON bi.id = ia.invoice_id
 WHERE ia.credit_note_number IS NOT NULL
 GROUP BY bi.hospital_id, CAST(EXTRACT(YEAR FROM ia.created_at) AS INTEGER)
ON CONFLICT (hospital_id, sequence_year) DO NOTHING;
