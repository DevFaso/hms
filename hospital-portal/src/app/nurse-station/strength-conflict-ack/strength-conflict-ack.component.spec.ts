import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';

import {
  StrengthConflictAckComponent,
  StrengthConflictAnswer,
  isOneStrength,
  strengthConflictFields,
  strengthConflictGap,
  strengthConflictRefusal,
} from './strength-conflict-ack.component';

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
      imports: [StrengthConflictAckComponent, TranslateModule.forRoot()],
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
    const order = { strengthConflict: true };
    expect(strengthConflictGap({ strengthConflict: false }, null)).toBeNull();
    expect(strengthConflictGap(null, null)).toBeNull();
    // Owner decision 2026-12-24: a controlled medicine is asked the same, never held outright.
    expect(strengthConflictGap({ ...order, controlledSubstance: true }, null)).toBe(
      'STRENGTH_GIVEN',
    );
    expect(
      strengthConflictGap(
        { ...order, controlledSubstance: true },
        { strengthGiven: '10 mg', reason: 'Une raison assez longue' },
      ),
    ).toBeNull();
    expect(strengthConflictGap(order, null)).toBe('STRENGTH_GIVEN');
    expect(
      strengthConflictGap(order, { strengthGiven: '  ', reason: 'Une raison assez longue' }),
    ).toBe('STRENGTH_GIVEN');
    // A strength is an amount and its unit, as the server reads it: words alone are not one.
    for (const notAStrength of ['deux comprimés', '500', 'mg', 'Awa Fictive']) {
      expect(
        strengthConflictGap(order, {
          strengthGiven: notAStrength,
          reason: 'Une raison assez longue',
        }),
      ).toBe('STRENGTH_GIVEN');
    }
    expect(
      strengthConflictGap(order, {
        strengthGiven: '120 mg/5 mL',
        reason: 'Une raison assez longue',
      }),
    ).toBeNull();
    // Ten characters that are not spaces, as the server counts them.
    expect(strengthConflictGap(order, { strengthGiven: '500 mg', reason: 'a b c d e' })).toBe(
      'STRENGTH_REASON',
    );
    expect(
      strengthConflictGap(order, { strengthGiven: '500 mg', reason: 'abcde fghij' }),
    ).toBeNull();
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
