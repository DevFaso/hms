import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';

import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';
import {
  TreatmentDurationPipe,
  composeTreatmentDuration,
  formatTreatmentDuration,
  courseDays,
  isUnitlessDuration,
  parseTreatmentDuration,
} from './treatment-duration';

/** QA R108-03: « Durée du traitement : 3 » - a duration is shown with its unit, in the reader's language. */
describe('treatment duration', () => {
  let translate: TranslateService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateModule.forRoot()] });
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

  it('reads a course length as the server does', () => {
    const lasts: [string, number][] = [
      ['7 days', 7],
      ['3 jours', 3],
      ['2 weeks', 14],
      ['2 semaines', 14],
      ['1 month', 30],
      ['1 mois', 30],
      ['3 meses', 90],
      ['1 year', 365],
      ['every 8 hours for 7 days', 7],
      ['2 fois par heure pendant 3 jours', 3],
      ['3 times an hour for 2 days', 2],
      ['quincenal durante 2 meses', 60],
      ['continue for 7 days', 7],
      ['every 48 hours for 7 days', 7],
      ['every other day for 10 days', 10],
      ['for 7 days every 8 hours', 7],
      ['for 10 days every other day', 10],
      ['for 7 days every morning', 7],
      ['pendant 7 jours chaque soir', 7],
      ['durante 5 días cada mañana', 5],
      ['for 7 days every day', 7],
      ['twice daily for 1 day', 1],
      ['for 7 days, stop thereafter', 7],
      ['for 5 days then stop', 5],
      ['for 7 days, stop sooner if rash develops', 7],
      ['pendant 10 jours, arrêter si éruption cutanée', 10],
      ['durante 5 días, suspender si hay fiebre', 5],
      ['daily for 7 days, stop if symptoms continue', 7],
      ['for 7 days (stop if rash develops)', 7],
      ['pendant 7 jours, arrêter si les symptômes persistent ou continuent', 7],
      ['pendant 10 jours puis arrêter', 10],
      ['durante 5 días y luego suspender', 5],
      ['durante 5 días y luego suspender el tratamiento', 5],
      ['deux fois par jour pendant 1 jour', 1],
      ['una vez por semana durante 1 semana', 7],
      ['pendant 5 jours toutes les 12 heures', 5],
      ['durante 10 días cada 6 horas', 10],
      ['1 tablet every other day for 2 weeks', 14],
      ['after meals for 7 days', 7],
      ['après les repas pendant 5 jours', 5],
      ['después de las comidas durante 10 días', 10],
      ['1 tablet after each meal for 3 days', 3],
      ['continuer pendant 10 jours', 10],
      ['continuar durante 2 semanas', 14],
      ['poursuivre pendant 5 jours', 5],
      ['toutes les 6 h pendant 5 jours', 5],
      ['cada 12 horas durante 2 semanas', 14],
      ['every 2 days for 10 days', 10],
      ['tous les jours pendant 10 jours', 10],
      ['every day for 7 days', 7],
      ['pendant 7 jours, chaque matin', 7],
      ['for 7 days, every evening', 7],
      ['2 jours par semaine pendant 3 mois', 90],
      ['3 days per week for 2 weeks', 14],
      ['3 fois par jour pendant 10 jours', 10],
    ];
    for (const [text, days] of lasts) expect(courseDays(text)).withContext(text).toBe(days);
    for (const none of [
      '12 hours',
      '3',
      'en continu',
      '0 days',
      ' ',
      '1.5 months',
      '2,5 semaines',
      'every 8 hours',
      '2 jours par semaine',
      '3 days per week',
      '10 jours puis arrêt',
      '5 jours puis réévaluer',
      'pendant 3 jours puis pendant 7 jours',
      'for 2 weeks then for 1 week',
      'pendant 3 jours puis 7 jours',
      'pendant 5 jours, 10 jours si besoin',
      'for 2 days per week over 6 weeks',
      'pendant 2 jours / semaine en continu',
      'pendant 5 jours, répéter toutes les 4 semaines',
      'pendant 5 jours tous les mois',
      'pendant 5 jours consécutifs par mois',
      'pendant 5 jours un mois sur deux',
      'pendant 5 jours, toutes les deux semaines',
      'pendant 5 jours, une fois par trimestre',
      'for 7 days once a quarter',
      'durante 5 días una vez al semestre',
      'pendant 5 jours chaque trimestre',
      'pendant 5 jours, tous les 2 trimestres',
      'for 5 days quarterly',
      'pendant 7 jours, prise trimestrielle',
      'durante 5 días, trimestral',
      'for 3 days fortnightly',
      'for 5 days, after that 1 tablet daily',
      'for 2 days every 72 hours',
      'pendant 2 jours toutes les 72 heures',
      'durante 3 días cada 96 horas',
      'pendant 5 jours, continuer à demi-dose au long cours',
      'for 7 days, then continue indefinitely',
      'for 5 days, ongoing maintenance at half dose',
      'durante 5 días y continuar de por vida',
      'pendant 10 jours puis poursuivre jusqu’à nouvel ordre',
      'pendant 5 jours, semestriel',
      'for 7 days every 2 quarters',
      'durante 5 días cada 2 quincenas',
      'pendant 5 jours, une fois par saison',
      'for 5 days every two weeks',
      'durante 5 días cada dos meses',
      'for 5 days, on alternate weeks',
      'for 5 days every other month',
      'for 7 days every other week',
      'for 5 days, every  other month',
      'for 3 days every 2 weeks',
      '3 days every week',
      'twice daily for 1 month then stop the morning dose',
      'twice daily for 1 month, stop the morning dose only',
      'pendant 2 semaines, arrêter le comprimé du matin',
      'pendant 10 jours puis arrêter la dose du soir',
      'daily for 7 days, stop if rash develops otherwise continue indefinitely',
      'pendant 7 jours, arrêter si éruption sinon poursuivre au long cours',
      'pendant 7 jours (arrêter si éruption) puis poursuivre à vie',
      'for 7 days (stop if rash) then continue for life',
      'twice daily for 1 month, once daily thereafter',
      'pendant 10 jours, une fois par jour par la suite',
      'durante 7 días, posteriormente una vez al día',
      'for 5 days and afterwards once a week',
      'pendant 5 jours, tous les 5 jours',
      'pendant 5 jours en alternance',
      'durante 5 días, un mes de cada dos',
      'for 7 consecutive days per month',
      'for 5 days once a month',
      'durante 5 días seguidos por mes',
      'pendant 5 jours / mois',
      'for 7 days every month',
      'pendant 3 jours chaque semaine',
      'durante 5 días cada mes',
      'for 5 days monthly',
      'pendant 5 jours, cure mensuelle',
      'pendant 5 jours toutes les 4 semaines',
      'for 7 days, repeat monthly',
      'pendant 10 jours, cure à renouveler',
      'pendant 2 jours/semaine',
      'for 3 days / week',
      'pendant 2 jours par semaine sur 6 semaines',
    ]) {
      expect(courseDays(none)).withContext(none).toBeNull();
    }
    // A pasted non-breaking or narrow space reads as a space, as on the server.
    expect(courseDays('5\u00a0jours')).toBe(5);
    expect(courseDays('2\u202fsemaines')).toBe(14);
    expect(courseDays('5\u200bjours')).toBe(5);
    expect(isUnitlessDuration('\u00a03\u00a0')).toBeTrue();
  });
});
