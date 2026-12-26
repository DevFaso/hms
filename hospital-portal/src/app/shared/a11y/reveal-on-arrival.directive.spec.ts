import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { RevealOnArrivalDirective } from './reveal-on-arrival.directive';

@Component({
  standalone: true,
  imports: [RevealOnArrivalDirective],
  template: `
    <button type="button" data-testid="other">Modifier</button>
    <button
      type="button"
      data-testid="security"
      [appRevealOnArrival]="arrival() === 'security'"
      (revealed)="arrival.set(null)"
    >
      Sécurité
    </button>
  `,
})
class HostComponent {
  readonly arrival = signal<string | null>(null);
}

describe('RevealOnArrivalDirective (QA R109-05)', () => {
  beforeEach(() => spyOn(HTMLElement.prototype, 'scrollIntoView'));

  it('reveals the linked tab on each new arrival, not only the first (review of #1720)', async () => {
    const fixture = TestBed.createComponent(HostComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const security = host.querySelector<HTMLButtonElement>('[data-testid="security"]')!;
    const other = host.querySelector<HTMLButtonElement>('[data-testid="other"]')!;

    // ?tab=security
    fixture.componentInstance.arrival.set('security');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(document.activeElement).toBe(security);
    expect(fixture.componentInstance.arrival()).toBeNull();

    // ?tab=edit, then ?tab=security again on the same component
    other.focus();
    fixture.componentInstance.arrival.set('edit');
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.arrival.set('security');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(document.activeElement).toBe(security);
    fixture.nativeElement.remove();
  });
});
