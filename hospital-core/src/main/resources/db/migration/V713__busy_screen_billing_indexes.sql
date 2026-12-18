-- =====================================================================
-- V713 — busy screens: the indexes the billing reads need.
--
-- Measured on a made-up hospital of 50 000 patients and 100 000 invoices
-- (BusyHospitalPerformanceIT): a patient's invoices, the overdue count and
-- an invoice's lines each read the whole table.
--
--   billing_invoices (patient_id, hospital_id): a patient's invoices here
--     (reception balances, payments pending, the patient's billing tab)
--   billing_invoices (hospital_id, status, due_date): the overdue invoices
--   invoice_items (billing_invoice_id): the lines of an invoice
--
-- Indexes only: no row and no result changes. Guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_bi_patient_hospital
    ON billing.billing_invoices (patient_id, hospital_id);

CREATE INDEX IF NOT EXISTS idx_bi_hospital_status_due
    ON billing.billing_invoices (hospital_id, status, due_date);

CREATE INDEX IF NOT EXISTS idx_invoice_item_invoice
    ON billing.invoice_items (billing_invoice_id);
