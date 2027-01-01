import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import { PreviousReactionsComponent } from './previous-reactions.component';
import { PreviousReaction } from '../../services/transfusion.service';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('PreviousReactionsComponent (QA R117-I-02)', () => {
  function render(reactions: PreviousReaction[] | null): HTMLElement {
    TestBed.configureTestingModule({
      imports: [PreviousReactionsComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr as never);
    translate.use('fr');
    const fixture = TestBed.createComponent(PreviousReactionsComponent);
    fixture.componentRef.setInput('reactions', reactions);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('says nothing when none is on record', () => {
    expect(render([]).querySelector('[role="alert"]')).toBeNull();
  });

  it("names each reaction in the reader's language, and the other hospital that recorded it", () => {
    const host = render([
      { type: 'ANAPHYLACTIC', severity: 'SEVERE', onsetAt: '2026-11-02T10:00:00' },
      {
        type: 'ALLERGIC',
        severity: 'MILD',
        onsetAt: '2026-10-01T10:00:00',
        hospitalName: 'Clinique B',
      },
    ]);
    const rows = Array.from(host.querySelectorAll('li')).map((li) => li.textContent?.trim() ?? '');
    expect(host.querySelector('strong')?.textContent).toBe(fr.TRANSFUSION.PREVIOUS_REACTIONS);
    expect(rows[0]).toContain(fr.TRANSFUSION.REACTION_ANAPHYLACTIC);
    expect(rows[0]).toContain(fr.TRANSFUSION.SEVERITY_SEVERE);
    expect(rows[0]).not.toContain('Clinique B');
    expect(rows[1]).toContain('Clinique B');
    expect(rows.join(' ')).not.toMatch(/ANAPHYLACTIC|SEVERE|MILD|\{\{/);
  });
});
