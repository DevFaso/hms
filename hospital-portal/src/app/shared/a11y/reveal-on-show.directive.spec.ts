import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { RevealOnShowDirective } from './reveal-on-show.directive';

@Component({
  standalone: true,
  imports: [RevealOnShowDirective],
  template: `
    @if (shown()) {
      <div role="alert" appRevealOnShow data-testid="shown">Demande possiblement en double</div>
    }
    @if (shownFocusable()) {
      <div appRevealOnShow tabindex="0" data-testid="own-tabindex">Déjà focalisable</div>
    }
    @if (answered()) {
      <div [appRevealOnShow]="answer()" data-testid="answer">Vérifications cliniques</div>
    }
    <button type="button" data-testid="create">Créer</button>
  `,
})
class HostComponent {
  readonly shown = signal(false);
  readonly shownFocusable = signal(false);
  readonly answered = signal(false);
  readonly answer = signal<string[] | null>(null);
}

describe('RevealOnShowDirective (QA R105-04)', () => {
  let scrolled: jasmine.Spy;

  beforeEach(() => {
    scrolled = spyOn(HTMLElement.prototype, 'scrollIntoView');
  });

  function mount() {
    const fixture = TestBed.createComponent(HostComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('[data-testid="create"]')!.focus();
    return { fixture, host };
  }

  it('focuses the block it shows and scrolls it to the top of the view, each time it appears', async () => {
    const { fixture, host } = mount();
    try {
      for (let round = 0; round < 2; round++) {
        scrolled.calls.reset();
        fixture.componentInstance.shown.set(true);
        fixture.detectChanges();
        await fixture.whenStable();
        const block = host.querySelector<HTMLElement>('[data-testid="shown"]')!;
        expect(block.getAttribute('tabindex')).toBe('-1');
        expect(document.activeElement).toBe(block);
        expect(scrolled).toHaveBeenCalledTimes(1);
        expect(scrolled.calls.mostRecent().object).toBe(block);
        expect(scrolled.calls.mostRecent().args[0]).toEqual(
          jasmine.objectContaining({ block: 'start' }),
        );

        fixture.componentInstance.shown.set(false);
        fixture.detectChanges();
        host.querySelector<HTMLButtonElement>('[data-testid="create"]')!.focus();
      }
    } finally {
      fixture.nativeElement.remove();
    }
  });

  for (const reduce of [true, false]) {
    it(`#1709 review: scrolls ${reduce ? 'instantly under reduced motion' : 'smoothly otherwise'}`, async () => {
      spyOn(window, 'matchMedia').and.returnValue({ matches: reduce } as MediaQueryList);
      const { fixture } = mount();
      try {
        fixture.componentInstance.shown.set(true);
        fixture.detectChanges();
        await fixture.whenStable();
        expect(scrolled.calls.mostRecent().args[0]).toEqual(
          jasmine.objectContaining({ behavior: reduce ? 'instant' : 'smooth' }),
        );
      } finally {
        fixture.nativeElement.remove();
      }
    });
  }

  it('QA R117-D-02: a block that stays on screen is revealed again by each new answer', async () => {
    const { fixture, host } = mount();
    const button = host.querySelector<HTMLButtonElement>('[data-testid="create"]')!;
    const settle = async () => {
      fixture.detectChanges();
      await fixture.whenStable();
    };
    try {
      // Nothing answered yet: focus stays where the reader is.
      fixture.componentInstance.answered.set(true);
      await settle();
      expect(document.activeElement).toBe(button);
      expect(scrolled).not.toHaveBeenCalled();

      for (const answer of [['dose'], ['allergie']]) {
        button.focus();
        scrolled.calls.reset();
        fixture.componentInstance.answer.set(answer);
        await settle();
        expect(document.activeElement?.getAttribute('data-testid')).toBe('answer');
        expect(scrolled).toHaveBeenCalledTimes(1);
      }

      // The same answer drawn again does not take focus back.
      button.focus();
      await settle();
      expect(document.activeElement).toBe(button);
    } finally {
      fixture.nativeElement.remove();
    }
  });

  it('keeps a tabindex the block already has', async () => {
    const { fixture, host } = mount();
    try {
      fixture.componentInstance.shownFocusable.set(true);
      fixture.detectChanges();
      await fixture.whenStable();
      const block = host.querySelector<HTMLElement>('[data-testid="own-tabindex"]')!;
      expect(block.getAttribute('tabindex')).toBe('0');
      expect(document.activeElement).toBe(block);
    } finally {
      fixture.nativeElement.remove();
    }
  });
});
