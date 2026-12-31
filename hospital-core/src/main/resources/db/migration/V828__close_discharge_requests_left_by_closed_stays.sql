-- V828: QA r127 A-03. A nurse's discharge request used to outlive the stay it asked to end: a direct
-- discharge, an ADT discharge, a cancellation or a death closed the stay and left the request PENDING,
-- with an approval that can only be refused, and it kept a new request from being made on the next stay.
-- The application now closes such a request when the stay closes (DischargeRequestsAtStayEnd). This closes
-- the ones already left behind, by the same rule: no stay recorded before the request is still open.
--
-- Kept as history: CANCELLED with a stated reason, never deleted. A request that still has an open stay
-- recorded before it is untouched. Idempotent: a second run finds nothing PENDING to close.

UPDATE clinical.discharge_approvals request
   SET status = 'CANCELLED',
       resolved_at = now(),
       rejection_reason = 'Clôturée automatiquement : le séjour que cette demande voulait clore a pris fin sans elle.',
       updated_at = now()
 WHERE request.status = 'PENDING'
   AND NOT EXISTS (
       SELECT 1
         FROM public.admissions stay
        WHERE stay.patient_id = request.patient_id
          AND stay.hospital_id = request.hospital_id
          AND stay.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
          AND stay.created_at <= request.requested_at);
