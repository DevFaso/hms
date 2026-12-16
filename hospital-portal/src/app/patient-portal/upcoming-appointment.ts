import type { PortalAppointment } from '../services/patient-portal.service';
import { displayTimeZone } from '../shared/hospital-clock';
import { hospitalDateTimeInput } from '../shared/hospital-wall-time';

/** The server uses the hospital clock; the fallback supports an older server. */
export function isUpcomingAppointment(appointment: PortalAppointment, now = new Date()): boolean {
  // An affirmative server snapshot expires at hospital midnight. A refusal stays authoritative.
  if (appointment.upcoming === false) return false;
  if (appointment.upcoming === true)
    return (
      !!appointment.date &&
      appointment.date >= hospitalDateTimeInput(now, displayTimeZone()).slice(0, 10)
    );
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
