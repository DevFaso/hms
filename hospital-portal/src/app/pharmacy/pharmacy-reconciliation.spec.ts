import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of } from 'rxjs';

import { PharmacyReconciliationComponent } from './pharmacy-reconciliation';
import { PharmacyMoneyService } from '../services/pharmacy-money.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { clearTypeThenLeaveEmpty } from '../testing/day-picker-clear';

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
});
