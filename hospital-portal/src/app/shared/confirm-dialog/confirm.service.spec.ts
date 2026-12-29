import { TestBed } from '@angular/core/testing';

import { ConfirmService } from './confirm.service';
import { SessionEndService } from '../../core/session-end.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA D1229 (round 24): the in-app confirmation that replaces the browser's
 * window.confirm everywhere in the portal.
 */
describe('ConfirmService', () => {
  let service: ConfirmService;

  beforeEach(() => {
    TestBed.configureTestingModule({ imports: [TranslateTestingModule.forRoot()] });
    service = TestBed.inject(ConfirmService);
  });

  afterEach(() => {
    document.querySelectorAll('[data-testid="confirm-dialog"]').forEach((d) => d.remove());
  });

  const dialog = (): HTMLElement | null =>
    document.querySelector<HTMLElement>('[data-testid="confirm-dialog"]');

  it('keeps destructive confirmation styling by default and supports a primary continuation', async () => {
    for (const tone of [undefined, 'primary'] as const) {
      const answer = service.ask({ titleKey: 'COMMON.LANGUAGE_RELOAD_CONFIRM', tone });
      const button = document.querySelector<HTMLButtonElement>(
        '[data-testid="confirm-dialog-confirm"]',
      )!;
      expect(
        button.classList.contains(tone === 'primary' ? 'btn-primary' : 'btn-danger'),
      ).toBeTrue();
      button.click();
      expect(await answer).toBeTrue();
    }
  });
  it('opens the shared dialog with the question and resolves true on confirm', async () => {
    const answer = service.ask({
      titleKey: 'PORTAL.DOCUMENTS.DELETE_CONFIRM',
      confirmKey: 'COMMON.DELETE',
    });
    expect(dialog()).not.toBeNull();
    expect(dialog()?.getAttribute('role')).toBe('dialog');
    expect(dialog()?.textContent).toContain('PORTAL.DOCUMENTS.DELETE_CONFIRM');
    expect(dialog()?.textContent).toContain('COMMON.DELETE');
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
    expect(await answer).toBeTrue();
    expect(dialog()).toBeNull();
  });

  it('draws a question asked from the lock screen over it, and any other question under it', async () => {
    const layerOf = (): string =>
      (dialog()?.closest('body > div') as HTMLElement | null)?.style.zIndex ?? '';

    const over = service.ask({ titleKey: 'OFFLINE.SIGN_OUT.TITLE', overLockScreen: true });
    // Above lock-screen.scss's 10000.
    expect(Number(layerOf())).toBeGreaterThan(10000);
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
    await over;

    const plain = service.ask({ titleKey: 'OFFLINE.SIGN_OUT.TITLE' });
    expect(layerOf()).toBe('');
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
    await plain;
  });

  it('answers « no » to a question left under the lock screen, and asks the lock screen’s own', async () => {
    const under = service.ask({ titleKey: 'COMMON.DELETE' });
    const over = service.ask({ titleKey: 'OFFLINE.SIGN_OUT.TITLE', overLockScreen: true });

    expect(await under).toBeFalse();
    expect(document.querySelectorAll('[data-testid="confirm-dialog-confirm"]').length).toBe(1);
    // A second one from the lock screen (a double click) changes nothing.
    expect(
      await service.ask({ titleKey: 'OFFLINE.SIGN_OUT.TITLE', overLockScreen: true }),
    ).toBeFalse();
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
    expect(await over).toBeTrue();
  });

  it('resolves false on Cancel and on Escape, and removes the dialog', async () => {
    const cancelled = service.ask({ titleKey: 'X' });
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-cancel"]')!.click();
    expect(await cancelled).toBeFalse();
    expect(dialog()).toBeNull();

    const escaped = service.ask({ titleKey: 'X' });
    dialog()!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(await escaped).toBeFalse();
    expect(dialog()).toBeNull();
  });

  it('shows a server sentence before the question, and asks one question at a time', async () => {
    const first = service.ask({
      titleKey: 'BILLING.SUPPLEMENTARY_CONFIRM',
      message: 'Already invoiced RHA-12',
    });
    expect(dialog()?.textContent).toContain('Already invoiced RHA-12');
    expect(await service.ask({ titleKey: 'Y' })).toBeFalse();
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-cancel"]')!.click();
    expect(await first).toBeFalse();
  });

  it('a sign-out answers an open question « no » and removes it: the sign-in page never shows it (review of #1729)', async () => {
    const answer = service.ask({
      titleKey: 'PORTAL.DOCUMENTS.DELETE_CONFIRM',
      params: { name: 'Patient Fictif' },
    });
    expect(dialog()).not.toBeNull();

    TestBed.inject(SessionEndService).end();

    expect(await answer).toBeFalse();
    expect(dialog()).toBeNull();
    // The next session can ask again.
    const next = service.ask({ titleKey: 'PORTAL.DOCUMENTS.DELETE_CONFIRM' });
    expect(dialog()).not.toBeNull();
    document.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
    expect(await next).toBeTrue();
  });
});
