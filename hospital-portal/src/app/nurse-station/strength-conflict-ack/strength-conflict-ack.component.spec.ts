import { TestBed } from '@angular/core/testing';
import { TranslateModule } from '@ngx-translate/core';

import {
  StrengthConflictAckComponent,
  StrengthConflictAnswer,
  strengthConflictFields,
  strengthConflictGap,
} from './strength-conflict-ack.component';

describe('strength conflict at the bedside', () => {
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
    reason.value = 'Seuls des comprimés de 500 mg';
    reason.dispatchEvent(new Event('input'));

    expect(answers.at(-1)).toEqual({
      strengthGiven: '500 mg',
      reason: 'Seuls des comprimés de 500 mg',
    });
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
