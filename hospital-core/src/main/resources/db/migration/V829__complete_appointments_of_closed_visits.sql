-- V829: QA r127 A-18. A visit closed with its stay (or when the stay began) left its appointment
-- CHECKED_IN: the patient's portal showed a past appointment as « Arrivé(e) » although the visit was over.
-- The application now completes the appointment with the visit (EncounterAutoCompletionService). This
-- completes the ones already left behind: an appointment the patient had arrived for (CHECKED_IN or
-- IN_PROGRESS) whose visit is COMPLETED.
--
-- Nothing else is touched: an appointment whose visit was cancelled, or that has another visit still
-- open, keeps its status. Idempotent: a second run finds none.

UPDATE clinical.appointments appointment
   SET status = 'COMPLETED',
       updated_at = now()
 WHERE appointment.status IN ('CHECKED_IN', 'IN_PROGRESS')
   AND EXISTS (
       SELECT 1
         FROM clinical.encounters visit
        WHERE visit.appointment_id = appointment.id
          AND visit.status = 'COMPLETED')
   AND NOT EXISTS (
       SELECT 1
         FROM clinical.encounters visit
        WHERE visit.appointment_id = appointment.id
          AND visit.status NOT IN ('COMPLETED', 'CANCELLED', 'LEFT_WITHOUT_BEING_SEEN'));
