import { alertChips, alertsToRead, alertSeverityClass } from './alert-display';

describe('maternity alert display (QA R105-05)', () => {
  const alerts = [
    { type: 'LABOR_PROGRESS', severity: 'CAUTION', message: 'ligne d’alerte franchie' },
    { type: 'FETAL_HEART_RATE', severity: 'CAUTION', message: 'BCF 165 bpm' },
    { type: 'LABOR_PROGRESS', severity: 'URGENT', message: 'ligne d’action franchie' },
    { type: 'GENERAL', severity: 'INFO', message: '  ' },
  ];

  it('makes one chip per kind of alert, at its most severe level, most severe first', () => {
    expect(alertChips(alerts)).toEqual([
      { type: 'LABOR_PROGRESS', severity: 'URGENT' },
      { type: 'FETAL_HEART_RATE', severity: 'CAUTION' },
      { type: 'GENERAL', severity: 'INFO' },
    ]);
  });

  it('reads every sentence, most severe first, in the server’s order within a level', () => {
    expect(alertsToRead(alerts).map((a) => a.message)).toEqual([
      'ligne d’action franchie',
      'ligne d’alerte franchie',
      'BCF 165 bpm',
    ]);
  });

  it('takes no alerts as none', () => {
    expect(alertChips(null)).toEqual([]);
    expect(alertsToRead(undefined)).toEqual([]);
  });

  it('colours urgent red and caution amber', () => {
    expect(alertSeverityClass('URGENT')).toContain('risk-high');
    expect(alertSeverityClass('CAUTION')).toContain('risk-moderate');
    expect(alertSeverityClass('INFO')).toContain('risk-low');
  });
});
