import { TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { ToastService } from '../../core/toast.service';
import { WardStockService } from '../../services/ward-stock.service';
import { WardStockComponent } from './ward-stock';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA D2681 (r65 to r82): the nurse reads the ward store and records what the ward takes off it. */
describe('WardStockComponent (QA D2681)', () => {
  let api: jasmine.SpyObj<WardStockService>;

  function render(stores = [{ id: 'w-1', name: 'Réserve médecine' }]) {
    api = jasmine.createSpyObj<WardStockService>('WardStockService', ['stores', 'items', 'draw']);
    api.stores.and.returnValue(of(stores));
    api.items.and.returnValue(
      of([
        {
          inventoryItemId: 'i-zinc',
          medicationName: 'Zinc 20 mg',
          unit: 'comprimé',
          quantityOnHand: 30,
          controlled: false,
        },
        {
          inventoryItemId: 'i-mor',
          medicationName: 'Morphine 10 mg',
          unit: 'ampoule',
          quantityOnHand: 4,
          controlled: true,
        },
      ]),
    );
    TestBed.configureTestingModule({
      imports: [WardStockComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: WardStockService, useValue: api },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
      ],
    });
    const fixture = TestBed.createComponent(WardStockComponent);
    fixture.detectChanges();
    return fixture;
  }

  it('loads the ward store and shows its shelf; a controlled medicine is never offered to take', () => {
    const fixture = render();
    const el = fixture.nativeElement as HTMLElement;
    expect(api.items).toHaveBeenCalledWith('w-1');
    expect(el.querySelector('[data-testid="ward-item-i-zinc"]')?.textContent).toContain('Zinc');
    expect(el.querySelector('[data-testid="ward-draw-i-zinc"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="ward-draw-i-mor"]')).toBeNull();
    expect(el.querySelector('[data-testid="ward-item-i-mor"]')?.textContent).toContain(
      'WARD_STOCK.CONTROLLED',
    );
  });

  it('says how a ward store is made when the hospital has none', () => {
    const fixture = render([]);
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="ward-stock-no-store"]')).not.toBeNull();
    expect(api.items).not.toHaveBeenCalled();
  });

  it('a draw pressed empty marks its fields and sends nothing; whole units only; then it is sent', () => {
    const fixture = render();
    document.body.appendChild(fixture.nativeElement);
    const c = fixture.componentInstance;
    c.openDraw(c.items()[0]);
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="ward-draw-submit"]',
      sent: api.draw,
    });

    const el = fixture.nativeElement as HTMLElement;
    c.drawQuantity = 1.5;
    c.drawReason = 'tour du matin';
    c.submitDraw();
    expect(api.draw).not.toHaveBeenCalled();
    expect(el.querySelector('#drawQuantity')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#drawReason')?.getAttribute('aria-invalid')).not.toBe('true');

    api.draw.and.returnValue(
      of({
        inventoryItemId: 'i-zinc',
        medicationName: 'Zinc 20 mg',
        unit: 'comprimé',
        quantity: 2,
        quantityOnHand: 28,
        lots: [],
      }),
    );
    c.drawQuantity = 2;
    c.drawReason = ' tour du matin, lit 4 ';
    c.submitDraw();
    expect(api.draw).toHaveBeenCalledWith('w-1', {
      inventoryItemId: 'i-zinc',
      quantity: 2,
      reason: 'tour du matin, lit 4',
    });
    expect(c.drawing()).toBeNull();
    expect(c.lastDraw()?.quantityOnHand).toBe(28);
    expect(api.items).toHaveBeenCalledTimes(2);
    fixture.nativeElement.remove();
  });

  it('a field the server names is marked with its reason', () => {
    const fixture = render();
    document.body.appendChild(fixture.nativeElement);
    const c = fixture.componentInstance;
    c.openDraw(c.items()[0]);
    fixture.detectChanges();
    c.drawQuantity = 2;
    c.drawReason = 'tour';
    api.draw.and.returnValue(
      throwError(() => fieldErrorsResponse({ reason: 'Le motif fait au plus 300 caractères.' })),
    );
    c.submitDraw();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { drawReason: 'Le motif fait au plus 300 caractères.' });
    fixture.nativeElement.remove();
  });

  it('shows the server refusal on the form', () => {
    const fixture = render();
    const c = fixture.componentInstance;
    c.openDraw(c.items()[0]);
    c.drawQuantity = 99;
    c.drawReason = 'tour';
    api.draw.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          message: 'Le stock de service ne contient que 30 comprimés de ce médicament non périmé.',
        },
      })),
    );
    c.submitDraw();
    expect(c.drawError()).toContain('30 comprimés');
    expect(c.drawing()).not.toBeNull();
  });
});
