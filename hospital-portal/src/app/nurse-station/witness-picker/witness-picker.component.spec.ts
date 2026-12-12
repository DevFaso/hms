import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';
import { of } from 'rxjs';
import { NurseTaskService } from '../../services/nurse-task.service';
import { WitnessPickerComponent, wasteFields } from './witness-picker.component';

describe('witness picker native design', () => {
  it('skins the existing select and preserves its original selected-user output', async () => {
    TestBed.configureTestingModule({
      imports: [WitnessPickerComponent, TranslateModule.forRoot()],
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
      imports: [WitnessPickerComponent, TranslateModule.forRoot()],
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
    expect(waste[waste.length - 1]).toEqual({ quantityDrawn: 1, wasteQuantity: 0.5 });
    expect(wasteFields({ quantityDrawn: null, wasteQuantity: null })).toEqual({});
    expect(wasteFields({ quantityDrawn: 1, wasteQuantity: 0.5 })).toEqual({
      quantityDrawn: 1,
      wasteQuantity: 0.5,
    });
  });
});
