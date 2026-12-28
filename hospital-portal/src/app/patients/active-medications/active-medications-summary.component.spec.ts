import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';
import { ActiveMedicationsSummaryComponent } from './active-medications-summary.component';
import { durationDays, hospitalDay, isActiveMedication } from './active-medications';
import { DEFAULT_HOSPITAL_TIME_ZONE, displayTimeZone } from '../../shared/hospital-clock';
import {
  ChartReview,
  ChartReviewMedication,
  ChartReviewService,
} from '../../services/chart-review.service';
import { RoleContextService } from '../../core/role-context.service';
import { roleContextStub } from '../../testing/role-context.stub';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('active medications (QA R96-N5)', () => {
  const NOW = new Date(2026, 11, 11, 10, 0, 0);

  function med(patch: Partial<ChartReviewMedication>): ChartReviewMedication {
    return {
      id: 'm1',
      medicationName: 'Céfixime 200 mg',
      dosage: '400 mg',
      frequency: '1 fois par jour',
      duration: '5 jours',
      status: 'SIGNED',
      createdAt: '2026-12-09T08:00:00',
      controlledSubstance: false,
      inpatientOrder: false,
      ...patch,
    };
  }

  describe('the rule', () => {
    it('reads a duration written as a count and a unit, in the three languages', () => {
      expect(durationDays('5 jours')).toBe(5);
      expect(durationDays('1 jour')).toBe(1);
      expect(durationDays('2 semaines')).toBe(14);
      expect(durationDays('1 mois')).toBe(30);
      expect(durationDays('10 days')).toBe(10);
      expect(durationDays('3 días')).toBe(3);
      expect(durationDays('2 semanas')).toBe(14);
      expect(durationDays('en continu')).toBeNull();
      expect(durationDays('5 jours puis réévaluer')).toBeNull();
      expect(durationDays(null)).toBeNull();
    });

    it('keeps a signed prescription whose treatment has not run out', () => {
      expect(isActiveMedication(med({}), NOW)).toBeTrue();
      // The last day of the treatment still counts.
      expect(isActiveMedication(med({ createdAt: '2026-12-06T08:00:00' }), NOW)).toBeTrue();
      expect(isActiveMedication(med({ status: 'DISPENSED' }), NOW)).toBeTrue();
      expect(isActiveMedication(med({ status: 'PRINTED_FOR_PATIENT' }), NOW)).toBeTrue();
    });

    it('drops an unsigned, withdrawn, refused or finished prescription', () => {
      for (const status of [
        'DRAFT',
        'PENDING_SIGNATURE',
        'CANCELLED',
        'DISCONTINUED',
        'PARTNER_REJECTED',
        '',
        null,
      ]) {
        expect(isActiveMedication(med({ status }), NOW))
          .withContext(String(status))
          .toBeFalse();
      }
      expect(isActiveMedication(med({ createdAt: '2026-12-05T18:58:00' }), NOW)).toBeFalse();
    });

    it('keeps a prescription whose end is not known', () => {
      expect(isActiveMedication(med({ duration: 'en continu' }), NOW)).toBeTrue();
      expect(isActiveMedication(med({ duration: null, createdAt: '2026-01-01T08:00:00' }), NOW))
        .withContext('no duration')
        .toBeTrue();
    });

    describe("judges the treatment on the hospital's calendar, not the reader's (#1615 review)", () => {
      afterEach(() => displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE));

      it('keeps the final day of a treatment whatever zone the browser is in', () => {
        displayTimeZone.set('Africa/Ouagadougou');
        // Prescribed Dec 6 at 00:30 in Ouagadougou for 5 days: Dec 11 is still a treatment day,
        // also late on Dec 11 in Ouagadougou, when a New York browser is still on Dec 11 too.
        const prescribed = med({ createdAt: '2026-12-06T00:30:00Z' });
        expect(isActiveMedication(prescribed, new Date('2026-12-11T23:30:00Z'))).toBeTrue();
        expect(isActiveMedication(prescribed, new Date('2026-12-12T00:30:00Z'))).toBeFalse();
      });

      it("reads both days in the hospital's zone", () => {
        // 02:00 UTC on Dec 6 is Dec 6 in Ouagadougou but Dec 5 in New York.
        const oneDay = med({ createdAt: '2026-12-06T02:00:00Z', duration: '1 jour' });
        const now = new Date('2026-12-07T12:00:00Z');
        displayTimeZone.set('Africa/Ouagadougou');
        expect(isActiveMedication(oneDay, now))
          .withContext('Ouagadougou: Dec 6 + 1 day')
          .toBeTrue();
        displayTimeZone.set('America/New_York');
        expect(isActiveMedication(oneDay, now)).withContext('New York: Dec 5 + 1 day').toBeFalse();
      });

      it('counts whole calendar days', () => {
        expect(hospitalDay(new Date('2026-12-06T00:30:00Z'), 'Africa/Ouagadougou')).toBe(
          hospitalDay(new Date('2026-12-06T23:59:00Z'), 'Africa/Ouagadougou'),
        );
        expect(
          hospitalDay(new Date('2026-12-07T00:00:00Z'), 'Africa/Ouagadougou') -
            hospitalDay(new Date('2026-12-06T00:00:00Z'), 'Africa/Ouagadougou'),
        ).toBe(1);
      });
    });
  });

  describe('the summary section', () => {
    let service: jasmine.SpyObj<ChartReviewService>;
    let fixture: ComponentFixture<ActiveMedicationsSummaryComponent>;

    function chart(medications: ChartReviewMedication[], total = medications.length): ChartReview {
      return { patientId: 'p1', medications, totals: { medications: total } } as ChartReview;
    }

    function render(
      roles: string[],
      hospitalId: string | null = 'h1',
      reader: { superAdmin: boolean; hospitalId: string | null } = {
        superAdmin: false,
        hospitalId: 'h1',
      },
    ) {
      TestBed.configureTestingModule({
        imports: [ActiveMedicationsSummaryComponent, TranslateTestingModule.forRoot()],
        providers: [
          { provide: ChartReviewService, useValue: service },
          {
            provide: RoleContextService,
            useValue: roleContextStub({ ...reader, roles }),
          },
        ],
      });
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', fr);
      translate.use('fr');
      fixture = TestBed.createComponent(ActiveMedicationsSummaryComponent);
      fixture.componentRef.setInput('patientId', 'p1');
      fixture.componentRef.setInput('hospitalId', hospitalId);
      fixture.detectChanges();
      return fixture.nativeElement as HTMLElement;
    }

    beforeEach(() => {
      jasmine.clock().install();
      jasmine.clock().mockDate(NOW);
      service = jasmine.createSpyObj<ChartReviewService>('ChartReviewService', ['getChartReview']);
    });

    afterEach(() => jasmine.clock().uninstall());

    it('lists only the active medications, each with product, named dose, frequency and start', () => {
      service.getChartReview.and.returnValue(
        of(
          chart([
            med({}),
            med({ id: 'm2', medicationName: 'Métronidazole 250 mg', status: 'CANCELLED' }),
            med({
              id: 'm3',
              medicationName: 'Amoxicilline 500 mg',
              createdAt: '2026-11-27T05:36:00',
            }),
          ]),
        ),
      );
      const page = render(['ROLE_DOCTOR']);
      expect(service.getChartReview).toHaveBeenCalledOnceWith('p1', 'h1', 100, 'MEDICATIONS');
      const rows = page.querySelectorAll('[data-testid="active-medication"]');
      expect(rows.length).toBe(1);
      const text = (rows[0].textContent ?? '').replace(/\s+/g, ' ');
      expect(text).toContain('Céfixime 200 mg — dose : 400 mg');
      expect(text).toContain('1 fois par jour');
      expect(text).toContain('Début :');
      expect(text).toContain('2026');
      expect(page.querySelector('h4')?.textContent).toContain('Médicaments en cours');
    });

    it('QA J125-04: a line prescribed at another hospital names it; the reader’s own does not', () => {
      service.getChartReview.and.returnValue(
        of({
          ...chart([
            med({ id: 'own', hospitalId: 'h1', hospitalName: 'Clinique Ici' }),
            med({ id: 'other', hospitalId: 'h2', hospitalName: 'Clinique Ailleurs' }),
          ]),
          hospitalId: 'h1',
        }),
      );
      const page = render(['ROLE_DOCTOR']);
      const rows = page.querySelectorAll('[data-testid="active-medication"]');
      expect(rows.length).toBe(2);
      // The list mixes two hospitals: both lines are named, the reader's own included.
      expect(rows[0].querySelector('[data-testid="source-hospital-chip"]')?.textContent).toContain(
        'Clinique Ici',
      );
      const chip = rows[1].querySelector('[data-testid="source-hospital-chip"]');
      expect(chip?.textContent).toContain('Clinique Ailleurs');
      expect(chip?.textContent).toContain('Enregistré à Clinique Ailleurs');
    });

    it('QA r125: lines of the reader’s hospital alone carry no hospital', () => {
      service.getChartReview.and.returnValue(
        of({
          ...chart([med({ id: 'own', hospitalId: 'h1', hospitalName: 'Clinique Ici' })]),
          hospitalId: 'h1',
        }),
      );
      const page = render(['ROLE_DOCTOR']);
      expect(page.querySelector('[data-testid="source-hospital-chip"]')).toBeNull();
    });

    it('review of #1922: a platform administrator with no hospital selected sees the hospital of every line, the registration hospital’s included', () => {
      // The read is scoped to the patient's registration hospital (h1) and the server answers for
      // it; the administrator acts at no hospital, so h1's own lines still name it.
      service.getChartReview.and.returnValue(
        of({
          ...chart([med({ id: 'a', hospitalId: 'h1', hospitalName: 'Clinique Ici' })]),
          hospitalId: 'h1',
        }),
      );
      const page = render(['ROLE_SUPER_ADMIN'], 'h1', { superAdmin: true, hospitalId: null });
      expect(service.getChartReview).toHaveBeenCalledOnceWith('p1', 'h1', 100, 'MEDICATIONS');
      expect(page.querySelector('[data-testid="source-hospital-chip"]')?.textContent).toContain(
        'Clinique Ici',
      );
    });

    it('QA R116-P5-04: an empty list never says « none » while other hospitals are withheld', () => {
      service.getChartReview.and.returnValue(of(chart([])));
      const page = render(['ROLE_DOCTOR']);
      const empty = () =>
        page.querySelector('[data-testid="active-medications-empty"]')?.textContent ?? '';
      const none = empty().trim();
      fixture.componentRef.setInput('withheld', true);
      fixture.detectChanges();
      expect(empty().trim()).not.toBe(none);
      expect(empty()).toContain(fr.PATIENTS.ACTIVE_MEDICATIONS_EMPTY_WITHHELD);
    });

    it('QA Low 2026-12-16: follows the hospital zone that arrives after the medications', () => {
      // 03:00 UTC on Dec 17 is still Dec 16, 19:00 in Los Angeles. A one-day treatment begun on
      // Dec 15 at 20:00 UTC (Dec 15 in both zones) ran out on Dec 16: over in UTC, today in LA.
      jasmine.clock().mockDate(new Date('2026-12-17T03:00:00Z'));
      displayTimeZone.set('UTC');
      try {
        service.getChartReview.and.returnValue(
          of(chart([med({ duration: '1 jour', createdAt: '2026-12-15T20:00:00' })])),
        );
        const page = render(['ROLE_DOCTOR']);
        expect(page.querySelectorAll('[data-testid="active-medication"]').length).toBe(0);

        // The hospital's zone answers after the chart review did.
        displayTimeZone.set('America/Los_Angeles');
        fixture.detectChanges();
        expect(page.querySelectorAll('[data-testid="active-medication"]').length).toBe(1);
      } finally {
        displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
      }
    });

    it('review of #1686: drops a finished course at the hospital midnight, no reload or zone change', () => {
      // Dec 16, 23:59 at the hospital (UTC): a one-day course begun on Dec 15 is on its last day.
      jasmine.clock().mockDate(new Date('2026-12-16T23:59:00Z'));
      displayTimeZone.set('UTC');
      try {
        service.getChartReview.and.returnValue(
          of(chart([med({ duration: '1 jour', createdAt: '2026-12-15T20:00:00' })])),
        );
        const page = render(['ROLE_DOCTOR']);
        expect(page.querySelectorAll('[data-testid="active-medication"]').length).toBe(1);

        // Two minutes later it is Dec 17 at the hospital: the minute check moves the day.
        jasmine.clock().tick(120_000);
        fixture.detectChanges();
        expect(page.querySelectorAll('[data-testid="active-medication"]').length).toBe(0);
        expect(service.getChartReview).toHaveBeenCalledTimes(1);
      } finally {
        displayTimeZone.set(DEFAULT_HOSPITAL_TIME_ZONE);
      }
    });

    it('says in one sentence that there is no current medication', () => {
      service.getChartReview.and.returnValue(of(chart([med({ status: 'DISCONTINUED' })])));
      const page = render(['ROLE_NURSE']);
      expect(page.querySelector('[data-testid="active-medications-empty"]')?.textContent).toContain(
        'Aucun médicament en cours.',
      );
    });

    it('says when older prescriptions were not looked at', () => {
      service.getChartReview.and.returnValue(of(chart([med({})], 240)));
      const page = render(['ROLE_DOCTOR']);
      expect(page.querySelector('[data-testid="active-medications-partial"]')).not.toBeNull();
    });

    it('reports a failed read and offers to retry', () => {
      service.getChartReview.and.returnValue(throwError(() => new Error('down')));
      const page = render(['ROLE_DOCTOR']);
      expect(page.querySelector('[role="alert"]')?.textContent).toContain(
        'Les médicaments en cours n’ont pas pu être chargés.',
      );
    });

    it('shows nothing and reads nothing for the front desk or a role outside the chart review', () => {
      for (const roles of [['ROLE_RECEPTIONIST'], ['ROLE_BILLING_CLERK'], []]) {
        TestBed.resetTestingModule();
        const page = render(roles);
        expect(page.querySelector('[data-testid="active-medications"]'))
          .withContext(roles.join())
          .toBeNull();
      }
      expect(service.getChartReview).not.toHaveBeenCalled();
    });
  });
});
