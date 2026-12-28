import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { MonthlyDeathsComponent } from './monthly-deaths.component';
import { MonthlyDeathsReport, MortalityService } from '../services/mortality.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function report(): MonthlyDeathsReport {
  return {
    months: [
      { month: '2026-10', deathsAfterLiveBirth: 0, stillbirths: 0 },
      { month: '2026-11', deathsAfterLiveBirth: 4, stillbirths: 1 },
      { month: '2026-12', deathsAfterLiveBirth: 2, stillbirths: 0 },
    ],
  };
}

function nothing(): MonthlyDeathsReport {
  return {
    months: [
      { month: '2026-11', deathsAfterLiveBirth: 0, stillbirths: 0 },
      { month: '2026-12', deathsAfterLiveBirth: 0, stillbirths: 0 },
    ],
  };
}

describe('MonthlyDeathsComponent', () => {
  let fixture: ComponentFixture<MonthlyDeathsComponent>;
  let component: MonthlyDeathsComponent;
  let service: { monthlyDeaths: jasmine.Spy };

  const el = (testId: string): HTMLElement | null =>
    fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  const counts = (testId: string): string[] =>
    Array.from(el(testId)?.querySelectorAll('.dx-bars__count') ?? []).map((n) =>
      (n.textContent ?? '').trim(),
    );

  async function build(): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [MonthlyDeathsComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: MortalityService, useValue: service }],
    }).compileComponents();
    TestBed.inject(TranslateService).use('fr');
    fixture = TestBed.createComponent(MonthlyDeathsComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  beforeEach(() => {
    service = { monthlyDeaths: jasmine.createSpy('monthlyDeaths') };
  });

  it('shows each month in order with both figures as text, a zero month included', async () => {
    service.monthlyDeaths.and.returnValue(of(report()));
    await build();

    expect(service.monthlyDeaths).toHaveBeenCalledWith(12);
    expect(counts('monthly-deaths-after-live-birth')).toEqual(['0', '4', '2']);
    expect(counts('monthly-deaths-stillbirths')).toEqual(['0', '1', '0']);
    const names = Array.from(
      el('monthly-deaths-after-live-birth')?.querySelectorAll('.dx-bars__name') ?? [],
    ).map((n) => (n.textContent ?? '').trim());
    expect(names).toEqual(['octobre 2026', 'novembre 2026', 'décembre 2026']);
    expect(component.totalAfterLiveBirth()).toBe(6);
    expect(component.totalStillbirths()).toBe(1);
    // The bars are decoration over the list.
    expect(fixture.nativeElement.querySelector('.dx-bars__track').getAttribute('aria-hidden')).toBe(
      'true',
    );
  });

  it('says in words that no death was recorded, rather than rows of zeros', async () => {
    service.monthlyDeaths.and.returnValue(of(nothing()));
    await build();

    expect(el('monthly-deaths-empty')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('.dx-bars__row')).toBeNull();
    expect(el('monthly-deaths-failed')).toBeNull();
  });

  it('a failed read shows an error and a retry, never a zero or the empty message', async () => {
    service.monthlyDeaths.and.returnValue(throwError(() => ({ status: 500 })));
    await build();

    expect(el('monthly-deaths-failed')?.getAttribute('role')).toBe('alert');
    expect(el('monthly-deaths-empty')).toBeNull();
    expect(fixture.nativeElement.querySelector('.dx-bars__count')).toBeNull();

    service.monthlyDeaths.and.returnValue(of(report()));
    (fixture.nativeElement.querySelector('.monthly__retry') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(el('monthly-deaths-failed')).toBeNull();
    expect(counts('monthly-deaths-after-live-birth')).toEqual(['0', '4', '2']);
  });

  it('shows loading without figures, and drops an answer that arrives after a newer read', async () => {
    const pending = new Subject<MonthlyDeathsReport>();
    service.monthlyDeaths.and.returnValue(pending);
    await build();

    expect(el('monthly-deaths-loading')?.getAttribute('role')).toBe('status');
    expect(fixture.nativeElement.querySelector('.dx-bars__count')).toBeNull();

    service.monthlyDeaths.and.returnValue(of(nothing()));
    component.load();
    pending.next(report());
    fixture.detectChanges();

    expect(el('monthly-deaths-empty')).not.toBeNull();
  });

  it('switches between 6 and 12 months, the choice said by aria-pressed', async () => {
    service.monthlyDeaths.and.returnValue(of(report()));
    await build();

    expect(el('monthly-deaths-range-12')?.getAttribute('aria-pressed')).toBe('true');
    el('monthly-deaths-range-6')?.click();
    fixture.detectChanges();

    expect(service.monthlyDeaths.calls.mostRecent().args).toEqual([6]);
    expect(el('monthly-deaths-range-6')?.getAttribute('aria-pressed')).toBe('true');
    expect(el('monthly-deaths-range-12')?.getAttribute('aria-pressed')).toBe('false');
  });

  it('re-reads when the register page reports a change', async () => {
    service.monthlyDeaths.and.returnValue(of(report()));
    await build();
    const before = service.monthlyDeaths.calls.count();

    fixture.componentRef.setInput('version', 1);
    fixture.detectChanges();

    expect(service.monthlyDeaths.calls.count()).toBe(before + 1);
  });

  it('the month names follow a language switch', async () => {
    service.monthlyDeaths.and.returnValue(of(report()));
    await build();

    TestBed.inject(TranslateService).use('en');
    fixture.detectChanges();

    expect(component.afterLiveBirth().map((s) => s.display)).toEqual([
      'October 2026',
      'November 2026',
      'December 2026',
    ]);
  });
});
