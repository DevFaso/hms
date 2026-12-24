import {
  afterNextRender,
  Directive,
  effect,
  ElementRef,
  inject,
  Injector,
  input,
} from '@angular/core';

/**
 * QA R105-04: a block that a submit puts on screen instead of saving (the lab and imaging
 * duplicate-order warnings, shown after « Créer ») is brought into view and focused when it
 * appears. It opened above the form's last fields, so on a phone, or in a dialog scrolled to its
 * bottom, the doctor saw nothing happen after « Créer »: the warning, and the buttons it asks to
 * choose between, were out of sight. Focus moves to it, so a screen reader reads it and Tab reaches
 * its buttons next. The block gets tabindex="-1" (focusable by script only) unless it has one.
 *
 * Usage: `@if (warning()) { <div role="alert" appRevealOnShow>…</div> }`: it runs each time the
 * block is created.
 *
 * QA R117-D-02: a block that can be answered twice while it stays on screen (the clinical checks of a
 * prescription, refused again on the next save) is bound to what it shows,
 * `[appRevealOnShow]="cards()"`: it runs again each time that value changes. `null` means "not the
 * answer to anything yet": the block is left where it is and focus is not taken.
 */
@Directive({
  selector: '[appRevealOnShow]',
  standalone: true,
  host: { '[attr.tabindex]': 'tabIndex' },
})
export class RevealOnShowDirective {
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  protected readonly tabIndex = this.host.nativeElement.getAttribute('tabindex') ?? '-1';

  /** What the block shows: a new value reveals it again; null leaves it alone. */
  readonly appRevealOnShow = input<unknown>('');

  constructor() {
    const injector = inject(Injector);
    effect(() => {
      if (this.appRevealOnShow() === null) return;
      afterNextRender(() => this.reveal(), { injector });
    });
  }

  private reveal(): void {
    const el = this.host.nativeElement;
    if (!el.isConnected) return;
    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true;
    el.focus({ preventScroll: true });
    el.scrollIntoView?.({ block: 'start', behavior: reducedMotion ? 'instant' : 'smooth' });
  }
}
