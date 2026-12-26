import { Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';

import { PasswordRulesComponent } from './password-rules.component';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

@Component({
  standalone: true,
  imports: [PasswordRulesComponent],
  template: `<app-password-rules [password]="typed()" rulesId="rulesUnderTest" />`,
})
class HostComponent {
  readonly typed = signal('');
}

describe('PasswordRulesComponent — one statement of the password rules for every form', () => {
  let fixture: ComponentFixture<HostComponent>;

  function el(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [HostComponent, TranslateTestingModule.forRoot()] });
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
  });

  it('ticks the length rule at 8 characters, in words and not by colour alone', () => {
    const length = (): HTMLElement => el().querySelector<HTMLElement>('[data-rule="length"]')!;
    const state = (): string =>
      el().querySelector('[data-testid="password-rule-length-state"]')?.textContent?.trim() ?? '';

    expect(length().classList).not.toContain('pw-rule-met');
    expect(state()).toBe('PASSWORD_RULES.NOT_MET');

    fixture.componentInstance.typed.set('1234567');
    fixture.detectChanges();
    expect(length().classList).not.toContain('pw-rule-met');

    fixture.componentInstance.typed.set('12345678');
    fixture.detectChanges();
    expect(length().classList).toContain('pw-rule-met');
    expect(state()).toBe('PASSWORD_RULES.MET');
  });

  it('states the rules only the server can check, the last five passwords included', () => {
    const stated = Array.from(el().querySelectorAll('[data-rule="stated"]')).map((li) =>
      (li.textContent ?? '').replace('•', '').trim(),
    );
    expect(stated).toEqual([
      'PASSWORD_RULES.NOT_COMMON',
      'PASSWORD_RULES.NOT_IDENTITY',
      'PASSWORD_RULES.NOT_RECENT',
    ]);
    // Never ticked here: nothing typed can prove them.
    fixture.componentInstance.typed.set('A-long-enough-password');
    fixture.detectChanges();
    expect(el().querySelectorAll('[data-rule="stated"].pw-rule-met').length).toBe(0);
  });

  it('carries the id the field points at', () => {
    expect(el().querySelector('#rulesUnderTest')).not.toBeNull();
    expect(el().querySelector('ul')).not.toBeNull();
  });
});
