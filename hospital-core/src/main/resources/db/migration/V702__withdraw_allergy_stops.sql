-- Preserve the original review and withdrawal history. A historical STOP may already have fills.
UPDATE clinical.prescriptions
   SET status = 'DISCONTINUED'
 WHERE allergy_review_decision = 'STOP'
   AND status NOT IN ('DRAFT', 'PENDING_SIGNATURE', 'CANCELLED', 'DISCONTINUED');
