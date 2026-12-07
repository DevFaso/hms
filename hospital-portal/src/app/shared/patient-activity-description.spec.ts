import { isPatientImagingSelfRead, patientActivityGroups } from './patient-activity-description';
describe('patient activity projection boundary', () => {
  const self =
    'Imaging reports of patient 00000000-0000-0000-0000-000000000001 read on the patient portal (0 studies)';
  it('accepts only the whole known self-read shape', () => {
    expect(isPatientImagingSelfRead(self)).toBeTrue();
    for (const value of [
      self + ' extra',
      'Note: ' + self,
      self.replace('portal (', 'portal by a proxy ('),
      'Patient note with 00000000-0000-0000-0000-000000000001',
      null,
    ])
      expect(isPatientImagingSelfRead(value)).toBeFalse();
  });
  it('groups only consecutive self reads with equal metadata and retains every original row', () => {
    const first = {
      eventType: 'DATA_ACCESS',
      entityType: 'IMAGING_REPORT',
      eventDescription: self,
      status: 'SUCCESS',
      eventTimestamp: '2026-12-06T08:00:00Z',
    };
    const second = { ...first, eventTimestamp: '2026-12-06T09:00:00Z' };
    const unknown = { ...first, eventDescription: 'Unknown free text' };
    const rows = [first, second, unknown, first, { ...second, status: 'FAILURE' }];
    const groups = patientActivityGroups(rows, true);
    expect(groups.length).toBe(4);
    expect(groups[0].repeats).toEqual([second]);
    expect(groups.flatMap((group) => [group.event, ...group.repeats])).toEqual(rows);
    expect(patientActivityGroups(rows, false).length).toBe(rows.length);
  });
});
