import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of } from 'rxjs';

import { KpiCardsComponent } from './kpi-cards.component';
import { DashboardService, KpiDashboard } from '../../services/dashboard.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('KpiCardsComponent', () => {
  function render(dashboard: KpiDashboard): HTMLElement {
    const service = jasmine.createSpyObj<DashboardService>('DashboardService', ['getKpiDashboard']);
    service.getKpiDashboard.and.returnValue(of(dashboard));
    TestBed.configureTestingModule({
      imports: [KpiCardsComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: DashboardService, useValue: service }],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      ANALYTICS: {
        KPI: {
          PERIOD: 'Du {{from}} au {{to}}',
          NO_DATA_IN_WINDOW: 'Aucune donnée sur la période',
          NO_APPOINTMENTS_IN_WINDOW: 'Aucun rendez-vous sur la période',
          SAMPLE_SIZE: '{{count}} mesures',
          NO_SHOW_RATIO: '{{noShow}} absences sur {{total}} rendez-vous',
          PICK_HOSPITAL: 'Choisissez un hôpital pour calculer cet indicateur',
        },
      },
    });
    translate.use('fr');
    const fixture = TestBed.createComponent(KpiCardsComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function subtitles(el: HTMLElement): string[] {
    return Array.from(el.querySelectorAll('.kpi-cards__sub')).map((s) =>
      (s.textContent ?? '').trim(),
    );
  }

  it('QA D866: an empty window reads in the user language, not "no data in window"', () => {
    const el = render({
      hospitalId: 'h-1',
      from: '2026-10-01',
      to: '2026-10-30',
      doorToDoctor: { sampleSize: 0 },
      dispenseLeadTime: { sampleSize: 0 },
      noShowRate: { totalAppointments: 0, noShowCount: 0 },
    });

    // QA r129 B-02: the first of a month is « 1er » in French.
    expect(el.querySelector('[data-testid=kpi-period]')?.textContent).toContain('1er oct. 2026');
    expect(el.querySelector('[data-testid=kpi-period]')?.textContent).toContain('30 oct. 2026');
    expect(subtitles(el)).toEqual([
      'Aucune donnée sur la période',
      'Aucune donnée sur la période',
      'Aucun rendez-vous sur la période',
    ]);
  });

  it('QA D866: sample counts are translated with their numbers', () => {
    const el = render({
      hospitalId: 'h-1',
      from: '2026-10-01',
      to: '2026-10-30',
      doorToDoctor: { sampleSize: 12, averageMinutes: 20 },
      dispenseLeadTime: { sampleSize: 3, averageMinutes: 9 },
      noShowRate: { totalAppointments: 40, noShowCount: 4, rate: 0.1 },
    });

    expect(subtitles(el)).toEqual(['12 mesures', '3 mesures', '4 absences sur 40 rendez-vous']);
  });

  it('QA D6307: with no hospital in scope the cards say so, never « no appointment » beside the platform totals', () => {
    const el = render({
      from: '2026-11-07',
      to: '2026-12-06',
      doorToDoctor: { sampleSize: 0 },
      dispenseLeadTime: { sampleSize: 0 },
      noShowRate: { totalAppointments: 0, noShowCount: 0 },
    });

    expect(subtitles(el)).toEqual([
      'Choisissez un hôpital pour calculer cet indicateur',
      'Choisissez un hôpital pour calculer cet indicateur',
      'Choisissez un hôpital pour calculer cet indicateur',
    ]);
  });
});
