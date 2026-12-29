import { AfterViewChecked, Directive, ElementRef, inject, input } from '@angular/core';

/**
 * QA OFF-04: a figure that could not be read must never be shown as zero. On a figure whose
 * source failed to load (`appUnreadZero` true), a « 0 » on screen is not a count: it is shown as
 * « — », and announced with `unreadLabel`. A figure that was read (anything but zero) is left
 * as it is. The global stylesheet draws the dash: `[data-unread]` hides the text and puts « — »
 * in its place.
 */
@Directive({ selector: '[appUnreadZero]', standalone: true })
export class UnreadZeroDirective implements AfterViewChecked {
  readonly appUnreadZero = input(false);
  readonly unreadLabel = input('');
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;

  ngAfterViewChecked(): void {
    const zero = this.appUnreadZero() && /^0+$/.test((this.host.textContent ?? '').trim());
    if (zero) {
      this.host.setAttribute('data-unread', '');
      this.host.setAttribute('role', 'img');
      this.host.setAttribute('aria-label', this.unreadLabel());
    } else if (this.host.hasAttribute('data-unread')) {
      this.host.removeAttribute('data-unread');
      this.host.removeAttribute('role');
      this.host.removeAttribute('aria-label');
    }
  }
}
