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
  it("keeps a server-confirmed booking at another hospital's zone upcoming (Rex on #1686)", () => {
    const original = displayTimeZone();
    try {
      // 00:15 UTC on Dec 17: already Dec 17 in Ouagadougou, still 19:15 on Dec 16 in New York.
      displayTimeZone.set('Africa/Ouagadougou');
      const now = new Date('2026-12-17T00:15:00Z');
      const newYorkEvening = {
        date: '2026-12-16',
        rawStartTime: '20:00',
        status: 'SCHEDULED',
        upcoming: true,
      } as PortalAppointment;
      expect(isUpcomingAppointment(newYorkEvening, now)).toBeTrue();
    } finally {
      displayTimeZone.set(original);
    }
  });
  it('compares the hospital clock even when the reader is in another zone', () => {
    const original = displayTimeZone();
    try {
      // Pick a hospital on the opposite calendar day from the test device.
      const now = new Date('2026-12-15T00:05:00Z');
      const west = now.getDate() === 15;
      displayTimeZone.set(west ? 'America/New_York' : 'Africa/Ouagadougou');
      const appointment = {
        date: west ? '2026-12-14' : '2026-12-15',
        rawStartTime: west ? '19:06' : '00:06',
        status: 'SCHEDULED',
      } as PortalAppointment;
      expect(isUpcomingAppointment(appointment, now)).toBeTrue();
      expect(isUpcomingAppointment(appointment, new Date('2026-12-15T00:06:00Z'))).toBeFalse();
    } finally {
      displayTimeZone.set(original);
    }
  });
});
