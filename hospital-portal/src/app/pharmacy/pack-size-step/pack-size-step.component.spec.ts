import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { ToastService } from '../../core/toast.service';
import { PharmacyMoneyService } from '../../services/pharmacy-money.service';
import { StockLotResponse } from '../../services/pharmacy.service';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../../testing/form-refusal-behaviour';
import { PackSizeStepComponent } from './pack-size-step.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('PackSizeStepComponent (R116-P5-03)', () => {
  let fixture: ComponentFixture<PackSizeStepComponent>;
  let money: jasmine.SpyObj<PharmacyMoneyService>;
  let toast: jasmine.SpyObj<ToastService>;
  let converted: number;

  function render(lot: Partial<StockLotResponse>, canSet = true): HTMLElement {
    money = jasmine.createSpyObj('PharmacyMoneyService', ['setPackSize']);
    money.setPackSize.and.returnValue(of({ data: {} }) as never);
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [PackSizeStepComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PharmacyMoneyService, useValue: money },
        { provide: ToastService, useValue: toast },
      ],
    });
    fixture = TestBed.createComponent(PackSizeStepComponent);
    fixture.componentRef.setInput('lot', {
      id: 'lot-1',
      inventoryItemId: 'inv-1',
      lotNumber: 'PCM-1',
      remainingQuantity: 12,
      unit: 'plaquette',
      packStanding: 'SIZE_NEEDED',
      ...lot,
    });
    fixture.componentRef.setInput('orderUnit', 'comprimé');
    fixture.componentRef.setInput('canSet', canSet);
    converted = 0;
    fixture.componentInstance.converted.subscribe(() => converted++);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const save = (host: HTMLElement) =>
    host.querySelector<HTMLButtonElement>('[data-testid="pack-step-save"]')?.click();

  it('counts the stock in the order\u2019s unit with the size the pharmacist confirms', () => {
    const host = render({ unit: 'plaquette de 10 comprimés', unitsInPack: 10 });
    expect(fixture.componentInstance.unitsPerPack()).toBe(10);
    save(host);
    expect(money.setPackSize).toHaveBeenCalledOnceWith('inv-1', {
      unitsPerPack: 10,
      unit: 'comprimé',
      packUnit: 'plaquette de 10 comprimés',
      reason: 'PHARMACY.PACK_STEP.REASON_DEFAULT',
      alreadyInUnits: false,
    });
    expect(converted).toBe(1);
  });

  it('an empty submit marks both boxes, each with its reason, and sends nothing', () => {
    const host = render({});
    document.body.appendChild(host);
    fixture.componentInstance.reason.set('');
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="pack-step-save"]',
      alsoMarked: ['packStepUnits', 'packStepReason'],
      sent: money.setPackSize,
    });
  });

  it('puts the server\u2019s reason under the box it names', () => {
    const host = render({ unitsInPack: 10 });
    document.body.appendChild(host);
    for (const [field, id] of Object.entries({
      unitsPerPack: 'packStepUnits',
      unit: 'packStepUnits',
      reason: 'packStepReason',
    })) {
      money.setPackSize.and.returnValue(
        throwError(() => fieldErrorsResponse({ [field]: `refus ${field}` })),
      );
      save(host);
      expectFieldsMarked(fixture, { [id]: `refus ${field}` });
    }
    expect(toast.error).not.toHaveBeenCalled();
    expect(converted).toBe(0);
  });

  it('is never required by the dispense form around it', () => {
    const host = render({});
    expect(host.querySelector('[required], [aria-required="true"]')).toBeNull();
  });

  it('never guesses the size: nothing is sent until a whole number is given', () => {
    const host = render({});
    expect(fixture.componentInstance.unitsPerPack()).toBeNull();
    for (const size of [null, 0, 2.5, 10001]) {
      fixture.componentInstance.unitsPerPack.set(size);
      save(host);
    }
    fixture.detectChanges();
    expect(money.setPackSize).not.toHaveBeenCalled();
    expect(host.querySelector('#packStepUnits')?.getAttribute('aria-invalid')).toBe('true');
    // The server says when one is a pack: a box of a single vial, never a blister of tablets.
    fixture.componentInstance.unitsPerPack.set(1);
    save(host);
    expect(money.setPackSize).not.toHaveBeenCalled();
    fixture.componentRef.setInput('lot', { ...fixture.componentInstance.lot(), smallestPack: 1 });
    fixture.componentInstance.unitsPerPack.set(1);
    expect(fixture.componentInstance.sizeReads()).toBeTrue();
  });

  it('refuses text that is not a number, by the button and by Enter', () => {
    const host = render({ unitsInPack: 10 });
    const box = host.querySelector<HTMLInputElement>('#packStepUnits')!;
    Object.defineProperty(box, 'validity', { value: { badInput: true }, configurable: true });
    save(host);
    box.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', cancelable: true }));
    expect(money.setPackSize).not.toHaveBeenCalled();
    expect(box.getAttribute('aria-invalid')).toBe('true');
  });

  it('needs a reason', () => {
    const host = render({ unitsInPack: 10 });
    fixture.componentInstance.reason.set('  ');
    save(host);
    expect(money.setPackSize).not.toHaveBeenCalled();
  });

  it('Enter answers this step and never submits the form around it', () => {
    const host = render({ unitsInPack: 10 });
    const enter = new KeyboardEvent('keydown', { key: 'Enter', cancelable: true, bubbles: true });
    host.querySelector('#packStepUnits')?.dispatchEvent(enter);
    expect(enter.defaultPrevented).toBeTrue();
    expect(money.setPackSize).toHaveBeenCalledTimes(1);
  });

  it('says why the server refused, and stays open', () => {
    const host = render({ unitsInPack: 10 });
    money.setPackSize.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 400, error: { message: 'Unités en quarantaine' } }),
      ),
    );
    save(host);
    expect(toast.error).toHaveBeenCalledOnceWith('Unités en quarantaine');
    expect(converted).toBe(0);
    expect(fixture.componentInstance.saving()).toBeFalse();
  });

  it('sends a reader who may not set it to a pharmacist', () => {
    const host = render({}, false);
    expect(host.textContent).toContain('PHARMACY.PACK_STEP.ASK_PHARMACIST');
    expect(host.querySelector('input, button')).toBeNull();
    fixture.componentInstance.save();
    expect(money.setPackSize).not.toHaveBeenCalled();
  });

  it('keeps a controlled substance as received and sends to the prescriber', () => {
    const host = render({ packStanding: 'CONTROLLED' });
    expect(host.querySelector('[data-testid="pack-step-controlled"]')).not.toBeNull();
    expect(host.querySelector('input, button')).toBeNull();
  });
});
