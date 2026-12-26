import { Component } from '@angular/core';
import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { FormsModule } from '@angular/forms';
import { TranslateService } from '@ngx-translate/core';

import {
  holdsUnreadableNumber,
  installNumberEntryCheck,
  invalidNumberInputs,
  clearUnreadableNumber,
  markUnreadableNumber,
  injectUnreadableNumberCheck,
  NUMBER_REFUSAL,
  unreadableNumberRefusals,
  withUnreadableNumbers,
} from './number-entry';
import { SubmitGuardDirective, isBlank } from './submit-guard.directive';
import { refuseFields } from './invalid-fields';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const MESSAGE = 'Saisissez un nombre valide, par exemple 37.';

/**
 * Types `text` into a number field through the browser's own editing path,
 * as a keyboard does. Firefox and Safari accept any character there and
 * Chrome accepts "e", "+" and "-": "1e" is unreadable in every engine, and
 * the field then reports an empty value with `validity.badInput`.
 */
function typeInto(field: HTMLInputElement, text: string): void {
  field.focus();
  field.select();
  document.execCommand('insertText', false, text);
}

/** Leaves a field the way a reader does (Tab, a click elsewhere). */
function leave(field: HTMLInputElement): void {
  field.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));
}

describe('number entry: text the browser cannot read as a number', () => {
  let uninstall: () => void;
  let host: HTMLElement;
  let field: HTMLInputElement;

  // Installed once on the document, as app.config does; each test uses its own field.
  beforeAll(() => (uninstall = installNumberEntryCheck(document, () => MESSAGE)));
  afterAll(() => uninstall());

  beforeEach(() => {
    host = document.createElement('div');
    host.innerHTML = '<label for="temp">Température</label><input id="temp" type="number">';
    document.body.appendChild(host);
    field = host.querySelector('input')!;
  });

  afterEach(() => host.remove());

  it('reads "1e" as an empty value that is not a blank field', () => {
    typeInto(field, '1e');
    expect(field.value).toBe('');
    expect(holdsUnreadableNumber(field)).toBeTrue();
    expect(isBlank(field)).toBeFalse();
    expect(invalidNumberInputs(host)).toEqual([field]);
  });

  it('marks the field when the reader leaves it, and names the message', () => {
    typeInto(field, '1e');
    leave(field);
    const msg = host.querySelector('#temp-invalid-msg');
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(msg?.textContent).toBe(MESSAGE);
    expect(msg?.getAttribute('role')).toBe('alert');
    expect(field.getAttribute('aria-describedby')).toBe('temp-invalid-msg');
  });

  it('removes its mark once the text is a number, or the field is emptied', () => {
    typeInto(field, '1e');
    leave(field);
    typeInto(field, '37.5');
    expect(field.value).toBe('37.5');
    expect(field.hasAttribute('aria-invalid')).toBeFalse();
    expect(host.querySelector('#temp-invalid-msg')).toBeNull();
    expect(field.hasAttribute('aria-describedby')).toBeFalse();

    typeInto(field, '1e');
    leave(field);
    field.select();
    document.execCommand('delete');
    expect(field.hasAttribute('aria-invalid')).toBeFalse();
  });

  it('leaves a readable number and a mark a form set itself alone', () => {
    typeInto(field, '37.5');
    leave(field);
    expect(field.hasAttribute('aria-invalid')).toBeFalse();
    field.setAttribute('aria-invalid', 'true');
    leave(field);
    expect(field.getAttribute('aria-invalid')).toBe('true');
  });

  it('gives a field without an id one, so its message can be named', () => {
    const bare = document.createElement('input');
    bare.type = 'number';
    host.appendChild(bare);
    markUnreadableNumber(bare, MESSAGE);
    expect(bare.id).not.toBe('');
    expect(bare.getAttribute('aria-describedby')).toBe(`${bare.id}-invalid-msg`);
  });
});

@Component({
  standalone: true,
  imports: [FormsModule, SubmitGuardDirective],
  template: `
    <form (ngSubmit)="sent = sent + 1">
      <label for="hr">Fréquence cardiaque</label>
      <input id="hr" name="hr" type="number" [(ngModel)]="hr" />
      <label for="weight">Poids</label>
      <input id="weight" name="weight" type="number" [(ngModel)]="weight" />
      <button id="save" type="submit" appSubmitGuard>Enregistrer</button>
    </form>
  `,
})
class VitalsHostComponent {
  hr: number | null = null;
  weight: number | null = null;
  sent = 0;
}

describe('SubmitGuardDirective: a number field holding unreadable text', () => {
  let fixture: ComponentFixture<VitalsHostComponent>;
  let el: HTMLElement;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [VitalsHostComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { COMMON: { NUMBER_INVALID: MESSAGE } });
    translate.use('fr');
    fixture = TestBed.createComponent(VitalsHostComponent);
    fixture.detectChanges();
    el = fixture.nativeElement as HTMLElement;
    document.body.appendChild(el);
  });

  afterEach(() => el.remove());

  it('is refused on its field and nothing is sent; a corrected value is sent', fakeAsync(() => {
    const hr = el.querySelector<HTMLInputElement>('#hr')!;
    const weight = el.querySelector<HTMLInputElement>('#weight')!;
    typeInto(hr, '88');
    typeInto(weight, '1e');
    fixture.detectChanges();
    el.querySelector<HTMLButtonElement>('#save')!.click();
    fixture.detectChanges();
    tick();
    expect(fixture.componentInstance.sent).toBe(0);
    expect(weight.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#weight-invalid-msg')?.textContent).toBe(MESSAGE);
    expect(el.querySelector('#save-invalid-msg')?.textContent).toBe(MESSAGE);
    expect(document.activeElement).toBe(weight);

    typeInto(weight, '70.5');
    fixture.detectChanges();
    el.querySelector<HTMLButtonElement>('#save')!.click();
    fixture.detectChanges();
    tick();
    expect(fixture.componentInstance.sent).toBe(1);
    expect(weight.value).toBe('70.5');
    expect(el.querySelector('#save-invalid-msg')).toBeNull();
  }));
});

describe('withUnreadableNumbers: a save that refuses field by field (QA D1342)', () => {
  let host: HTMLElement;

  beforeEach(() => {
    host = document.createElement('div');
    host.innerHTML =
      '<input id="amt" type="number"><input id="ref" type="text"><input id="other" type="number">';
    document.body.appendChild(host);
  });

  afterEach(() => host.remove());

  it("refuses an unreadable field among its own, in place of the save's reason, in their order", () => {
    typeInto(host.querySelector<HTMLInputElement>('#amt')!, '1e');
    // Another screen's field is not this save's to refuse.
    typeInto(host.querySelector<HTMLInputElement>('#other')!, '1e');
    const own = [
      { id: 'ref', message: 'Référence requise' },
      { id: 'amt', message: 'Saisissez un montant' },
    ];
    expect(withUnreadableNumbers(host, ['amt', 'ref'], own, MESSAGE)).toEqual([
      { id: 'amt', message: MESSAGE, code: NUMBER_REFUSAL },
      { id: 'ref', message: 'Référence requise' },
    ]);
    expect(unreadableNumberRefusals(host, ['amt', 'ref'], MESSAGE)).toEqual([
      { id: 'amt', message: MESSAGE, code: NUMBER_REFUSAL },
    ]);
  });

  it("keeps the save's refusals as they are when every number is readable", () => {
    typeInto(host.querySelector<HTMLInputElement>('#amt')!, '1500');
    const own = [{ id: 'ref', message: 'Référence requise' }];
    expect(withUnreadableNumbers(host, ['amt', 'ref'], own, MESSAGE)).toEqual(own);
  });
});

@Component({
  standalone: true,
  imports: [FormsModule],
  template: `
    <input id="item-qty" name="itemQty" type="number" [(ngModel)]="itemQty" />
    <input id="lot-qty" name="lotQty" type="number" [(ngModel)]="lotQty" />
    <button id="save-lot" type="button" (click)="saveLot()">Enregistrer le lot</button>
  `,
})
class LotSaveHostComponent {
  itemQty: number | null = null;
  lotQty: number | null = null;
  saved = 0;
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();

  saveLot(): void {
    if (this.refuseUnreadableNumbers(['lot-qty'])) return;
    this.saved++;
  }
}

describe('injectUnreadableNumberCheck: a save that is no guarded submit', () => {
  it("refuses its own unreadable field, marks and focuses it, and ignores the others'", () => {
    TestBed.configureTestingModule({
      imports: [LotSaveHostComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { COMMON: { NUMBER_INVALID: MESSAGE } });
    translate.use('fr');
    const fixture = TestBed.createComponent(LotSaveHostComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    document.body.appendChild(el);
    const lot = el.querySelector<HTMLInputElement>('#lot-qty')!;
    typeInto(lot, '1e');
    el.querySelector<HTMLButtonElement>('#save-lot')!.click();
    expect(fixture.componentInstance.saved).toBe(0);
    expect(lot.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#lot-qty-invalid-msg')?.textContent).toBe(MESSAGE);
    expect(document.activeElement).toBe(lot);

    typeInto(lot, '12');
    typeInto(el.querySelector<HTMLInputElement>('#item-qty')!, '1e');
    el.querySelector<HTMLButtonElement>('#save-lot')!.click();
    expect(fixture.componentInstance.saved).toBe(1);
    el.remove();
  });
});

@Component({
  standalone: true,
  imports: [FormsModule, SubmitGuardDirective],
  template: `
    <form (ngSubmit)="itemSaved = itemSaved + 1">
      <input id="item-qty" name="itemQty" type="number" [(ngModel)]="itemQty" />
      <div class="lot-row" data-submit-scope>
        <input id="draft-lot-qty" name="lotQty" type="number" [(ngModel)]="lotQty" />
        <button id="add-lot" type="button" appSubmitGuard (click)="lotSaved = lotSaved + 1">
          Ajouter le lot
        </button>
      </div>
      <button id="save-item" type="submit" appSubmitGuard>Enregistrer</button>
    </form>
  `,
})
class ItemWithLotRowHostComponent {
  itemQty: number | null = null;
  lotQty: number | null = null;
  itemSaved = 0;
  lotSaved = 0;
}

describe('SubmitGuardDirective: each Save of one form reads the number fields it sends', () => {
  let fixture: ComponentFixture<ItemWithLotRowHostComponent>;
  let el: HTMLElement;
  const click = (id: string) => {
    el.querySelector<HTMLButtonElement>(`#${id}`)!.click();
    fixture.detectChanges();
    tick();
  };

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [ItemWithLotRowHostComponent, TranslateTestingModule.forRoot()],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { COMMON: { NUMBER_INVALID: MESSAGE } });
    translate.use('fr');
    fixture = TestBed.createComponent(ItemWithLotRowHostComponent);
    fixture.detectChanges();
    el = fixture.nativeElement as HTMLElement;
    document.body.appendChild(el);
  });

  afterEach(() => el.remove());

  it("a bad draft lot quantity blocks the lot's own Save, not the item's", fakeAsync(() => {
    typeInto(el.querySelector<HTMLInputElement>('#item-qty')!, '12');
    typeInto(el.querySelector<HTMLInputElement>('#draft-lot-qty')!, '1e');
    fixture.detectChanges();
    click('add-lot');
    expect(fixture.componentInstance.lotSaved).toBe(0);
    expect(el.querySelector('#draft-lot-qty')?.getAttribute('aria-invalid')).toBe('true');
    click('save-item');
    expect(fixture.componentInstance.itemSaved).toBe(1);
  }));

  it("a bad item quantity blocks the item's Save, not the lot's", fakeAsync(() => {
    typeInto(el.querySelector<HTMLInputElement>('#item-qty')!, '1e');
    typeInto(el.querySelector<HTMLInputElement>('#draft-lot-qty')!, '5');
    fixture.detectChanges();
    click('save-item');
    expect(fixture.componentInstance.itemSaved).toBe(0);
    expect(el.querySelector('#item-qty')?.getAttribute('aria-invalid')).toBe('true');
    click('add-lot');
    expect(fixture.componentInstance.lotSaved).toBe(1);
  }));
});

describe("number entry: another check's mark on the same field", () => {
  let host: HTMLElement;

  beforeEach(() => {
    host = document.createElement('div');
    host.innerHTML = '<input id="t" type="number">';
    document.body.appendChild(host);
  });

  afterEach(() => host.remove());

  it('a range error shown before the text became unreadable is put back, not wiped, when it clears', () => {
    const field = host.querySelector<HTMLInputElement>('#t')!;
    refuseFields(host, [{ id: 't', message: 'Entre 30 et 45 °C' }], ['t']);
    expect(field.getAttribute('aria-invalid')).toBe('true');

    markUnreadableNumber(field, MESSAGE);
    expect(host.querySelector('#t-invalid-msg')?.textContent).toBe(MESSAGE);

    clearUnreadableNumber(field);
    expect(host.querySelector('#t-invalid-msg')?.textContent).toBe('Entre 30 et 45 °C');
    expect(field.getAttribute('aria-invalid')).toBe('true');
    expect(field.getAttribute('aria-describedby')).toContain('t-invalid-msg');
  });

  describe('#1728 review: a Save that refused the field while the reader was still in it', () => {
    let uninstall: () => void;
    beforeEach(() => (uninstall = installNumberEntryCheck(document, () => MESSAGE)));
    afterEach(() => uninstall());

    const refuseWhileFocused = (field: HTMLInputElement) => {
      typeInto(field, '1e');
      refuseFields(host, withUnreadableNumbers(host, ['t'], [], MESSAGE), ['t']);
      expect(document.activeElement).toBe(field);
      leave(field);
      field.blur();
    };

    it('takes the message away once the number is corrected', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      refuseWhileFocused(field);
      typeInto(field, '42');
      expect(host.querySelector('#t-invalid-msg')).toBeNull();
      expect(field.hasAttribute('aria-invalid')).toBeFalse();
    });

    it('takes the message away once the field is emptied', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      refuseWhileFocused(field);
      field.focus();
      field.select();
      document.execCommand('delete');
      expect(field.value).toBe('');
      expect(host.querySelector('#t-invalid-msg')).toBeNull();
      expect(field.hasAttribute('aria-invalid')).toBeFalse();
      expect(field.hasAttribute('aria-describedby')).toBeFalse();
    });

    it('also when the reader corrects it without leaving the field first', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      typeInto(field, '1e');
      refuseFields(host, withUnreadableNumbers(host, ['t'], [], MESSAGE), ['t']);
      field.select();
      document.execCommand('delete');
      expect(host.querySelector('#t-invalid-msg')).toBeNull();
      expect(field.hasAttribute('aria-invalid')).toBeFalse();
    });
  });

  describe('#1728 review: the refusal is owned by its code, not by its translated text', () => {
    const FRENCH = 'Saisissez un nombre.';
    const ENGLISH = 'Enter a number.';
    let current = FRENCH;
    let uninstall: () => void;
    beforeEach(() => {
      current = FRENCH;
      uninstall = installNumberEntryCheck(document, () => current);
    });
    afterEach(() => uninstall());

    it('a language change between the refusal and the correction still lets the correction lift it', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      typeInto(field, '1e');
      refuseFields(host, withUnreadableNumbers(host, ['t'], [], current), ['t']);
      expect(host.querySelector('#t-invalid-msg')?.getAttribute('data-refusal')).toBe(
        NUMBER_REFUSAL,
      );
      current = ENGLISH;
      // Emptied (no value, so the refusal's own "clears when filled" leaves it to this check).
      field.select();
      document.execCommand('delete');
      expect(field.value).toBe('');
      expect(host.querySelector('#t-invalid-msg')).toBeNull();
      expect(field.hasAttribute('aria-invalid')).toBeFalse();
    });

    it("this check's mark written in one language is lifted after a change to another", () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      typeInto(field, '1e');
      leave(field);
      expect(host.querySelector('#t-invalid-msg')?.textContent).toBe(FRENCH);
      current = ENGLISH;
      typeInto(field, '42');
      expect(host.querySelector('#t-invalid-msg')).toBeNull();
      expect(field.hasAttribute('aria-invalid')).toBeFalse();
    });

    it('a newer, different refusal shown since is not removed when the number is corrected', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      markUnreadableNumber(field, FRENCH);
      refuseFields(host, [{ id: 't', message: 'Entre 30 et 45 °C' }], ['t']);
      expect(host.querySelector('#t-invalid-msg')?.hasAttribute('data-refusal')).toBeFalse();

      clearUnreadableNumber(field, true);

      expect(host.querySelector('#t-invalid-msg')?.textContent).toBe('Entre 30 et 45 °C');
      expect(field.getAttribute('aria-invalid')).toBe('true');
      expect(field.getAttribute('aria-describedby')).toContain('t-invalid-msg');
    });

    it('a text that only reads like the refusal (another reason, same words) is not lifted as it', () => {
      const field = host.querySelector<HTMLInputElement>('#t')!;
      refuseFields(host, [{ id: 't', message: FRENCH }], ['t']);
      clearUnreadableNumber(field, true);
      expect(host.querySelector('#t-invalid-msg')?.textContent).toBe(FRENCH);
      expect(field.getAttribute('aria-invalid')).toBe('true');
    });
  });

  it('its own mark alone goes entirely', () => {
    const field = host.querySelector<HTMLInputElement>('#t')!;
    markUnreadableNumber(field, MESSAGE);
    clearUnreadableNumber(field);
    expect(host.querySelector('#t-invalid-msg')).toBeNull();
    expect(field.hasAttribute('aria-invalid')).toBeFalse();
    expect(field.hasAttribute('aria-describedby')).toBeFalse();
  });
});

describe('injectUnreadableNumberCheck: a component built outside a template', () => {
  it('works without an element (nothing to read) instead of throwing', () => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    const check = TestBed.runInInjectionContext(() => injectUnreadableNumberCheck());
    expect(check()).toBeFalse();
    expect(check(['any'])).toBeFalse();
  });
});
