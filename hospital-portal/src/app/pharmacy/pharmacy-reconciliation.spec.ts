import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, Subject, takeUntil, throwError } from 'rxjs';

import { PharmacyReconciliationComponent } from './pharmacy-reconciliation';
import { PharmacyMoneyService, PharmacyRefund } from '../services/pharmacy-money.service';
import { ToastService } from '../core/toast.service';
import { DocumentContextService } from '../core/document-context.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { clearTypeThenLeaveEmpty } from '../testing/day-picker-clear';
import { crossMidnight } from '../testing/local-day-clock';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/** QA R101-18 / r101 follow-up: the reconciliation's day picker always holds a day. */
describe('PharmacyReconciliationComponent (QA R101-18)', () => {
  let money: jasmine.SpyObj<PharmacyMoneyService>;
  const confirm = { ask: jasmine.createSpy('ask') };
  let fixture: ComponentFixture<PharmacyReconciliationComponent>;

  beforeEach(async () => {
    money = jasmine.createSpyObj<PharmacyMoneyService>('PharmacyMoneyService', [
      'reconciliationPharmacies',
      'reconciliation',
      'reconciliationExport',
      'refunds',
      'payRefund',
    ]);
    money.reconciliationPharmacies.and.returnValue(
      of({
        data: [
          { pharmacyId: 'p-1', pharmacyName: 'Pharmacie centrale' },
          { pharmacyId: 'p-2', pharmacyName: 'Pharmacie annexe' },
        ],
      }) as never,
    );
    money.reconciliation.and.returnValue(of({ data: null }) as never);
    money.refunds.and.returnValue(of({ data: [] }) as never);
    await TestBed.configureTestingModule({
      imports: [PharmacyReconciliationComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PharmacyMoneyService, useValue: money },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['error', 'success']),
        },
        { provide: ConfirmService, useValue: confirm },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(PharmacyReconciliationComponent);
    fixture.detectChanges();
  });

  it('QA r117: pharmacies that could not be read are not « no pharmacy »; « Réessayer » reads them again', () => {
    money.reconciliationPharmacies.and.returnValue(throwError(() => ({ status: 504 })) as never);
    const failed = TestBed.createComponent(PharmacyReconciliationComponent);
    failed.detectChanges();
    const el = failed.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('pharmacies-load-failed')).not.toBeNull();
    expect(shown('no-pharmacy-hint')).toBeNull();

    money.reconciliationPharmacies.and.returnValue(
      of({ data: [{ pharmacyId: 'p-1', pharmacyName: 'Pharmacie centrale' }] }) as never,
    );
    shown('pharmacies-load-failed')!.querySelector('button')!.click();
    failed.detectChanges();
    expect(shown('pharmacies-load-failed')).toBeNull();
    expect(failed.componentInstance.pharmacies().length).toBe(1);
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

  it('QA r117 M-08: a refund leaves the till only after a question naming the amount', async () => {
    const refund = {
      id: 'rf-1',
      amount: 1500,
      medicationName: 'Médicament test',
    } as PharmacyRefund;
    money.payRefund.and.returnValue(of({ data: refund }) as never);
    confirm.ask.and.resolveTo(false);
    await fixture.componentInstance.pay(refund);
    expect(confirm.ask.calls.mostRecent().args[0].params.amount).toContain('500');
    expect(money.payRefund).not.toHaveBeenCalled();
    confirm.ask.and.resolveTo(true);
    await fixture.componentInstance.pay(refund);
    expect(money.payRefund).toHaveBeenCalledOnceWith('rf-1');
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
    const c = fixture.componentInstance;
    expect(c.selectedPharmacyId()).toBe('p-1');
    const input = el.querySelector<HTMLInputElement>('[data-testid="recon-date"]')!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const reads = money.reconciliation.calls.count();
    // Review of #1687: choosing pharmacy B is refused and the select goes back to A, whose report
    // is the one on screen; the export then still names A.
    const select = el.querySelector<HTMLSelectElement>('[data-testid="recon-pharmacy"]')!;
    select.value = 'p-2';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(c.selectedPharmacyId()).toBe('p-1');
    expect(select.value).toBe('p-1');
    el.querySelector<HTMLButtonElement>('[data-testid="recon-export"]')!.click();
    expect(money.reconciliation.calls.count()).toBe(reads);
    expect(money.reconciliationExport).not.toHaveBeenCalled();
    expect(input.getAttribute('aria-invalid')).toBe('true');
  });

  it("review of #1729: another pharmacy cancels the previous one's export still on its way; the same one does not", () => {
    const component = fixture.componentInstance;
    const subjectChanged = spyOn(TestBed.inject(DocumentContextService), 'subjectChanged');

    component.onPharmacyChange(component.selectedPharmacyId());
    expect(subjectChanged).not.toHaveBeenCalled();

    component.onPharmacyChange('ph-other');
    expect(subjectChanged).toHaveBeenCalledTimes(1);
  });

  it('review of #1729: an export cancelled by another pharmacy gives the button back, and the next export is sent', () => {
    const component = fixture.componentInstance;
    const pending = new Subject<Blob>();
    // What session-document.interceptor does to every blob read.
    money.reconciliationExport.and.returnValue(
      pending.pipe(takeUntil(TestBed.inject(DocumentContextService).contextChanged$)) as never,
    );
    component.exportCsv();
    expect(component.exporting()).toBeTrue();

    component.onPharmacyChange('p-2');
    fixture.detectChanges();

    expect(component.exporting()).toBeFalse();
    const button = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '[data-testid="recon-export"]',
    )!;
    expect(button.disabled).toBeFalse();
    money.reconciliationExport.and.returnValue(of(new Blob(['x'])) as never);
    spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
    spyOn(HTMLAnchorElement.prototype, 'click');
    component.exportCsv();
    expect(money.reconciliationExport).toHaveBeenCalledTimes(2);
    expect(component.exporting()).toBeFalse();
  });

  it('review of #1687: a read of A still in flight when B is refused is the report shown, under A', () => {
    const el = fixture.nativeElement as HTMLElement;
    const c = fixture.componentInstance;
    const late = new Subject<unknown>();
    money.reconciliation.and.returnValue(late as never);
    c.load();
    const input = el.querySelector<HTMLInputElement>('[data-testid="recon-date"]')!;
    input.value = '31/02/2026';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    c.onPharmacyChange('p-2');
    late.next({ data: { pharmacyId: 'p-1' } });
    late.complete();
    expect(c.selectedPharmacyId()).toBe('p-1');
    expect(money.reconciliation.calls.mostRecent().args[0]).toBe('p-1');
  });
});
