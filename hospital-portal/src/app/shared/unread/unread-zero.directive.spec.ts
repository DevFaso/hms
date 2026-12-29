import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { UnreadZeroDirective } from './unread-zero.directive';

@Component({
  standalone: true,
  imports: [UnreadZeroDirective],
  template: `<span class="stat-value" [appUnreadZero]="unread()" unreadLabel="Non lu">{{
    value()
  }}</span>`,
})
class HostComponent {
  readonly unread = signal(false);
  readonly value = signal<number | string>(0);
}

describe('UnreadZeroDirective (QA OFF-04)', () => {
  const figure = (el: HTMLElement): HTMLElement => el.querySelector('.stat-value')!;

  it('leaves a zero that was read as it is', () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();

    expect(figure(fixture.nativeElement).hasAttribute('data-unread')).toBeFalse();
    expect(figure(fixture.nativeElement).getAttribute('aria-label')).toBeNull();
  });

  it('marks a zero whose read failed as unknown, and announces it as not read', () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.unread.set(true);
    fixture.detectChanges();

    const el = figure(fixture.nativeElement);
    expect(el.hasAttribute('data-unread')).toBeTrue();
    expect(el.getAttribute('role')).toBe('img');
    expect(el.getAttribute('aria-label')).toBe('Non lu');
  });

  it('leaves a figure that was read (not zero) alone, even when another read failed', () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.unread.set(true);
    fixture.componentInstance.value.set(25);
    fixture.detectChanges();

    expect(figure(fixture.nativeElement).hasAttribute('data-unread')).toBeFalse();
  });

  it('shows the zero again once the read succeeds', () => {
    const fixture = TestBed.createComponent(HostComponent);
    fixture.componentInstance.unread.set(true);
    fixture.detectChanges();
    fixture.componentInstance.unread.set(false);
    fixture.detectChanges();

    const el = figure(fixture.nativeElement);
    expect(el.hasAttribute('data-unread')).toBeFalse();
    expect(el.getAttribute('role')).toBeNull();
  });
});
