-- V828: QA r127 A-03. A nurse's discharge request used to outlive the stay it asked to end: a direct
-- discharge, an ADT discharge, a cancellation or a death closed the stay and left the request PENDING,
-- with an approval that can only be refused, and it kept a new request from being made on the next stay.
-- The application now closes such a request when the stay closes (DischargeRequestsAtStayEnd). This closes
-- the ones already left behind, by the same rule: no stay recorded before the request is still open.
--
-- Kept as history: CANCELLED with a stated reason, never deleted. A request that still has an open stay
-- recorded before it is untouched. Idempotent: a second run finds nothing PENDING to close.
--
-- The registration forgets who marked the patient ready and the note, as the application does: they
-- belonged to the closed request and would show on the next stay as its own. They stay when another
-- request on the same registration still waits (one this migration does not close). The stay status is
-- not touched. One statement (a data-modifying WITH): the second part reads the requests as they were
-- before the first, so it states again which ones stay pending.

WITH closed AS (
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
              AND stay.created_at <= request.requested_at)
    RETURNING request.registration_id
)
UPDATE clinical.patient_hospital_registrations registration
   SET ready_by_staff_id = NULL,
       ready_for_discharge_note = NULL,
       updated_at = now()
 WHERE registration.id IN (SELECT registration_id FROM closed)
   AND (registration.ready_by_staff_id IS NOT NULL OR registration.ready_for_discharge_note IS NOT NULL)
   AND NOT EXISTS (
       SELECT 1
         FROM clinical.discharge_approvals waiting
        WHERE waiting.registration_id = registration.id
          AND waiting.status = 'PENDING'
          AND EXISTS (
              SELECT 1
                FROM public.admissions stay
               WHERE stay.patient_id = waiting.patient_id
                 AND stay.hospital_id = waiting.hospital_id
                 AND stay.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
                 AND stay.created_at <= waiting.requested_at));
