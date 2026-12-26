import {
  afterNextRender,
  DestroyRef,
  Directive,
  ElementRef,
  Injector,
  effect,
  inject,
  input,
  output,
  untracked,
} from '@angular/core';

/**
 * QA R109-05: a link that opens a page on one of its tabs (`?tab=newborns`, the in-basket task's link)
 * selected the tab and left it where it was: at 390 px the reception desk's « Nouveau-nés à
 * enregistrer » sits at the far end of a tab strip that scrolls sideways, below the summary cards, so
 * the desk landed on a page whose chosen tab and panel were out of sight, and the focus was on the
 * page, not on the tab. The tab the link chose is scrolled into view (its strip sideways, the page
 * down) and focused, once, when it is first shown with the flag set.
 *
 * Usage, on the tab's button: `[appRevealOnArrival]="arrivalTab() === 'newborns'"
 * (revealed)="arrivalTab.set(null)"`. The page keeps the tab the link named until it is revealed, so a
 * tab drawn later (after a load) is still revealed, and one the reader chose afterwards never moves the
 * focus. `scripts/lib/deep-link-tab-reveal.test.mjs` holds every page that reads `?tab=` to it.
 */
@Directive({
  selector: '[appRevealOnArrival]',
  standalone: true,
})
export class RevealOnArrivalDirective {
  /** Whether this tab is the one the link named, and not yet revealed. */
  readonly appRevealOnArrival = input(false);
  /** The tab is in view and focused: the page forgets the link's tab. */
  readonly revealed = output<void>();

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  private readonly destroyRef = inject(DestroyRef);
  private done = false;

  constructor() {
    effect(() => {
      if (!this.appRevealOnArrival()) {
        // The link's tab was revealed and forgotten, or another was chosen: a later link to this tab
        // (the same component kept by the router) is a new arrival, revealed again.
        this.done = false;
        return;
      }
      if (this.done) return;
      untracked(() =>
        // After the render that draws the tab, and after the shell's focus on <main> that every
        // navigation makes (a microtask, before this render).
        afterNextRender(() => this.reveal(), { injector: this.injector }),
      );
    });
  }

  private reveal(): void {
    const el = this.host.nativeElement;
    if (this.done || !this.appRevealOnArrival() || !el.isConnected) return;
    this.done = true;
    el.focus({ preventScroll: true });
    this.scrollIntoView(el);
    this.followLateGrowth(el);
    this.revealed.emit();
  }

  private scrollIntoView(el: HTMLElement): void {
    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true;
    el.scrollIntoView?.({
      block: 'nearest',
      inline: 'nearest',
      behavior: reducedMotion ? 'instant' : 'smooth',
    });
  }

  /**
   * A tab grows after it is revealed when its count badge or its translated label arrives with the
   * page's data: at 390 px the newborns tab then ran past the strip's edge again. While it keeps the
   * focus, for the first seconds, it is brought back into view each time it grows; the observer ends
   * with the focus, the time, or the tab.
   */
  private followLateGrowth(el: HTMLElement): void {
    if (typeof ResizeObserver === 'undefined') return;
    let first = true;
    const observer = new ResizeObserver(() => {
      if (first) {
        first = false; // the observer's first call reports the size it started with
        return;
      }
      if (document.activeElement === el && el.isConnected) this.scrollIntoView(el);
      else stop();
    });
    const timer = setTimeout(() => stop(), FOLLOW_MS);
    const stop = () => {
      observer.disconnect();
      clearTimeout(timer);
      el.removeEventListener('blur', stop);
    };
    el.addEventListener('blur', stop);
    observer.observe(el);
    this.destroyRef.onDestroy(stop);
  }
}

/** How long a revealed tab is kept in view while the page's data arrives. */
const FOLLOW_MS = 4000;
