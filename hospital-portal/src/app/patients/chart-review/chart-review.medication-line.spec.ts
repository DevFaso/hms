import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';
import { ChartReviewComponent } from './chart-review.component';
import { ChartReview, ChartReviewService } from '../../services/chart-review.service';
import fr from '../../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA R96-N6: the chart review printed « Métronidazole 250 mg — 250 mg »: the product's strength
 * and the dose per intake, side by side with nothing to tell them apart. Every medication line
 * of the record now goes through `medicationLine`.
 */
describe('ChartReviewComponent — medication lines (QA R96-N6)', () => {
  function chart(): ChartReview {
    return {
      patientId: 'p-1',
      limit: 20,
      encounters: [],
      notes: [],
      results: [],
      imaging: [],
      procedures: [],
      medications: [
        {
          id: 'm-1',
          medicationName: 'Métronidazole 250 mg',
          dosage: '250 mg',
          frequency: '3 fois par jour',
          route: 'ORAL',
          duration: '3 jours',
          status: 'SIGNED',
          createdAt: '2026-12-05T18:58:00',
          controlledSubstance: false,
          inpatientOrder: false,
        },
      ],
      timeline: [
        {
          id: 'm-1',
          section: 'MEDICATION',
          occurredAt: '2026-12-05T18:58:00',
          title: 'Métronidazole 250 mg — 250 mg',
          status: 'SIGNED',
        },
        {
          // A row of a later page: its entry is not on hand, only the server's joined title.
          id: 'm-other-page',
          section: 'MEDICATION',
          occurredAt: '2026-11-27T05:36:00',
          title: 'Céfixime 200 mg — 400 mg',
          status: 'DISPENSED',
        },
      ],
    };
  }

  function render(): ComponentFixture<ChartReviewComponent> {
    const service = jasmine.createSpyObj<ChartReviewService>('ChartReviewService', [
      'getChartReview',
    ]);
    service.getChartReview.and.returnValue(of(chart()));
    TestBed.configureTestingModule({
      imports: [ChartReviewComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: ChartReviewService, useValue: service }],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const fixture = TestBed.createComponent(ChartReviewComponent);
    fixture.componentRef.setInput('patientId', 'p-1');
    fixture.detectChanges();
    return fixture;
  }

  it('names the dose on the chronology rows, from the entry or from the title', () => {
    const page = render().nativeElement as HTMLElement;
    const titles = Array.from(
      page.querySelectorAll('[data-testid="timeline-medication-title"]'),
    ).map((el) => (el.textContent ?? '').trim());
    expect(titles).toEqual([
      'Métronidazole 250 mg — dose : 250 mg',
      'Céfixime 200 mg — dose : 400 mg',
    ]);
    expect(page.textContent).not.toContain('250 mg — 250 mg');
    expect(page.textContent).not.toContain('200 mg — 400 mg');
  });

  it('names the dose in the medications table too', () => {
    const fixture = render();
    const page = fixture.nativeElement as HTMLElement;
    (page.querySelector('[data-testid="chart-review-tab-medications"]') as HTMLElement).click();
    fixture.detectChanges();
    const cell = page.querySelector('[data-testid="chart-review-medication-dose"]');
    expect((cell?.textContent ?? '').trim()).toBe('dose : 250 mg');
  });
});
