import { isUpcomingAppointment } from './upcoming-appointment';
import type { PortalAppointment } from '../services/patient-portal.service';

describe('patient upcoming appointments', () => {
  it('uses the server classification and excludes arrived and elapsed bookings', () => {
    const now = new Date(2026, 11, 15, 10, 0);
    const appointment = {
      date: '2026-12-15',
      rawStartTime: '11:00',
      status: 'SCHEDULED',
    } as PortalAppointment;
    expect(isUpcomingAppointment(appointment, now)).toBeTrue();
    expect(isUpcomingAppointment({ ...appointment, upcoming: false }, now)).toBeFalse();
    expect(isUpcomingAppointment({ ...appointment, status: 'ARRIVED' }, now)).toBeFalse();
    expect(isUpcomingAppointment({ ...appointment, status: 'NO_SHOW' }, now)).toBeFalse();
    expect(isUpcomingAppointment({ ...appointment, rawStartTime: '09:00' }, now)).toBeFalse();
  });
});
