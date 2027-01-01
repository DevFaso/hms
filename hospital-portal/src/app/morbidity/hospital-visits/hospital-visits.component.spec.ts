import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';

import { HospitalVisitsComponent } from './hospital-visits.component';
import { HospitalVisitsReport, MorbidityService } from '../morbidity.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function network(): HospitalVisitsReport {
  return {
    period: '2026-11',
    periodType: 'MONTH',
    scope: 'NETWORK',
    totalVisits: 533,
    hospitals: [
      { hospitalId: 'h1', hospitalName: 'Hospital A', visits: 412 },
      { hospitalId: 'h2', hospitalName: 'Hospital B', visits: 121 },
    ],
  };
}

function ownHospital(visits: number): HospitalVisitsReport {
  return {
    period: '2026-11',
    periodType: 'MONTH',
    scope: 'HOSPITAL',
    totalVisits: visits,
    hospitals: [{ hospitalId: 'h1', hospitalName: 'Hospital A', visits }],
  };
}

describe('HospitalVisitsComponent', () => {
  let fixture: ComponentFixture<HospitalVisitsComponent>;
  let service: { visitsByHospital: jasmine.Spy };

  const el = (testId: string): HTMLElement | null =>
    fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  const text = (): string => (fixture.nativeElement.textContent as string).replace(/\s+/g, ' ');

  async function build(): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [HospitalVisitsComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: MorbidityService, useValue: service }],
    }).compileComponents();
    fixture = TestBed.createComponent(HospitalVisitsComponent);
    fixture.componentRef.setInput('period', '2026-11');
    fixture.detectChanges();
  }

  beforeEach(() => {
    service = { visitsByHospital: jasmine.createSpy('visitsByHospital') };
  });

  it('distinguishes hospitals with the same name', async () => {
    const data = network();
    data.hospitals.forEach((h, i) =>
      Object.assign(h, { hospitalName: 'Site', hospitalCode: 'S' + i }),
    );
    service.visitsByHospital.and.returnValue(of(data));
    await build();
    expect(text()).toContain('Site (S0)');
    expect(text()).toContain('Site (S1)');
    expect(fixture.componentInstance.slices().map((row) => row.rowId)).toEqual(['h1', 'h2']);
  });

  it('shows one row per hospital with its figure as text, and the total', async () => {
    service.visitsByHospital.and.returnValue(of(network()));
    await build();

    const rows = fixture.nativeElement.querySelectorAll('.dx-bars__row');
    expect(rows.length).toBe(2);
    expect(rows[0].querySelector('.dx-bars__name').textContent).toContain('Hospital A');
    expect(rows[0].querySelector('.dx-bars__count').textContent.trim()).toBe('412');
    expect(rows[1].querySelector('.dx-bars__count').textContent.trim()).toBe('121');
    // The bar is decoration: the number beside it is what a screen reader reads.
    expect(rows[0].querySelector('.dx-bars__track').getAttribute('aria-hidden')).toBe('true');
    expect(el('visits-total')).not.toBeNull();
    expect(fixture.componentInstance.data()?.totalVisits).toBe(533);
  });

  it('shows a hospital admin the one hospital the server answered with', async () => {
    service.visitsByHospital.and.returnValue(of(ownHospital(88)));
    await build();

    expect(fixture.nativeElement.querySelectorAll('.dx-bars__row').length).toBe(1);
    expect(text()).toContain('Hospital A');
    expect(text()).not.toContain('Hospital B');
  });

  it('says in words that a period holds no visit', async () => {
    service.visitsByHospital.and.returnValue(of(ownHospital(0)));
    await build();

    expect(el('visits-empty')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.dx-bars__row')).toBeNull();
    expect(el('visits-failed')).toBeNull();
  });

  it('a failed read shows an error and a retry, never a zero or an empty period', async () => {
    service.visitsByHospital.and.returnValue(throwError(() => ({ status: 500 })));
    await build();

    expect(el('visits-failed')?.getAttribute('role')).toBe('alert');
    expect(el('visits-empty')).toBeNull();
    expect(el('visits-total')).toBeNull();
    expect(fixture.nativeElement.querySelector('.dx-bars__count')).toBeNull();

    service.visitsByHospital.and.returnValue(of(network()));
    (fixture.nativeElement.querySelector('.visits__retry') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(el('visits-failed')).toBeNull();
    expect(el('visits-total')).not.toBeNull();
    expect(fixture.componentInstance.data()?.totalVisits).toBe(533);
  });

  it('a failure after a good read leaves no earlier figure on screen', async () => {
    service.visitsByHospital.and.returnValue(of(network()));
    await build();
    service.visitsByHospital.and.returnValue(throwError(() => ({ status: 404 })));

    fixture.componentRef.setInput('hospitalId', 'not-mine');
    fixture.detectChanges();

    expect(el('visits-failed')).not.toBeNull();
    expect(text()).not.toContain('412');
    expect(text()).not.toContain('533');
  });

  it('shows loading without figures, then re-reads when the period or hospital changes', async () => {
    const pending = new Subject<HospitalVisitsReport>();
    service.visitsByHospital.and.returnValue(pending);
    await build();

    expect(el('visits-loading')?.getAttribute('role')).toBe('status');
    expect(el('visits-total')).toBeNull();
    expect(service.visitsByHospital).toHaveBeenCalledWith('2026-11', {
      periodType: 'MONTH',
      hospitalId: null,
    });

    service.visitsByHospital.and.returnValue(of(ownHospital(7)));
    fixture.componentRef.setInput('period', '2026-W47');
    fixture.componentRef.setInput('periodType', 'WEEK');
    fixture.detectChanges();
    // The earlier read answers late: it is dropped.
    pending.next(network());
    fixture.detectChanges();

    expect(service.visitsByHospital.calls.mostRecent().args).toEqual([
      '2026-W47',
      { periodType: 'WEEK', hospitalId: null },
    ]);
    expect(el('visits-total')).not.toBeNull();
    expect(fixture.componentInstance.data()?.totalVisits).toBe(7);
    expect(text()).not.toContain('533');
  });
});
