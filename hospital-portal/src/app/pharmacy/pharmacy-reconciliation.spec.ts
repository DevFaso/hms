import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of } from 'rxjs';

import { PharmacyReconciliationComponent } from './pharmacy-reconciliation';
import { PharmacyMoneyService } from '../services/pharmacy-money.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { clearTypeThenLeaveEmpty } from '../testing/day-picker-clear';
import { crossMidnight } from '../testing/local-day-clock';

/** QA R101-18 / r101 follow-up: the reconciliation's day picker always holds a day. */
describe('PharmacyReconciliationComponent (QA R101-18)', () => {
  let money: jasmine.SpyObj<PharmacyMoneyService>;
  let fixture: ComponentFixture<PharmacyReconciliationComponent>;

  beforeEach(async () => {
    money = jasmine.createSpyObj<PharmacyMoneyService>('PharmacyMoneyService', [
      'reconciliationPharmacies',
      'reconciliation',
      'reconciliationExport',
      'refunds',
    ]);
    money.reconciliationPharmacies.and.returnValue(
      of({ data: [{ pharmacyId: 'p-1', pharmacyName: 'Pharmacie centrale' }] }) as never,
    );
    money.reconciliation.and.returnValue(of({ data: null }) as never);
    money.refunds.and.returnValue(of({ data: [] }) as never);
    await TestBed.configureTestingModule({
      imports: [PharmacyReconciliationComponent, TranslateModule.forRoot()],
      providers: [
        { provide: PharmacyMoneyService, useValue: money },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'success']),
        },
        { provide: ConfirmService, useValue: {} },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(PharmacyReconciliationComponent);
    fixture.detectChanges();
  });

  it('r101 review: a page opened just after midnight, the clock built before it, opens on the new day', () => {
    jasmine.clock().install();
    try {
      const tomorrow = crossMidnight();
      const late = TestBed.createComponent(PharmacyReconciliationComponent);
      late.detectChanges();
      expect(late.componentInstance.date()).toBe(tomorrow);
      expect(money.reconciliation.calls.mostRecent().args[1]).toBe(tomorrow);
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('emptied, the day reads nothing; another day typed reads once; emptied and left, today reads once', async () => {
    const c = fixture.componentInstance;
    expect(money.reconciliation).toHaveBeenCalledOnceWith('p-1', c.today);
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '[data-testid="recon-date"]',
    )!;
    const day = await clearTypeThenLeaveEmpty(fixture, input, () =>
      money.reconciliation.calls.count(),
    );
    const asked = money.reconciliation.calls.allArgs().map((args) => args[1]);
    expect(asked).toEqual([c.today, day, c.today]);
    expect(c.date()).toBe(c.today);
  });

  it('loader guards: another pharmacy or the CSV export never reads while the day shows a refused one', () => {
    const el = fixture.nativeElement as HTMLElement;
    const input = el.querySelector<HTMLInputElement>('[data-testid="recon-date"]')!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const reads = money.reconciliation.calls.count();
    fixture.componentInstance.onPharmacyChange('p-1');
    el.querySelector<HTMLButtonElement>('[data-testid="recon-export"]')!.click();
    expect(money.reconciliation.calls.count()).toBe(reads);
    expect(money.reconciliationExport).not.toHaveBeenCalled();
    expect(input.getAttribute('aria-invalid')).toBe('true');
  });
});
