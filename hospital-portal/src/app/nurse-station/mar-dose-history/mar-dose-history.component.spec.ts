import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';

import { MarDoseHistoryComponent } from './mar-dose-history.component';

describe('MAR dose history: a dose given at another strength than the order states', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MarDoseHistoryComponent, TranslateModule.forRoot()],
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
});
