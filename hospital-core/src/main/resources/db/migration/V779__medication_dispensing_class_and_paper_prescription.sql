-- =====================================================================
-- V779 (QA r117): prescription-only medicines at the pharmacy counter.
--
-- 1. clinical.medication_catalog_items.dispensing_class: how a medicine
--    may leave the counter: OVER_THE_COUNTER, PRESCRIPTION_ONLY or
--    UNCLASSIFIED. Every existing entry starts UNCLASSIFIED: nothing is
--    classified by this migration; a pharmacist classifies each entry
--    through the catalogue's approval circuit.
--
-- 2. clinical.pharmacy_sales: the paper prescription a counter sale was
--    made against (prescriber, date, facility or licence number). All
--    nullable: a sale of over-the-counter medicines states none.
--
-- Additive, idempotent. ADD COLUMN with a constant default rewrites no
-- row (PostgreSQL 11+).
-- =====================================================================
ALTER TABLE clinical.medication_catalog_items
    ADD COLUMN IF NOT EXISTS dispensing_class VARCHAR(32) NOT NULL DEFAULT 'UNCLASSIFIED';

ALTER TABLE clinical.pharmacy_sales
    ADD COLUMN IF NOT EXISTS paper_prescriber_name VARCHAR(200);

ALTER TABLE clinical.pharmacy_sales
    ADD COLUMN IF NOT EXISTS paper_prescription_date DATE;

ALTER TABLE clinical.pharmacy_sales
    ADD COLUMN IF NOT EXISTS paper_prescriber_reference VARCHAR(120);
