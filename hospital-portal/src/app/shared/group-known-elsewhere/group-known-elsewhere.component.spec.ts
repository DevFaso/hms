import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import { GroupKnownElsewhereComponent } from './group-known-elsewhere.component';
import { GroupKnownElsewhere } from '../../services/transfusion.service';
import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('GroupKnownElsewhereComponent (QA r125 I-01)', () => {
  const oNegative: GroupKnownElsewhere = {
    group: 'O-',
    rhdNegative: true,
    typedAt: '2026-12-27T18:05:00',
    hospitalName: 'Clinique A',
  };

  function render(
    known: GroupKnownElsewhere | null,
    unitRh: string | null = null,
    language: 'fr' | 'en' | 'es' = 'fr',
  ): HTMLElement {
    TestBed.configureTestingModule({
      imports: [GroupKnownElsewhereComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(language, { fr, en, es }[language] as never);
    translate.use(language);
    const fixture = TestBed.createComponent(GroupKnownElsewhereComponent);
    fixture.componentRef.setInput('known', known);
    fixture.componentRef.setInput('unitRh', unitRh);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const text = (host: HTMLElement, id: string) =>
    host.querySelector(`[data-testid="${id}"]`)?.textContent?.replace(/\s+/g, ' ').trim() ?? null;

  it('says nothing when no other hospital typed the patient, or nothing is shared', () => {
    expect(render(null).querySelector('[role="alert"]')).toBeNull();
  });

  it('names the group, the hospital that typed it and the date, and says it is not typed here', () => {
    const host = render(oNegative);
    expect(host.querySelector('strong')?.textContent).toBe(fr.BLOOD_GROUP.KNOWN_ELSEWHERE_TITLE);
    const line = text(host, 'group-known-elsewhere-group') ?? '';
    expect(line).toContain('O-');
    expect(line).toContain('Clinique A');
    expect(line).toMatch(/27/);
    expect(line).not.toContain('{{');
  });

  it('warns of a known RhD negative, and names an RhD positive bag only when one is in hand', () => {
    const noBag = render(oNegative);
    expect(text(noBag, 'group-known-elsewhere-rhd-negative')).toBe(
      fr.BLOOD_GROUP.KNOWN_ELSEWHERE_RHD_NEGATIVE,
    );
    expect(text(noBag, 'group-known-elsewhere-unit-positive')).toBeNull();

    TestBed.resetTestingModule();
    expect(text(render(oNegative, 'NEGATIVE'), 'group-known-elsewhere-unit-positive')).toBeNull();

    TestBed.resetTestingModule();
    expect(text(render(oNegative, 'POSITIVE'), 'group-known-elsewhere-unit-positive')).toBe(
      fr.BLOOD_GROUP.KNOWN_ELSEWHERE_UNIT_RHD_POSITIVE,
    );
  });

  it('adds no RhD warning for a group typed RhD positive elsewhere, whatever the bag', () => {
    const host = render({ ...oNegative, group: 'O+', rhdNegative: false }, 'POSITIVE');
    expect(text(host, 'group-known-elsewhere-group')).toContain('O+');
    expect(text(host, 'group-known-elsewhere-rhd-negative')).toBeNull();
  });

  it('drops the date when the other hospital recorded none', () => {
    const line = text(render({ ...oNegative, typedAt: null }), 'group-known-elsewhere-group');
    expect(line).toContain('Clinique A');
    expect(line).not.toContain('{{');
  });

  for (const language of ['en', 'es'] as const) {
    it(`reads in ${language} with nothing left untranslated`, () => {
      const host = render(oNegative, 'POSITIVE', language);
      const all = host.textContent ?? '';
      expect(all).toContain('O-');
      expect(all).not.toMatch(/BLOOD_GROUP\.|\{\{/);
    });
  }
});
