-- V829: QA r127 A-18. A visit closed with its stay (or when the stay began) left its appointment
-- CHECKED_IN: the patient's portal showed a past appointment as « Arrivé(e) » although the visit was over.
-- The application now completes the appointment with the visit (EncounterAutoCompletionService). This
-- completes the ones already left behind: an appointment the patient had arrived for (CHECKED_IN or
-- IN_PROGRESS) whose visit is COMPLETED.
--
-- The recall such an appointment answered (SCHEDULED, linked to it) is closed with it, as the application
-- does (PatientRecallService.completeRecallsOf): left SCHEDULED it stayed on the recall worklist for a
-- visit that took place. No user closed it, so closed_by_user_id stays empty.
--
-- Nothing else is touched: an appointment whose visit was cancelled, or that has another visit still
-- open, keeps its status, and its recall with it. Idempotent: a second run finds none.
-- One statement (a data-modifying WITH), so the recalls closed are exactly those of the appointments
-- completed here.

WITH completed AS (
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
              AND visit.status NOT IN ('COMPLETED', 'CANCELLED', 'LEFT_WITHOUT_BEING_SEEN'))
    RETURNING appointment.id
)
UPDATE scheduling.patient_recalls recall
   SET status = 'CLOSED',
       closed_at = now(),
       updated_at = now()
 WHERE recall.status = 'SCHEDULED'
   AND recall.linked_appointment_id IN (SELECT id FROM completed);
