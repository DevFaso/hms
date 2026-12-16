import type { PortalAppointment } from '../services/patient-portal.service';
import { displayTimeZone } from '../shared/hospital-clock';
import { hospitalDateTimeInput } from '../shared/hospital-wall-time';

/**
 * The server judges each booking on its own hospital's clock, and its flag stands: the portal's
 * display zone is one hospital's, and a patient may hold bookings at hospitals in other zones (Rex on
 * #1686: judged in the display zone, an evening booking in New York fell under « Passés » at Ouagadougou
 * midnight). A flag goes stale when the day turns: the screens that list bookings fetch them again
 * then (`HospitalDayService`). The clock fallback supports an older server that sends no flag.
 */
export function isUpcomingAppointment(appointment: PortalAppointment, now = new Date()): boolean {
  if (appointment.upcoming !== undefined && appointment.upcoming !== null)
    return appointment.upcoming;
  if (!['SCHEDULED', 'CONFIRMED', 'PENDING', 'RESCHEDULED'].includes(appointment.status))
    return false;
  if (!appointment.date || !appointment.rawStartTime) return false;
  const dateTime = hospitalDateTimeInput(now, displayTimeZone());
  const [today, time] = dateTime.split('T');
  return (
    appointment.date > today ||
    (appointment.date === today && appointment.rawStartTime.slice(0, 5) > time)
  );
}
