import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
import { NurseTaskService } from '../../services/nurse-task.service';
import {
  ControlledDoseWaste,
  WitnessPickerComponent,
  wasteBlocksDose,
  wasteFields,
} from './witness-picker.component';
import { typeNotANumber, typeNumber } from '../../shared/forms/number-entry.testing';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('witness picker native design', () => {
  it('skins the existing select and preserves its original selected-user output', async () => {
    TestBed.configureTestingModule({
      imports: [WitnessPickerComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: NurseTaskService,
          useValue: {
            getAdministrationWitnessCandidates: () =>
              of([{ userId: 'cdx-witness', displayName: 'cdx Witness' }]),
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(WitnessPickerComponent);
    const emitted: (string | null)[] = [];
    fixture.componentInstance.witnessChange.subscribe((value) => emitted.push(value));
    fixture.detectChanges();
    await fixture.whenStable();
    const select = fixture.nativeElement.querySelector('select') as HTMLSelectElement;
    expect(select.classList.contains('keneya-form-control')).toBeTrue();
    expect(select.id).toBe('witness-select');
    expect(select.getAttribute('aria-describedby')).toBe('witness-select-hint');
    select.value = 'cdx-witness';
    select.dispatchEvent(new Event('change'));
    select.value = '';
    select.dispatchEvent(new Event('change'));
    expect(emitted).toEqual(['cdx-witness', null]);
  });

  /** QA R97-28: the witness confirms themselves under the list, and the nurse states what was drawn and discarded. */
  it('has the picked witness confirm with their own secret and reports the quantities typed', async () => {
    const expiresAt = new Date(Date.now() + 5 * 60_000).toISOString();
    const confirm = jasmine.createSpy('confirmAdministrationWitness').and.returnValue(
      of({
        witnessedBy: 'cdx-witness',
        displayName: 'cdx Witness',
        method: 'PASSWORD',
        confirmedAt: new Date().toISOString(),
        expiresAt,
      }),
    );
    TestBed.configureTestingModule({
      imports: [WitnessPickerComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: NurseTaskService,
          useValue: {
            getAdministrationWitnessCandidates: () =>
              of([
                {
                  userId: 'cdx-witness',
                  displayName: 'cdx Witness',
                  confirmationMethod: 'PASSWORD',
                },
              ]),
            confirmAdministrationWitness: confirm,
          },
        },
      ],
    });
    const fixture = TestBed.createComponent(WitnessPickerComponent);
    const confirmed: boolean[] = [];
    const waste: unknown[] = [];
    fixture.componentInstance.confirmedChange.subscribe((value) => confirmed.push(value));
    fixture.componentInstance.wasteChange.subscribe((value) => waste.push(value));
    fixture.detectChanges();
    await fixture.whenStable();
    const root = fixture.nativeElement as HTMLElement;
    // Nothing to confirm until a witness is picked.
    expect(root.querySelector('[data-testid="witness-confirm"]')).toBeNull();

    const select = root.querySelector('select') as HTMLSelectElement;
    select.value = 'cdx-witness';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(confirmed).toEqual([false]);
    const secret = root.querySelector('#witness-select-secret') as HTMLInputElement;
    expect(secret.type).toBe('password');
    secret.value = 's3cret';
    secret.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    (root.querySelector('[data-testid="witness-confirm-submit"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(confirm).toHaveBeenCalledOnceWith('cdx-witness', 's3cret');
    expect(confirmed).toEqual([false, true]);
    expect(root.querySelector('[data-testid="witness-confirmed"]')).not.toBeNull();

    // Another colleague (or none) has not confirmed.
    select.value = '';
    select.dispatchEvent(new Event('change'));
    expect(confirmed).toEqual([false, true, false]);

    const drawn = root.querySelector('[data-testid="witness-drawn"]') as HTMLInputElement;
    drawn.value = '1';
    drawn.dispatchEvent(new Event('input'));
    const discarded = root.querySelector(
      '[data-testid="witness-waste-quantity"]',
    ) as HTMLInputElement;
    discarded.value = '0.5';
    discarded.dispatchEvent(new Event('input'));
    expect(waste[waste.length - 1]).toEqual({
      quantityDrawn: 1,
      wasteQuantity: 0.5,
      invalid: false,
    });
    expect(wasteFields({ quantityDrawn: null, wasteQuantity: null, invalid: false })).toEqual({});
    expect(wasteFields({ quantityDrawn: 1, wasteQuantity: 0.5, invalid: false })).toEqual({
      quantityDrawn: 1,
      wasteQuantity: 0.5,
    });
  });

  /**
   * Review of #1638: "1e" in a number field reads as an empty value; only `validity.badInput` tells it from
   * a field left empty. It is reported as invalid, shown, and never as "nothing typed".
   */
  it('reports a quantity that is not a number as invalid, not as nothing typed', async () => {
    TestBed.configureTestingModule({
      imports: [WitnessPickerComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: NurseTaskService,
          useValue: { getAdministrationWitnessCandidates: () => of([]) },
        },
      ],
    });
    const fixture = TestBed.createComponent(WitnessPickerComponent);
    const waste: ControlledDoseWaste[] = [];
    fixture.componentInstance.wasteChange.subscribe((value) => waste.push(value));
    fixture.detectChanges();
    await fixture.whenStable();
    const root = fixture.nativeElement as HTMLElement;
    const drawn = root.querySelector('[data-testid="witness-drawn"]') as HTMLInputElement;

    typeNotANumber(drawn);
    fixture.detectChanges();
    expect(waste[waste.length - 1]).toEqual({
      quantityDrawn: null,
      wasteQuantity: null,
      invalid: true,
    });
    expect(wasteBlocksDose(waste[waste.length - 1])).toBeTrue();
    expect(drawn.getAttribute('aria-invalid')).toBe('true');
    // QA R110: one message, under the field, from the shared check (NumberEntryDirective) once the nurse
    // leaves it; the picker adds no second one of its own.
    drawn.dispatchEvent(new FocusEvent('focusout'));
    expect(root.querySelector(`#${drawn.id}-invalid-msg`)?.textContent).toBe(
      'COMMON.NUMBER_INVALID',
    );
    expect(root.querySelectorAll('[role="alert"]').length).toBe(1);

    typeNumber(drawn, '1');
    fixture.detectChanges();
    expect(waste[waste.length - 1]).toEqual({
      quantityDrawn: 1,
      wasteQuantity: null,
      invalid: false,
    });
    expect(wasteBlocksDose(waste[waste.length - 1])).toBeFalse();
    expect(root.querySelector(`#${drawn.id}-invalid-msg`)).toBeNull();
    expect(wasteBlocksDose(null)).toBeFalse();
  });
});
