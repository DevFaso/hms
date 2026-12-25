import { installFocusRescue, rescueFocus, uninstallFocusRescue } from './focus-rescue';

/**
 * QA D1202 / D1198 / D1199 / D1197 (round 22): focus fell to the page body
 * after a submit, a panel toggle or a close, because the focused control went
 * away. The rescue moves it to the nearest surviving part of the page.
 */
describe('focus rescue (QA D1202 class)', () => {
  let page: HTMLElement;

  const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

  beforeEach(() => {
    page = document.createElement('div');
    page.innerHTML = `
      <main id="main">
        <section id="recalls">
          <ul>
            <li id="row-1"><span>Abdoul Nana</span><button id="close-1">Fermer</button></li>
            <li id="row-2"><span>Awa</span><button id="close-2">Fermer</button></li>
          </ul>
        </section>
        <button id="save">Enregistrer</button>
      </main>`;
    document.body.appendChild(page);
    installFocusRescue(document);
  });

  afterEach(() => {
    uninstallFocusRescue();
    page.remove();
  });

  // QA D1297 (round 28, declared change): the nearest surviving container is
  // no longer used as it is. An anonymous UL or SECTION announces nothing; the
  // stand-in is the nearest NAMED place — here the page's main landmark.
  it('a removed row: focus goes to the nearest named place, never the body or a bare list', async () => {
    const button = page.querySelector<HTMLButtonElement>('#close-1')!;
    button.focus();
    page.querySelector('#row-1')!.remove();
    await settle();
    expect(document.activeElement).not.toBe(document.body);
    expect(document.activeElement).toBe(page.querySelector('main'));
    // Script-only focus: no new tab stop.
    expect(document.activeElement?.getAttribute('tabindex')).toBe('-1');
  });

  it('a whole panel replaced: focus goes to the section that is still there, once it has a name', async () => {
    page.querySelector<HTMLButtonElement>('#close-2')!.focus();
    page.querySelector('ul')!.remove();
    await settle();
    expect(document.activeElement).toBe(page.querySelector('main'));

    const recalls = page.querySelector<HTMLElement>('#recalls')!;
    recalls.innerHTML =
      '<h2>Rappels</h2><ul><li><span>Awa</span><button id="c3">Fermer</button></li></ul>';
    page.querySelector<HTMLButtonElement>('#c3')!.focus();
    recalls.querySelector('ul')!.remove();
    await settle();
    expect(document.activeElement).toBe(recalls.querySelector('h2'));
  });

  it('a submit button disabled while saving gets focus back when enabled', async () => {
    const save = page.querySelector<HTMLButtonElement>('#save')!;
    save.focus();
    save.disabled = true;
    await settle();
    save.disabled = false;
    await settle();
    expect(document.activeElement).toBe(save);
  });

  it('never takes focus the reader moved to the page on purpose', async () => {
    const save = page.querySelector<HTMLButtonElement>('#save')!;
    save.focus();
    save.blur();
    await settle();
    page.querySelector('#row-1')!.remove();
    await settle();
    expect(document.activeElement).toBe(document.body);
  });

  // QA D1283 (round 27): the rescue now waits for a removed control to come
  // back. A control that never comes back must not pull focus to a button
  // elsewhere on the page that only shares its name.
  it('a removed control is not replaced by a same-named button already on the page', async () => {
    const other = document.createElement('button');
    other.id = 'elsewhere';
    other.textContent = 'Enregistrer';
    page.appendChild(other);
    const save = page.querySelector<HTMLButtonElement>('#save')!;
    save.removeAttribute('id');
    save.focus();
    save.remove();
    await settle();
    expect(document.activeElement).not.toBe(other);
    expect(document.activeElement).toBe(page.querySelector('main'));
  });

  it('a row re-rendered with the same patient gets its button back', async () => {
    page.querySelector<HTMLButtonElement>('#close-1')!.focus();
    const list = page.querySelector('ul')!;
    list.innerHTML = '';
    await settle();
    list.innerHTML = '<li><span>Abdoul Nana</span><button>Fermer</button></li>';
    await settle();
    expect(document.activeElement?.textContent).toBe('Fermer');
    expect(document.activeElement?.closest('li')?.textContent).toContain('Abdoul Nana');
  });

  it('leaves alone a focus a screen already moved somewhere else', async () => {
    page.querySelector<HTMLButtonElement>('#close-1')!.focus();
    page.querySelector('#row-1')!.remove();
    page.querySelector<HTMLButtonElement>('#save')!.focus();
    await settle();
    expect(document.activeElement).toBe(page.querySelector('#save'));
  });

  // QA r117 RT-G defect 1 (the refused admission date): a field that changes
  // the page as it is LEFT (it draws its message on blur) woke the observer
  // between the blur and the focus of the next field, with the body as the
  // active element, and the rescue put focus back in the field being left.
  // The browser runs the observer right after the blur handler; a scripted
  // `focus()` does not, so the blur handler runs the rescue itself.
  describe('a control the reader leaves is not a lost control (QA r117)', () => {
    let field: HTMLInputElement;
    let next: HTMLInputElement;

    beforeEach(() => {
      const main = page.querySelector('main')!;
      field = document.createElement('input');
      next = document.createElement('input');
      main.append(field, next);
    });

    it('a blur handler that draws a message: focus goes on to the next field', async () => {
      field.addEventListener('blur', () => {
        field.insertAdjacentHTML('afterend', '<small role="alert">Date trop éloignée</small>');
        expect(document.activeElement).toBe(document.body);
        rescueFocus(document);
      });
      field.focus();
      next.focus();
      await settle();
      expect(document.activeElement).toBe(next);
    });

    it('a blur handler that draws a message, left to the page background: focus is not pulled back', async () => {
      field.addEventListener('blur', () => {
        field.insertAdjacentHTML('afterend', '<small role="alert">Date trop éloignée</small>');
        rescueFocus(document);
      });
      field.focus();
      field.blur();
      await settle();
      page.querySelector('#row-1')!.remove();
      await settle();
      expect(document.activeElement).toBe(document.body);
    });

    it('a field that removes itself as it is left for another: the other keeps focus', async () => {
      field.addEventListener('blur', () => {
        field.remove();
        rescueFocus(document);
      });
      field.focus();
      next.focus();
      await settle();
      expect(document.activeElement).toBe(next);
    });

    it('a field that removes itself as it is left for the page: focus is still rescued', async () => {
      field.addEventListener('blur', () => field.remove());
      field.focus();
      field.blur();
      await settle();
      await settle();
      expect(document.activeElement).toBe(page.querySelector('main'));
    });

    it('a control disabled after the reader left it does not take focus back', async () => {
      const save = page.querySelector<HTMLButtonElement>('#save')!;
      save.focus();
      next.focus();
      save.disabled = true;
      await settle();
      save.disabled = false;
      await settle();
      expect(document.activeElement).toBe(next);
    });
  });
});
