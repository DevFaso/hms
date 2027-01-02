import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { MorbidityComponent } from './morbidity';
import { MorbidityDashboard, MorbidityService } from './morbidity.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function hospitalScoped(): MorbidityDashboard {
  return {
    month: '2026-08',
    scope: 'HOSPITAL',
    hospitalName: 'Hospital A',
    overall: [
      { code: 'B54', display: 'Malaria, unspecified', count: 210 },
      { code: 'I10', display: 'Essential hypertension', count: 88 },
    ],
    byHospital: [],
  };
}

function networkScoped(): MorbidityDashboard {
  return {
    month: '2026-08',
    scope: 'NETWORK',
    hospitalName: null,
    overall: [{ code: 'B54', display: 'Malaria, unspecified', count: 412 }],
    byHospital: [
      {
        hospitalId: 'h1',
        hospitalName: 'Hospital A',
        top: [{ code: 'B54', display: 'Malaria, unspecified', count: 210 }],
        totalRecorded: 298,
      },
      {
        hospitalId: 'h2',
        hospitalName: 'Hospital B',
        top: [{ code: 'A00', display: 'Cholera', count: 121 }],
        totalRecorded: 121,
      },
    ],
  };
}

describe('MorbidityComponent', () => {
  let component: MorbidityComponent;
  let fixture: ComponentFixture<MorbidityComponent>;
  let mockService: { topDiagnoses: jasmine.Spy; visitsByHospital: jasmine.Spy };
  let mockToast: { success: jasmine.Spy; error: jasmine.Spy };

  async function build(): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [MorbidityComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: MorbidityService, useValue: mockService },
        { provide: ToastService, useValue: mockToast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MorbidityComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  // Today is pinned: the page only goes back 36 months, and these tests step
  // through 2025 and 2026. On the real calendar they would have failed in 2029.
  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(2026, 10, 28, 10, 0));
  });
  afterEach(() => jasmine.clock().uninstall());

  beforeEach(() => {
    mockService = {
      topDiagnoses: jasmine.createSpy('topDiagnoses').and.returnValue(of(hospitalScoped())),
      visitsByHospital: jasmine.createSpy('visitsByHospital').and.returnValue(
        of({
          period: '2026-08',
          periodType: 'MONTH',
          scope: 'HOSPITAL',
          totalVisits: 88,
          hospitals: [{ hospitalId: 'h1', hospitalName: 'Hospital A', visits: 88 }],
        }),
      ),
    };
    mockToast = {
      success: jasmine.createSpy('success'),
      error: jasmine.createSpy('error'),
    };
  });

  it('loads the current month on init', async () => {
    await build();

    expect(component).toBeTruthy();
    const now = new Date();
    const expected = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
    expect(mockService.topDiagnoses).toHaveBeenCalledWith(expected, {
      periodType: 'MONTH',
      hospitalId: null,
    });
    expect(component.month()).toBe(expected);
  });

  it('shows the selected month in the active language while keeping the API period', async () => {
    await build();
    component.month.set('2026-01');
    const translate = TestBed.inject(TranslateService);
    translate.use('fr');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.month-nav__label').textContent.trim()).toBe(
      'janvier 2026',
    );
    translate.use('en');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.month-nav__label').textContent.trim()).toBe(
      'January 2026',
    );
    component.load();
    expect(mockService.topDiagnoses).toHaveBeenCalledWith('2026-01', jasmine.anything());
  });

  it('renders a hospital-scoped response without a breakdown', async () => {
    await build();

    expect(component.isNetwork()).toBeFalse();
    expect(component.hasBreakdown()).toBeFalse();
    expect(component.data()?.hospitalName).toBe('Hospital A');
    expect(component.totalShown()).toBe(298);
  });

  it('renders the per-hospital breakdown for a network-scoped response', async () => {
    mockService.topDiagnoses.and.returnValue(of(networkScoped()));
    await build();

    expect(component.isNetwork()).toBeTrue();
    expect(component.hasBreakdown()).toBeTrue();
    expect(component.data()?.byHospital).toHaveSize(2);
    // The card subtitle names each hospital's own leading diagnosis —
    // the whole point of the comparison view.
    expect(component.leadDiagnosis(0)).toBe('Malaria, unspecified');
    expect(component.leadDiagnosis(1)).toBe('Cholera');
  });

  it('shows an explicit error state rather than an empty chart on failure', async () => {
    mockService.topDiagnoses.and.returnValue(throwError(() => new Error('boom')));
    await build();

    expect(component.failed()).toBeTrue();
    expect(component.data()).toBeNull();
    expect(component.loading()).toBeFalse();
    expect(mockToast.error).toHaveBeenCalled();
  });

  it('steps back a month and reloads', async () => {
    await build();
    component.month.set('2026-08');
    mockService.topDiagnoses.calls.reset();

    component.previousMonth();

    expect(component.month()).toBe('2026-07');
    expect(mockService.topDiagnoses).toHaveBeenCalledWith('2026-07', jasmine.anything());
  });

  it('rolls the year back correctly across January', async () => {
    await build();
    component.month.set('2026-01');
    mockService.topDiagnoses.calls.reset();

    component.previousMonth();

    expect(component.month()).toBe('2025-12');
  });

  it('refuses to step past the current month', async () => {
    await build();
    mockService.topDiagnoses.calls.reset();

    expect(component.atLatestMonth()).toBeTrue();
    component.nextMonth();

    expect(mockService.topDiagnoses).not.toHaveBeenCalled();
  });

  /* ── QA D4087 (r82) ─────────────────────────────────────────────── */

  it('D4087: the week view asks for the current ISO week and steps by seven days', async () => {
    await build();
    mockService.topDiagnoses.calls.reset();

    component.setPeriodType('WEEK');

    const [period, options] = mockService.topDiagnoses.calls.mostRecent().args;
    expect(period).toMatch(/^\d{4}-W\d{2}$/);
    expect(options.periodType).toBe('WEEK');
    expect(component.atLatestMonth()).toBeTrue();

    component.previousMonth();
    expect(component.weekStart()).toBe(
      MorbidityComponent.addDays(MorbidityComponent.mondayOf(new Date()), -7),
    );
  });

  it('D4087: ISO weeks are numbered from the week holding 4 January', () => {
    expect(MorbidityComponent.isoWeek('2025-12-29')).toBe('2026-W01');
    expect(MorbidityComponent.isoWeek('2026-12-28')).toBe('2026-W53');
    expect(MorbidityComponent.isoWeek('2026-11-23')).toBe('2026-W48');
    expect(MorbidityComponent.isoWeek('2021-01-04')).toBe('2021-W01');
    expect(MorbidityComponent.mondayOf(new Date(2026, 10, 28))).toBe('2026-11-23');
  });

  it('D4087: offers the hospitals the server lists and asks for the one chosen', async () => {
    mockService.topDiagnoses.and.returnValue(
      of({
        ...hospitalScoped(),
        hospitalOptions: [
          { hospitalId: 'h1', hospitalName: 'Hospital A' },
          { hospitalId: 'h2', hospitalName: 'Hospital B' },
        ],
      }),
    );
    await build();
    const select = fixture.nativeElement.querySelector(
      '[data-testid="morbidity-hospital-filter"]',
    ) as HTMLSelectElement;
    expect(select).not.toBeNull();
    expect(select.options.length).toBe(3);

    component.setHospital('h2');
    expect(mockService.topDiagnoses).toHaveBeenCalledWith(jasmine.any(String), {
      periodType: 'MONTH',
      hospitalId: 'h2',
    });
  });

  it('D4087: no hospital selector when the server offers no choice', async () => {
    await build();
    expect(
      fixture.nativeElement.querySelector('[data-testid="morbidity-hospital-filter"]'),
    ).toBeNull();
  });

  it('D4087: flags the diseases reported immediately and names a listed disease', async () => {
    mockService.topDiagnoses.and.returnValue(
      of({
        ...hospitalScoped(),
        overall: [
          {
            code: 'B54',
            display: 'Malaria, unspecified',
            count: 140,
            diseaseKey: 'MALARIA',
            codes: ['B54', 'B50.9'],
            immediatelyNotifiable: false,
          },
          {
            code: 'A00',
            display: 'Cholera',
            count: 1,
            diseaseKey: 'CHOLERA',
            codes: ['A00'],
            immediatelyNotifiable: true,
          },
        ],
      }),
    );
    await build();

    expect(component.notifiableRows().length).toBe(1);
    expect(
      fixture.nativeElement.querySelector('[data-testid="morbidity-notifiable"]'),
    ).not.toBeNull();
    expect(fixture.nativeElement.querySelectorAll('[data-testid="dx-notifiable"]').length).toBe(1);
    // Both malaria codes are shown on the one row.
    expect(fixture.nativeElement.querySelectorAll('.dx-bars__code').length).toBe(3);
  });

  it('D4087: exports the counts shown, without any patient field', async () => {
    mockService.topDiagnoses.and.returnValue(of(networkScoped()));
    await build();
    let saved: Blob | null = null;
    spyOn(URL, 'createObjectURL').and.callFake((blob: Blob | MediaSource) => {
      saved = blob as Blob;
      return 'blob:x';
    });
    spyOn(URL, 'revokeObjectURL');
    spyOn(HTMLAnchorElement.prototype, 'click');

    component.exportCsv();

    expect(saved).not.toBeNull();
    const text = await (saved as unknown as Blob).text();
    const lines = text.replace('\ufeff', '').trim().split('\r\n');
    // Header, the network row, and one row per hospital diagnosis.
    expect(lines.length).toBe(4);
    expect(lines[0].split(';').length).toBe(6);
    expect(text).toContain('Hospital B');
    expect(text).toContain('121');
  });

  it('rolls the year forward correctly across December', async () => {
    await build();
    component.month.set('2025-12');
    mockService.topDiagnoses.calls.reset();

    component.nextMonth();

    expect(component.month()).toBe('2026-01');
  });

  it('reads the visits chart for the period and hospital the page shows', async () => {
    await build();

    expect(mockService.visitsByHospital).toHaveBeenCalledWith(component.periodParam(), {
      periodType: 'MONTH',
      hospitalId: null,
    });
    const calls = mockService.visitsByHospital.calls.count();

    component.setHospital('h2');
    fixture.detectChanges();

    expect(mockService.visitsByHospital.calls.count()).toBe(calls + 1);
    expect(mockService.visitsByHospital.calls.mostRecent().args[1].hospitalId).toBe('h2');
    expect(fixture.nativeElement.querySelector('[data-testid="visits-chart"]')).not.toBeNull();
  });
});
