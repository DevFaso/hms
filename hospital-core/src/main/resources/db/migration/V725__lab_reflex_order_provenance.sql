-- =====================================================================
-- V725: where a reflex lab order came from (defect R116-P2-02).
--
-- A reflex order was written with the clinical indication
-- « Reflex from order: <uuid> » and the necessity note
-- « Auto-generated reflex order triggered by result <uuid> »: English and a
-- raw id, shown to the clinician and the laboratory. Its origin is now kept
-- as data the portal labels in the reader's language:
--   * reflex_parent_order_id: the order whose validated result fired the
--     rule. A plain id, no foreign key: an order is never hard-deleted while
--     it has results, and a dangling id only loses the label.
--   * reflex_parent_order_number: that order's readable number (LAB-000037),
--     immutable once assigned, so a list read needs no second lookup.
--   * reflex_rule_id: the rule that fired (plain id; a rule can be removed).
--
-- Legacy rows are backfilled from the old text when it parses and the parent
-- still exists; their clinical indication and necessity note become the
-- parent's own (the clinician's words, which the child continues). A rule id
-- is filled only when exactly one rule links the two tests.
--
-- Additive: ADD COLUMN / CREATE INDEX IF NOT EXISTS plus updates of rows whose
-- text is the machine-written English. To undo, drop the three columns.
-- =====================================================================

ALTER TABLE lab.lab_orders ADD COLUMN IF NOT EXISTS reflex_parent_order_id UUID;
ALTER TABLE lab.lab_orders ADD COLUMN IF NOT EXISTS reflex_parent_order_number VARCHAR(20);
ALTER TABLE lab.lab_orders ADD COLUMN IF NOT EXISTS reflex_rule_id UUID;

CREATE INDEX IF NOT EXISTS idx_lab_order_reflex_parent ON lab.lab_orders (reflex_parent_order_id);

UPDATE lab.lab_orders c
   SET reflex_parent_order_id = p.id,
       reflex_parent_order_number = p.order_number
  FROM lab.lab_orders p
 WHERE c.reflex_parent_order_id IS NULL
   AND c.clinical_indication ~ '^Reflex from order: [0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
   AND p.id = CAST(substring(c.clinical_indication FROM 20) AS UUID);

UPDATE lab.lab_orders c
   SET reflex_rule_id = r.id
  FROM lab.lab_orders p, lab.reflex_rules r
 WHERE c.reflex_parent_order_id = p.id
   AND c.reflex_rule_id IS NULL
   AND r.trigger_test_id = p.lab_test_definition_id
   AND r.reflex_test_id = c.lab_test_definition_id
   AND (SELECT count(*) FROM lab.reflex_rules r2
         WHERE r2.trigger_test_id = p.lab_test_definition_id
           AND r2.reflex_test_id = c.lab_test_definition_id) = 1;

UPDATE lab.lab_orders c
   SET clinical_indication = p.clinical_indication,
       medical_necessity_note = CASE
           WHEN c.medical_necessity_note LIKE 'Auto-generated reflex order triggered by result %'
               THEN p.medical_necessity_note
           ELSE c.medical_necessity_note
       END
  FROM lab.lab_orders p
 WHERE c.reflex_parent_order_id = p.id
   AND c.clinical_indication LIKE 'Reflex from order: %';
