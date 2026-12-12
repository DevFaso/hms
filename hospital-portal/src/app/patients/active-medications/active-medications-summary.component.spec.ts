import { TestBed } from '@angular/core/testing';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';
import { ActiveMedicationsSummaryComponent } from './active-medications-summary.component';
import { durationDays, isActiveMedication } from './active-medications';
import {
  ChartReview,
  ChartReviewMedication,
  ChartReviewService,
} from '../../services/chart-review.service';
import { RoleContextService } from '../../core/role-context.service';
import { roleContextStub } from '../../testing/role-context.stub';
import fr from '../../../assets/i18n/fr.json';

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
  });

  describe('the summary section', () => {
    let service: jasmine.SpyObj<ChartReviewService>;

    function chart(medications: ChartReviewMedication[], total = medications.length): ChartReview {
      return { patientId: 'p1', medications, totals: { medications: total } } as ChartReview;
    }

    function render(roles: string[], hospitalId: string | null = 'h1') {
      TestBed.configureTestingModule({
        imports: [ActiveMedicationsSummaryComponent, TranslateModule.forRoot()],
        providers: [
          { provide: ChartReviewService, useValue: service },
          {
            provide: RoleContextService,
            useValue: roleContextStub({ superAdmin: false, hospitalId: 'h1', roles }),
          },
        ],
      });
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation('fr', fr);
      translate.use('fr');
      const fixture = TestBed.createComponent(ActiveMedicationsSummaryComponent);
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
