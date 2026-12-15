import { displayTimeZone } from '../shared/hospital-clock';
import { isUpcomingAppointment } from './upcoming-appointment';
import type { PortalAppointment } from '../services/patient-portal.service';

describe('patient upcoming appointments', () => {
  it('uses the server classification and excludes arrived and elapsed bookings', () => {
    displayTimeZone.set('Africa/Ouagadougou');
    const now = new Date('2026-12-15T10:00:00Z');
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
  it('compares the hospital clock even when the reader is in another zone', () => {
    displayTimeZone.set('America/New_York');
    const appointment = {
      date: '2026-12-14',
      rawStartTime: '20:30',
      status: 'SCHEDULED',
    } as PortalAppointment;
    expect(isUpcomingAppointment(appointment, new Date('2026-12-15T01:00:00Z'))).toBeTrue();
    displayTimeZone.set('Africa/Ouagadougou');
  });
});
