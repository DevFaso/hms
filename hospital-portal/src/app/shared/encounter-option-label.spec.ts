import { encounterOptionLabel, takeRequestedEncounter } from './encounter-option-label';

describe('encounterOptionLabel (QA D1309)', () => {
  it('tells four same-day visits apart by their time', () => {
    // r96 (PR1/T3): the stored UTC time is shown on the hospital's clock (UTC+0 by default).
    const at = (h: number) => `2026-11-02T${String(h).padStart(2, '0')}:15:00`;
    const labels = [8, 10, 13, 16].map((h) =>
      encounterOptionLabel({ encounterDate: at(h), departmentName: 'Médecine générale' }, 'fr-FR'),
    );
    expect(new Set(labels).size).toBe(4);
    expect(labels[0]).toBe('02/11/2026 · 08:15 · Médecine générale');
  });

  it('leaves out what the visit does not have', () => {
    expect(encounterOptionLabel({ departmentName: 'Pédiatrie' }, 'fr-FR')).toBe('Pédiatrie');
    expect(encounterOptionLabel({ encounterDate: 'not a date' }, 'fr-FR')).toBe('');
  });
  it('distinguishes simultaneous visits by their assigned clinician (D3355)', () => {
    const visit = { encounterDate: '2026-11-22T10:00:00', departmentName: 'General' };
    const first = encounterOptionLabel({ ...visit, staffName: 'cdx-Clinician One' }, 'en-GB');
    const second = encounterOptionLabel({ ...visit, staffName: 'cdx-Clinician Two' }, 'en-GB');
    expect(first).toContain('General');
    expect(first).toContain('cdx-Clinician One');
    expect(second).toContain('cdx-Clinician Two');
    expect(first).not.toBe(second);
  });
});

describe('takeRequestedEncounter (QA r97 R97-05)', () => {
  const open = [{ id: 'e1' }, { id: 'e2' }];

  it('chooses the visit the link names when the patient has it open', () => {
    expect(takeRequestedEncounter('e2', open)).toBe('e2');
  });

  it('chooses nothing for a visit that is closed or another patient’s', () => {
    expect(takeRequestedEncounter('e9', open)).toBeUndefined();
  });

  it('chooses nothing when no visit was asked for', () => {
    expect(takeRequestedEncounter(null, open)).toBeUndefined();
    expect(takeRequestedEncounter('', open)).toBeUndefined();
  });
});
