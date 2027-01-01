import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';

import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';
import cases from './treatment-duration.cases.json';
import {
  TreatmentDurationPipe,
  composeTreatmentDuration,
  formatTreatmentDuration,
  courseDays,
  isUnitlessDuration,
  parseTreatmentDuration,
} from './treatment-duration';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/** QA R108-03: « Durée du traitement : 3 » - a duration is shown with its unit, in the reader's language. */
describe('treatment duration', () => {
  let translate: TranslateService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.setTranslation('en', en);
    translate.setTranslation('es', es);
  });

  const shown = (lang: string, text: string | null | undefined) => {
    translate.use(lang);
    return formatTreatmentDuration(text, translate);
  };

  it('reads a count and its unit in any of the three languages', () => {
    expect(parseTreatmentDuration('5 jours')).toEqual({ kind: 'count', count: 5, unit: 'DAY' });
    expect(parseTreatmentDuration('2 Weeks')).toEqual({ kind: 'count', count: 2, unit: 'WEEK' });
    expect(parseTreatmentDuration('1 mes')).toEqual({ kind: 'count', count: 1, unit: 'MONTH' });
    expect(parseTreatmentDuration('10 j.')).toEqual({ kind: 'count', count: 10, unit: 'DAY' });
    expect(parseTreatmentDuration('3 días')).toEqual({ kind: 'count', count: 3, unit: 'DAY' });
    expect(parseTreatmentDuration('48h')).toEqual({ kind: 'count', count: 48, unit: 'HOUR' });
    expect(parseTreatmentDuration('3')).toEqual({ kind: 'bare', count: '3' });
    expect(parseTreatmentDuration('en continu')).toEqual({ kind: 'text', text: 'en continu' });
    expect(parseTreatmentDuration('  ')).toBeNull();
  });

  it('shows the unit in FR, EN and ES, singular and plural', () => {
    expect(shown('fr', '3 days')).toBe('3 jours');
    expect(shown('fr', '1 day')).toBe('1 jour');
    expect(shown('fr', '2 weeks')).toBe('2 semaines');
    expect(shown('fr', '1 month')).toBe('1 mois');
    expect(shown('en', '3 jours')).toBe('3 days');
    expect(shown('en', '1 semaine')).toBe('1 week');
    expect(shown('es', '3 jours')).toBe('3 días');
    expect(shown('es', '1 mois')).toBe('1 mes');
    expect(shown('es', '6 meses')).toBe('6 meses');
  });

  it('never shows a bare count alone, and never guesses its unit', () => {
    expect(shown('fr', '3')).toBe('3 (unité non précisée)');
    expect(shown('en', '3')).toBe('3 (unit not specified)');
    expect(shown('es', '3')).toBe('3 (unidad no especificada)');
    expect(isUnitlessDuration('3')).toBeTrue();
    // Review of #1711: a decimal count of any length, with or without its leading zero, is a bare count too.
    for (const bare of ['.5', ',5', '1.0000', '2,5', '1234567']) {
      expect(isUnitlessDuration(bare)).withContext(bare).toBeTrue();
    }
    expect(isUnitlessDuration('.')).toBeFalse();
    expect(isUnitlessDuration('3 jours')).toBeFalse();
    expect(isUnitlessDuration('en continu')).toBeFalse();
  });

  it("shows the prescriber's own wording as written, and nothing for none", () => {
    expect(shown('en', "jusqu'à nouvel ordre")).toBe("jusqu'à nouvel ordre");
    expect(shown('fr', null)).toBe('');
  });

  it('stores what the server readings take: English words, singular for one', () => {
    expect(composeTreatmentDuration(3, 'DAY')).toBe('3 days');
    expect(composeTreatmentDuration(1, 'DAY')).toBe('1 day');
    expect(composeTreatmentDuration(2, 'WEEK')).toBe('2 weeks');
    expect(composeTreatmentDuration(1, 'MONTH')).toBe('1 month');
  });

  it('the pipe renders in the template', () => {
    @Component({
      standalone: true,
      imports: [TreatmentDurationPipe],
      template: `<span>{{ value() | treatmentDuration }}</span>`,
    })
    class HostComponent {
      readonly value = signal('3 days');
    }
    translate.use('fr');
    const fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent?.trim()).toBe('3 jours');
    fixture.componentInstance.value.set('3');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent?.trim()).toBe(
      '3 (unité non précisée)',
    );
  });

  // The same cases as the server's TreatmentDurationsTest: the chart and the server end a course on the same day.
  it('reads a long run of articles after "after" at once (no exponential backtracking)', () => {
    const started = performance.now();
    expect(courseDays('pendant 5 jours après ' + 'de las '.repeat(5000) + 'x')).toBeNull();
    expect(performance.now() - started).toBeLessThan(1000);
  });

  // One case table for the portal and the server (TreatmentDurationsTest reads the same file): an end date only for
  // a text of the allowlisted shape, none for anything else (review of #1711).
  it('reads a course length as the server does', () => {
    for (const [text, days] of cases.lasts as [string, number][]) {
      expect(courseDays(text)).withContext(text).toBe(days);
    }
    for (const none of cases.none) expect(courseDays(none)).withContext(none).toBeNull();
    // A pasted non-breaking or narrow space reads as a space, as on the server.
    expect(courseDays('5\u00a0jours')).toBe(5);
    expect(courseDays('2\u202fsemaines')).toBe(14);
    expect(courseDays('5\u200bjours')).toBe(5);
    expect(isUnitlessDuration('\u00a03\u00a0')).toBeTrue();
  });
});
