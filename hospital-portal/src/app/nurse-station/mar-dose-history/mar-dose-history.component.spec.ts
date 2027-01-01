import { TestBed } from '@angular/core/testing';

import { MarDoseHistoryComponent } from './mar-dose-history.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MAR dose history: a dose given at another strength than the order states', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MarDoseHistoryComponent, TranslateTestingModule.forRoot()],
    });
  });

  it('shows the next nurse the line the acknowledgement left, on that dose only', () => {
    const fixture = TestBed.createComponent(MarDoseHistoryComponent);
    fixture.componentRef.setInput('expanded', true);
    fixture.componentRef.setInput('doses', [
      {
        id: 'd2',
        status: 'GIVEN',
        strengthConflictNote:
          'Écart de dosage (nom : 1000 mg ; article du catalogue : 500 mg). Dosage administré : 500 mg. Motif : rupture',
      },
      { id: 'd1', status: 'GIVEN' },
    ]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    const note = host.querySelector('[data-testid="mar-dose-strength-d2"]');
    expect(note?.textContent).toContain('MAR_HISTORY.STRENGTH_CONFLICT');
    expect(note?.textContent).toContain('Dosage administré : 500 mg');
    expect(host.querySelector('[data-testid="mar-dose-strength-d1"]')).toBeNull();
  });

  it('always shows what the nurse wrote on a dose given, marker or not, and never twice', () => {
    const fixture = TestBed.createComponent(MarDoseHistoryComponent);
    fixture.componentRef.setInput('expanded', true);
    fixture.componentRef.setInput('doses', [
      {
        id: 'd3',
        status: 'GIVEN',
        strengthConflictNote: 'Écart de dosage. Dosage administré : 500 mg. Motif : rupture',
        note: 'Donné avec de l’eau',
      },
      // The audit row of this dose is missing: no marker, and the whole note is still read.
      {
        id: 'd2',
        status: 'GIVEN',
        note: 'Écart de dosage. Dosage administré : 500 mg. Motif : rupture\nDonné avec de l’eau',
      },
      { id: 'd1', status: 'GIVEN' },
    ]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    const marked = host.querySelector('[data-testid="mar-dose-note-d3"]');
    expect(marked?.textContent).toContain('MAR_HISTORY.NOTE');
    expect(marked?.textContent).toContain('Donné avec de l’eau');
    expect(marked?.textContent).not.toContain('Dosage administré');
    const unmarked = host.querySelector('[data-testid="mar-dose-note-d2"]');
    expect(unmarked?.textContent).toContain('Dosage administré : 500 mg');
    expect(unmarked?.textContent).toContain('Donné avec de l’eau');
    expect(host.querySelector('[data-testid="mar-dose-strength-d2"]')).toBeNull();
    expect(host.querySelector('[data-testid="mar-dose-note-d1"]')).toBeNull();
  });
});
