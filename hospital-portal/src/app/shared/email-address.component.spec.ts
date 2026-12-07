import { TestBed } from '@angular/core/testing';
import { EmailAddressComponent } from './email-address.component';

describe('EmailAddressComponent', () => {
  it('keeps every character and exposes separator break opportunities without adding spaces', () => {
    const fixture = TestBed.createComponent(EmailAddressComponent);
    const value = 'prénom.nom+tag@example.invalid';
    fixture.componentRef.setInput('value', value);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toBe(value);
    expect(fixture.nativeElement.querySelectorAll('wbr').length).toBeGreaterThan(2);
  });
  it('handles consecutive separators and missing values without losing text or inventing an address', () => {
    const fixture = TestBed.createComponent(EmailAddressComponent);
    for (const value of ['a..b-c_d@example.invalid', 'plain', '', null, undefined]) {
      fixture.componentRef.setInput('value', value);
      fixture.detectChanges();
      expect(fixture.nativeElement.textContent).toBe(value ?? '');
    }
  });
});
