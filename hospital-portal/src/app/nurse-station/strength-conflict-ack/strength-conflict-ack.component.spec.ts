import { TestBed } from '@angular/core/testing';

import {
  StrengthConflictAckComponent,
  StrengthConflictAnswer,
  isOneStrength,
  strengthChangedRefusal,
  strengthConflictFields,
  strengthConflictGap,
  strengthConflictHeld,
  strengthConflictRefusal,
  strengthConflictShownBy,
} from './strength-conflict-ack.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('strength conflict at the bedside', () => {
  it('takes the strength given only when the whole text is one strength', () => {
    for (const one of [
      '500 mg',
      ' 500 mg ',
      '0,5 g',
      '500/125 mg',
      '500 mg + 125 mg',
      '500 mg/125 mg',
      '1 g/125 mg',
      '62,5 mg',
      '5 mg/g',
      '120 mg/5 mL',
      '10 mg/ml',
      '100 µg',
      '2 %',
      '1 000 mg',
      '1\u00a0000 mg',
      '100 000 UI',
    ]) {
      expect(isOneStrength(one)).withContext(one).toBeTrue();
    }
    // A measure the server does not know, a word before or after, two strengths, a zero, nothing.
    for (const not of [
      '5 mg/drop',
      '5 mg/goutte',
      '5 mg/kg',
      'pas 500 mg',
      'Awa 500 mg',
      '500 mg Doliprane',
      '500 mg environ',
      '500 mg 250 mg',
      '500 mg ou 1 g',
      '500 mg x 2',
      '500 mg/5 ml/h',
      '0 mg',
      '0/125 mg',
      '1.000 mg',
      '2,500 mg',
      '62,500 mg',
      // Three decimals then more: still a number the server reads two ways.
      '1.2345 mg',
      '1,2500 mg',
      '500 mg/400 UI',
      '500 mg + 400 UI',
      // Per nothing, and an amount "per" a larger mass, which reads two ways.
      '500 mg/0 ml',
      '120 mg/0 ml',
      '5 mg/0 g',
      '5 mg/1 g',
      '5 mg / 1 g',
      '5 µg/1 mg',
      '5 mcg/1 g',
      '125 mg/1 g',
      '5 mg/mg',
      '5 mg/1 kg',
      '500',
      'mg',
      '',
      null,
    ]) {
      expect(isOneStrength(not)).withContext(String(not)).toBeFalse();
    }
  });

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [StrengthConflictAckComponent, TranslateTestingModule.forRoot()],
    });
  });

  function shown(controlled: boolean) {
    const fixture = TestBed.createComponent(StrengthConflictAckComponent);
    fixture.componentRef.setInput('inputId', 'dose-strength');
    fixture.componentRef.setInput('strengthInName', '1000 mg');
    fixture.componentRef.setInput('strengthOfCatalogItem', '500 mg');
    fixture.componentRef.setInput('controlled', controlled);
    fixture.detectChanges();
    return fixture;
  }

  it('warns, and asks for the strength given and the reason, each under its own label', () => {
    const fixture = shown(false);
    const host = fixture.nativeElement as HTMLElement;
    const answers: StrengthConflictAnswer[] = [];
    fixture.componentInstance.answerChange.subscribe((answer) => answers.push(answer));

    expect(
      host.querySelector('[data-testid="strength-conflict-warning"]')?.getAttribute('role'),
    ).toBe('alert');
    const given = host.querySelector<HTMLInputElement>('#dose-strength-given')!;
    const reason = host.querySelector<HTMLTextAreaElement>('#dose-strength-reason')!;
    expect(host.querySelector('label[for="dose-strength-given"]')).not.toBeNull();
    expect(host.querySelector('label[for="dose-strength-reason"]')).not.toBeNull();
    expect(given.getAttribute('data-server-field')).toBe('strengthGiven');
    expect(reason.getAttribute('data-server-field')).toBe('strengthConflictReason');

    given.value = '500 mg';
    given.dispatchEvent(new Event('input'));
    // The parent holds the answer and hands it back: the block keeps nothing of its own.
    fixture.componentRef.setInput('answer', answers.at(-1));
    fixture.detectChanges();
    reason.value = 'Seuls des comprimés de 500 mg';
    reason.dispatchEvent(new Event('input'));

    expect(answers.at(-1)).toEqual({
      strengthGiven: '500 mg',
      reason: 'Seuls des comprimés de 500 mg',
    });
  });

  it('shows exactly the answer its parent holds, also when the block is made again', () => {
    const fixture = shown(false);
    fixture.componentRef.setInput('answer', {
      strengthGiven: '250 mg',
      reason: 'Motif déjà saisi',
    });
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(host.querySelector<HTMLInputElement>('#dose-strength-given')!.value).toBe('250 mg');
    expect(host.querySelector<HTMLTextAreaElement>('#dose-strength-reason')!.value).toBe(
      'Motif déjà saisi',
    );

    fixture.componentRef.setInput('answer', null);
    fixture.detectChanges();
    expect(host.querySelector<HTMLInputElement>('#dose-strength-given')!.value).toBe('');
    expect(host.querySelector<HTMLTextAreaElement>('#dose-strength-reason')!.value).toBe('');
  });

  it('a conflict first seen in the server refusal shows its words, and the two fields', () => {
    const fixture = TestBed.createComponent(StrengthConflictAckComponent);
    fixture.componentRef.setInput('inputId', 'dose-strength');
    fixture.componentRef.setInput('serverMessage', 'Le nom indique 1000 mg et l’article 500 mg.');
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(host.querySelector('[data-testid="strength-conflict-refusal"]')?.textContent).toContain(
      '1000 mg',
    );
    expect(host.querySelector('[data-testid="strength-conflict-given"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="strength-conflict-reason"]')).not.toBeNull();
  });

  it('reads the server refusal of a strength conflict, and no other refusal', () => {
    const refusal = (status: number, error: unknown) => ({ status, error });
    expect(
      strengthConflictRefusal(
        refusal(400, { fieldErrors: { strengthConflictReason: ' Le nom indique 1000 mg. ' } }),
      ),
    ).toBe('Le nom indique 1000 mg.');
    expect(
      strengthConflictRefusal(
        refusal(400, { field: 'strengthGiven', message: 'Indiquez le dosage.' }),
      ),
    ).toBe('Indiquez le dosage.');
    expect(
      strengthConflictRefusal(refusal(400, { fieldErrors: { earlyDoseReason: 'x' } })),
    ).toBeNull();
    expect(
      strengthConflictRefusal(refusal(409, { fieldErrors: { strengthGiven: 'x' } })),
    ).toBeNull();
    expect(strengthConflictRefusal(null)).toBeNull();
  });

  it('a controlled medicine gets one more line of warning, and the same two fields', () => {
    const host = shown(true).nativeElement as HTMLElement;

    expect(host.querySelector('[data-testid="strength-conflict-controlled"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="strength-conflict-given"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="strength-conflict-reason"]')).not.toBeNull();
    expect(
      shown(false).nativeElement.querySelector('[data-testid="strength-conflict-controlled"]'),
    ).toBeNull();
  });

  it('says what holds a given dose, in the order the server refuses it', () => {
    const shown = {
      strengthInName: '1000 mg',
      strengthOfCatalogItem: '500 mg',
      strengthInNameToken: '1000 mg',
      strengthOfCatalogItemToken: '500 mg',
    };
    const order = { strengthConflict: true, ...shown };
    expect(strengthConflictGap({ strengthConflict: false }, null)).toBeNull();
    expect(strengthConflictGap(null, null)).toBeNull();
    // Owner decision 2026-12-24: a controlled medicine is asked the same, never held outright.
    expect(strengthConflictGap({ ...order, controlledSubstance: true }, null)).toBe(
      'STRENGTH_GIVEN',
    );
    expect(
      strengthConflictGap(
        { ...order, controlledSubstance: true },
        { strengthGiven: '10 mg', reason: 'Une raison assez longue', shown },
      ),
    ).toBeNull();
    expect(strengthConflictGap(order, null)).toBe('STRENGTH_GIVEN');
    expect(
      strengthConflictGap(order, { strengthGiven: '  ', reason: 'Une raison assez longue', shown }),
    ).toBe('STRENGTH_GIVEN');
    // A strength is an amount and its unit, as the server reads it: words alone are not one.
    for (const notAStrength of ['deux comprimés', '500', 'mg', 'Awa Fictive']) {
      expect(
        strengthConflictGap(order, {
          strengthGiven: notAStrength,
          reason: 'Une raison assez longue',
          shown,
        }),
      ).toBe('STRENGTH_GIVEN');
    }
    expect(
      strengthConflictGap(order, {
        strengthGiven: '120 mg/5 mL',
        reason: 'Une raison assez longue',
        shown,
      }),
    ).toBeNull();
    // Ten characters that are not spaces, as the server counts them.
    expect(
      strengthConflictGap(order, { strengthGiven: '500 mg', reason: 'a b c d e', shown }),
    ).toBe('STRENGTH_REASON');
    expect(
      strengthConflictGap(order, { strengthGiven: '500 mg', reason: 'abcde fghij', shown }),
    ).toBeNull();
    // No pair to answer yet (the order is being read again): nothing else is asked first.
    expect(strengthConflictGap({ strengthConflict: true }, null)).toBe('STRENGTH_PAIR');
    expect(
      strengthConflictGap({ strengthConflict: true }, { strengthGiven: ' ', reason: '' }),
    ).toBe('STRENGTH_PAIR');
    // Text typed with no pair is never given the pair of the row afterwards.
    expect(strengthConflictGap(order, { strengthGiven: '500 mg', reason: 'abcde fghij' })).toBe(
      'STRENGTH_PAIR',
    );
  });

  describe('the answer is to the pair the nurse was shown', () => {
    const pair = {
      strengthInName: '1 000 mg',
      strengthOfCatalogItem: '500 mg',
      strengthInNameToken: '1000 mg',
      strengthOfCatalogItemToken: '500 mg',
    };

    function shownWithPair() {
      const fixture = TestBed.createComponent(StrengthConflictAckComponent);
      fixture.componentRef.setInput('inputId', 'dose-strength');
      for (const [name, value] of Object.entries(pair)) fixture.componentRef.setInput(name, value);
      fixture.detectChanges();
      return fixture;
    }

    it('the answer carries the pair shown when it was begun, and keeps it', () => {
      const fixture = shownWithPair();
      const host = fixture.nativeElement as HTMLElement;
      const answers: StrengthConflictAnswer[] = [];
      fixture.componentInstance.answerChange.subscribe((answer) => answers.push(answer));
      const given = host.querySelector<HTMLInputElement>('#dose-strength-given')!;

      given.value = '500 mg';
      given.dispatchEvent(new Event('input'));
      expect(answers.at(-1)).toEqual({ strengthGiven: '500 mg', reason: '', shown: pair });

      // The block is handed another pair while the answer is being typed: the answer keeps its own.
      fixture.componentRef.setInput('answer', answers.at(-1));
      fixture.componentRef.setInput('strengthOfCatalogItemToken', '250 mg');
      fixture.detectChanges();
      given.value = '500 mg ';
      given.dispatchEvent(new Event('input'));
      expect(answers.at(-1)?.shown).toEqual(pair);

      // Emptied, the answer is begun again, to the pair shown then.
      fixture.componentRef.setInput('answer', { strengthGiven: '', reason: ' ', shown: pair });
      fixture.detectChanges();
      given.value = '2';
      given.dispatchEvent(new Event('input'));
      expect(answers.at(-1)?.shown?.strengthOfCatalogItemToken).toBe('250 mg');
    });

    it('nothing is typed until the pair is on the screen, and text typed with none never gets one', () => {
      const fixture = TestBed.createComponent(StrengthConflictAckComponent);
      fixture.componentRef.setInput('inputId', 'dose-strength');
      fixture.componentRef.setInput('serverMessage', 'Le nom indique 1000 mg, l’article 500 mg.');
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      const given = host.querySelector<HTMLInputElement>('#dose-strength-given')!;
      const reason = host.querySelector<HTMLTextAreaElement>('#dose-strength-reason')!;
      const answers: StrengthConflictAnswer[] = [];
      fixture.componentInstance.answerChange.subscribe((answer) => answers.push(answer));

      // The conflict is known from the refusal only: the order is being read again.
      expect(given.disabled).toBeTrue();
      expect(reason.disabled).toBeTrue();
      expect(host.querySelector('[data-testid="strength-conflict-reading"]')).not.toBeNull();

      // The pair arrives: it is shown, and the answer begun now is to it.
      for (const [name, value] of Object.entries(pair)) fixture.componentRef.setInput(name, value);
      fixture.detectChanges();
      expect(given.disabled).toBeFalse();
      expect(host.querySelector('[data-testid="strength-conflict-reading"]')).toBeNull();
      given.value = '500 mg';
      given.dispatchEvent(new Event('input'));
      expect(answers.at(-1)?.shown).toEqual(pair);

      // An answer that has text and no pair keeps none, whatever is typed next.
      fixture.componentRef.setInput('answer', { strengthGiven: '500 mg', reason: '' });
      fixture.detectChanges();
      reason.value = 'Rupture du dosage prescrit';
      reason.dispatchEvent(new Event('input'));
      expect(answers.at(-1)?.shown).toBeUndefined();
    });

    it('an answer begun holds its pair; an empty one holds none', () => {
      expect(strengthConflictHeld({ strengthGiven: '5', reason: '', shown: pair })).toEqual(pair);
      expect(strengthConflictHeld({ strengthGiven: '', reason: 'x', shown: pair })).toEqual(pair);
      expect(strengthConflictHeld({ strengthGiven: ' ', reason: '', shown: pair })).toBeNull();
      expect(strengthConflictHeld({ strengthGiven: '500 mg', reason: 'x' })).toBeNull();
      expect(strengthConflictHeld(null)).toBeNull();
    });

    it('a row says its pair only when it states both, written for no reader', () => {
      expect(strengthConflictShownBy({ strengthConflict: true, ...pair })).toEqual(pair);
      expect(
        strengthConflictShownBy({ strengthConflict: true, ...pair, strengthInNameToken: null }),
      ).toBeNull();
      expect(strengthConflictShownBy({ strengthConflict: false, ...pair })).toBeNull();
    });

    it('the pair sent back is the one the answer was begun under, and no other', () => {
      const answer = { strengthGiven: '500 mg', reason: 'Rupture du dosage prescrit' };
      const row = { strengthConflict: true, ...pair };
      expect(strengthConflictFields(row, { ...answer, shown: pair })).toEqual({
        strengthGiven: '500 mg',
        strengthConflictReason: 'Rupture du dosage prescrit',
        strengthSeenInName: '1000 mg',
        strengthSeenOfCatalogItem: '500 mg',
      });
      // The row shows another pair now; the answer was to the first.
      const later = { ...row, strengthOfCatalogItemToken: '250 mg' };
      expect(
        strengthConflictFields(later, { ...answer, shown: pair }).strengthSeenOfCatalogItem,
      ).toBe('500 mg');
      // An answer with no pair of its own is not given the row's: it is sent with none.
      expect(strengthConflictFields(later, answer)).toEqual({
        strengthGiven: '500 mg',
        strengthConflictReason: 'Rupture du dosage prescrit',
      });
    });

    it('reads the refusal of an order that changed, and no other refusal', () => {
      const refusal = (status: number, error: unknown) => ({ status, error });
      const changed = refusal(400, { fieldErrors: { strengthSeenInName: ' Relisez. ' } });
      expect(strengthChangedRefusal(changed)).toBe('Relisez.');
      expect(strengthConflictRefusal(changed)).toBeNull();
      expect(
        strengthChangedRefusal(refusal(400, { fieldErrors: { strengthGiven: 'x' } })),
      ).toBeNull();
      expect(
        strengthChangedRefusal(refusal(409, { fieldErrors: { strengthSeenInName: 'x' } })),
      ).toBeNull();
    });
  });

  it('sends the two fields only for an order that has the conflict', () => {
    const answer = { strengthGiven: ' 500 mg ', reason: ' Rupture du dosage prescrit ' };
    expect(strengthConflictFields({ strengthConflict: true }, answer)).toEqual({
      strengthGiven: '500 mg',
      strengthConflictReason: 'Rupture du dosage prescrit',
    });
    expect(strengthConflictFields({ strengthConflict: false }, answer)).toEqual({});
    expect(strengthConflictFields({ strengthConflict: true }, null)).toEqual({});
  });
});
