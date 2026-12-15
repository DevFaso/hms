import type { PortalAppointment } from '../services/patient-portal.service';
import { localDateString } from '../shared/date-utils';

/** The server uses the hospital clock; the fallback supports an older server. */
export function isUpcomingAppointment(appointment: PortalAppointment, now = new Date()): boolean {
  if (appointment.upcoming !== undefined && appointment.upcoming !== null)
    return appointment.upcoming;
  if (!['SCHEDULED', 'CONFIRMED', 'PENDING', 'RESCHEDULED'].includes(appointment.status))
    return false;
  if (!appointment.date || !appointment.rawStartTime) return false;
  return (
    `${appointment.date}T${appointment.rawStartTime}` >
    `${localDateString(now)}T${now.toTimeString().slice(0, 5)}`
  );
}
