-- Preserve the original review and withdrawal history. A historical STOP may already have fills.
UPDATE clinical.prescriptions
   SET status = 'DISCONTINUED'
 WHERE allergy_review_decision = 'STOP'
   AND status NOT IN ('DRAFT', 'PENDING_SIGNATURE', 'CANCELLED', 'DISCONTINUED');

-- Match DischargeTakeHomeMedicines.unlist. A signed summary is a historical document.
DELETE FROM clinical.discharge_medication_reconciliations line
 USING clinical.discharge_summaries summary, clinical.prescriptions rx
 WHERE summary.id = line.discharge_summary_id AND NOT summary.is_finalized
   AND summary.finalized_at IS NULL AND line.prescription_id = rx.id
   AND rx.allergy_review_decision = 'STOP'
   AND line.reconciliation_action IS DISTINCT FROM 'DISCONTINUED';

-- Claim only still-prepared fills. Completed sales and past returns are never reversed.
-- CANCELLED also makes the scheduler and the atomic ready-reminder claim ineligible.
CREATE TEMP TABLE stopped_preparations ON COMMIT DROP AS
WITH cancelled AS (
    UPDATE clinical.dispenses d
       SET status = 'CANCELLED', cancel_reason = 'PRESCRIPTION_WITHDRAWN', updated_at = CURRENT_TIMESTAMP
      FROM clinical.prescriptions rx
     WHERE d.prescription_id = rx.id AND rx.allergy_review_decision = 'STOP' AND d.status = 'PENDING'
 RETURNING d.id, d.prescription_id, d.stock_lot_id, d.quantity_dispensed,
           rx.allergy_reviewed_by, d.dispensed_by, d.prepared_by, d.pharmacy_id
), migration_actor AS (
    -- The immutable stock ledger requires a valid user FK. Never reuse a clinical identity.
    -- Only create a non-login tombstone if this migration actually has work to attribute.
    INSERT INTO security.users
        (id, username, first_name, password_hash, is_active, is_deleted, created_at, updated_at)
    SELECT gen_random_uuid(), 'migration-v702-' || replace(gen_random_uuid()::text, '-', ''),
           'Migration V702', '!', false, true, now(), now()
     WHERE EXISTS (SELECT FROM cancelled)
    RETURNING id
)
SELECT c.*, m.id AS actor,
       jsonb_build_object('migrationActorId', m.id, 'prescriptionId', c.prescription_id,
           'originalActors', jsonb_build_object('reviewedBy', c.allergy_reviewed_by,
               'dispensedBy', c.dispensed_by, 'preparedBy', c.prepared_by)) AS provenance
  FROM cancelled c CROSS JOIN migration_actor m;

-- Same refusal as PharmacyPaymentVoider. Abort the transaction rather than double-refund.
DO $$
BEGIN
    IF EXISTS (SELECT FROM clinical.pharmacy_refunds r JOIN stopped_preparations p ON r.dispense_id = p.id
               WHERE r.status IN ('REQUESTED', 'APPROVED', 'PAID')) THEN
        RAISE EXCEPTION 'pharmacy.dispense.cancelHasRefund';
    END IF;
END;
$$;

-- PreparedFillVoider returns an intact preparation that never left the pharmacy to saleable stock.
INSERT INTO clinical.stock_transactions
    (id, inventory_item_id, stock_lot_id, transaction_type, quantity, unit_snapshot,
     reason, reference_id, performed_by, created_at, updated_at)
SELECT gen_random_uuid(), i.id, l.id, 'RETURN', p.quantity_dispensed, i.unit,
       'Prepared fill cancelled after allergy review (V702)', p.id, p.actor, now(), now()
  FROM stopped_preparations p JOIN clinical.stock_lots l ON l.id = p.stock_lot_id
  JOIN clinical.inventory_items i ON i.id = l.inventory_item_id;

UPDATE clinical.stock_lots l
   SET remaining_quantity = l.remaining_quantity + totals.qty, updated_at = now()
  FROM (SELECT stock_lot_id, sum(quantity_dispensed) AS qty FROM stopped_preparations
        GROUP BY stock_lot_id) totals WHERE totals.stock_lot_id = l.id;

UPDATE clinical.inventory_items i
   SET quantity_on_hand = i.quantity_on_hand + totals.qty, updated_at = now()
  FROM (SELECT l.inventory_item_id, sum(p.quantity_dispensed) AS qty FROM stopped_preparations p
        JOIN clinical.stock_lots l ON l.id = p.stock_lot_id GROUP BY l.inventory_item_id) totals
 WHERE i.id = totals.inventory_item_id;

-- Only changes claimed by this transaction emit events. Existing voids have their own history.
WITH reversed AS (
    UPDATE billing.pharmacy_payments payment
       SET status = 'VOIDED', voided_at = now(), updated_at = now(), voided_by = p.actor,
           void_reason = 'Prepared fill cancelled: PRESCRIPTION_WITHDRAWN (V702)'
      FROM stopped_preparations p WHERE payment.dispense_id = p.id AND payment.status = 'POSTED'
    RETURNING payment.id, payment.hospital_id, payment.received_by, p.id AS dispense_id, p.provenance
), events AS (
    SELECT 'PAYMENT_REVERSED' AS action, 'PHARMACY_PAYMENT' AS target, r.id, r.hospital_id,
           'Pharmacy payment reversed after withdrawal of a prepared fill' AS description,
           r.provenance || jsonb_build_object('dispenseId', r.dispense_id, 'originalReceivedBy', r.received_by) AS details
      FROM reversed r
    UNION ALL
    SELECT 'DISPENSE_READY_CANCELLED', 'DISPENSE', p.id, pharmacy.hospital_id,
           'Prepared fill cancelled after prescription withdrawal',
           p.provenance || jsonb_build_object('reason', 'PRESCRIPTION_WITHDRAWN', 'stock', 'INTACT')
      FROM stopped_preparations p JOIN clinical.pharmacies pharmacy ON pharmacy.id = p.pharmacy_id
)
INSERT INTO support.audit_event_logs (
    id, created_at, updated_at, event_timestamp, user_id, actor_type, actor_label, user_name,
    event_type, status, event_description, details, target_entity_type, target_resource_id, hospital_id, hospital_name)
SELECT gen_random_uuid(), now(), now(), now(), NULL, 'SYSTEM', 'Migration V702', 'Migration V702',
       e.action, 'SUCCESS', e.description, e.details::text, e.target, e.id::text, e.hospital_id, h.name
  FROM events e LEFT JOIN hospital.hospitals h ON h.id = e.hospital_id;

UPDATE clinical.dispense_billing_deferrals cover
   SET status = 'CANCELLED', cancelled_at = now(), updated_at = now(), cancelled_by = p.actor,
       cancel_reason = 'Prepared fill cancelled after allergy review (V702)'
  FROM stopped_preparations p JOIN clinical.pharmacies pharmacy ON pharmacy.id = p.pharmacy_id
 WHERE cover.prescription_id = p.prescription_id AND cover.hospital_id = pharmacy.hospital_id
   AND cover.kind = 'THIRD_PARTY_COVER' AND cover.status IN ('REQUESTED', 'APPROVED');

DROP TABLE pg_temp.stopped_preparations;
