import type { Page } from '@playwright/test';

/**
 * QA D2230 / D2231 guard: measures the rendered layout and names every element
 * that breaks it. Three failure kinds:
 *
 *  - `page-hscroll`  the document, or the shell's scrolling `.content` area,
 *                    scrolls sideways (something is wider than the screen);
 *  - `clipped`       a visible button / link / field inside a drawer, modal,
 *                    panel or card is cut off sideways by an ancestor that hides
 *                    overflow, or by one whose sideways scrollbar is buried at
 *                    the bottom of a tall scroller (the invoice drawer's
 *                    « Contre-passer paiement »: technically scrollable, in
 *                    practice unreachable). A short local scroller around a
 *                    table (`.table-scroll`, `.data-table`) is fine: its
 *                    scrollbar sits right under the rows;
 *  - `text-overflow` text, or a card's content, spills past its own box
 *                    (scrollWidth > clientWidth + 1 on a box that does not
 *                    scroll and is not an intentional ellipsis).
 *
 *  A control inside a table row (`td`) is held to more: it must be on screen
 *  without scrolling its table sideways at all (QA D2321: the invoice list's
 *  pay / e-mail / edit buttons sat past a scrollbar at the bottom of the rows).
 *
 *  r64 (D2461 / D2462) adds three:
 *  - `hidden-columns`  at 1024 px and wider, a table column is past the edge of
 *                      its scroll box or under the sticky actions column;
 *  - `no-scroll-cue`   narrower, a table scrolls in place with nothing showing
 *                      that it does (no sticky-cell shadow, no fading edge);
 *  - `dialog-overflow` a dialog is wider than the screen;
 *  - `dialog-height` a dialog runs above or below the screen, or keeps an action
 *    button where nothing scrolls to it (QA D2938);
 *  - `squeezed-text`   a text box squeezed so narrow it prints one letter per
 *                      line (D2431: nothing spills, so `text-overflow` misses it).
 *
 *  r65 (D2798) adds two, so every table goes through the responsive layer:
 *  - `no-card-mode`       under 600 px, a list table (one plain header row, two
 *                         columns or more) is not shown as cards: it was not
 *                         labelled (shared/a11y/design-conventions.ts) or a page
 *                         rule outranked the card layer. A table that is not a
 *                         list opts out with `data-no-cards`;
 *  - `hidden-last-column` from 600 to 1023 px, a table scrolls in place and its
 *                         last column is not on screen (the sticky last column
 *                         of styles.scss did not apply).
 *
 *  r68 (D3057) adds one: a card's content stayed inside the table's own scroll
 *  box, so nothing above saw the organisation's name run past its card.
 *  - `card-overflow`      under 600 px, something a card holds (a name, a
 *                         description, a badge) reaches past the card's edge.
 *
 *  r104 (Lows) adds two:
 *  - `toast-over-dialog`  a toast shown now would cover a button of the open
 *                         dialog's action bar (a refusal toast hid « Enregistrer »
 *                         on a phone). Measured with a toast-sized probe in the
 *                         shell's `.toast-container`, removed at once;
 *  - `nested-border`      (auditNestedBorders, every routed page) a field inside a
 *                         bordered box draws a second border at rest, or a ring of
 *                         its own when focused, or its box shows no focus at all.
 *
 *  r108 (R108-04) adds one:
 *  - `clipped-hint`       a hint is not read whole: a field's placeholder is wider
 *                         than the field (the pharmacy price-reason box and the
 *                         nurse-station search at 390 px), or a hint / helper
 *                         text (a `*hint*` / `*help*` class, a `<small>`, or the
 *                         text a field's aria-describedby names) is cut by an
 *                         ellipsis, a line clamp, a hidden overflow or a clipping
 *                         ancestor. A hint wraps; it is never truncated.
 */
export interface LayoutOffender {
  kind:
    | 'page-hscroll'
    | 'clipped'
    | 'text-overflow'
    | 'hidden-columns'
    | 'no-scroll-cue'
    | 'dialog-overflow'
    | 'dialog-height'
    | 'squeezed-text'
    | 'no-card-mode'
    | 'hidden-last-column'
    | 'card-overflow'
    | 'toast-over-dialog'
    | 'nested-border'
    | 'left-edge'
    | 'clipped-hint';
  selector: string;
  detail: string;
}

export async function auditLayout(page: Page): Promise<LayoutOffender[]> {
  return page.evaluate(() => {
    const out: { kind: string; selector: string; detail: string }[] = [];
    const seen = new Set<string>();

    function describe(el: Element): string {
      const parts: string[] = [];
      let node: Element | null = el;
      for (let depth = 0; node && depth < 4 && node !== document.body; depth++) {
        let part = node.tagName.toLowerCase();
        if (node.id) part += `#${node.id}`;
        const testId = node.getAttribute('data-testid');
        if (testId) part += `[data-testid="${testId}"]`;
        const classes = Array.from(node.classList)
          .filter((c) => !c.startsWith('ng-'))
          .slice(0, 2);
        if (classes.length) part += `.${classes.join('.')}`;
        parts.unshift(part);
        if (node.id || testId) break;
        node = node.parentElement;
      }
      const text = (el.textContent ?? '').replace(/\s+/g, ' ').trim().slice(0, 40);
      return `${parts.join(' > ')}${text ? ` «${text}»` : ''}`;
    }

    function push(kind: string, el: Element, detail: string) {
      const selector = describe(el);
      const key = `${kind}|${selector}`;
      if (seen.has(key)) return;
      seen.add(key);
      out.push({ kind, selector, detail });
    }

    function visible(el: Element): boolean {
      const rect = el.getBoundingClientRect();
      if (rect.width <= 1 || rect.height <= 1) return false;
      const style = getComputedStyle(el);
      if (style.visibility === 'hidden' || Number(style.opacity) === 0) return false;
      return !el.closest('[hidden], [aria-hidden="true"], .sr-only, .visually-hidden');
    }

    // (a) sideways scroll of the page itself.
    const root = document.documentElement;
    if (root.scrollWidth > root.clientWidth + 1) {
      push('page-hscroll', root, `${root.scrollWidth}px > ${root.clientWidth}px`);
    }
    const content = document.querySelector('.content');
    if (content && content.scrollWidth > content.clientWidth + 1) {
      // Name what pokes out: the widest descendant reaching past the edge.
      const edge = content.getBoundingClientRect().right;
      let widest: Element = content;
      let widestRight = edge;
      // Only boxes that really reach out: skip anything inside its own scroller.
      const contained = (el: Element) => {
        for (let a = el.parentElement; a && a !== content; a = a.parentElement) {
          if (getComputedStyle(a).overflowX !== 'visible') return true;
        }
        return false;
      };
      content.querySelectorAll('*').forEach((el) => {
        const right = el.getBoundingClientRect().right;
        if (right > widestRight + 1 && visible(el) && !contained(el)) {
          widest = el;
          widestRight = right;
        }
      });
      push(
        'page-hscroll',
        widest,
        `.content ${content.scrollWidth}px > ${content.clientWidth}px (reaches ${Math.round(widestRight)}px)`,
      );
    }

    // (b) interactive elements cut off sideways inside a drawer / modal / panel / card.
    const CONTAINER =
      '[role="dialog"], [aria-modal="true"], .modal, [class*="drawer"], [class*="panel"], [class*="card"], [class*="modal"], [class*="overlay"]';
    const interactive = document.querySelectorAll(
      'button, a[href], input:not([type="hidden"]), select, textarea, [role="button"]',
    );
    interactive.forEach((el) => {
      const inRow = !!el.closest('td');
      if ((!el.closest(CONTAINER) && !inRow) || !visible(el)) return;
      const rect = el.getBoundingClientRect();
      let handled = false;
      let anc: Element | null = getComputedStyle(el).position === 'fixed' ? null : el.parentElement;
      while (anc && anc !== document.body) {
        const style = getComputedStyle(anc);
        const ox = style.overflowX;
        if (ox !== 'visible') {
          const box = anc.getBoundingClientRect();
          const left = box.left + anc.clientLeft;
          const right = left + anc.clientWidth;
          const outside = rect.right > right + 1 || rect.left < left - 1;
          if (outside) {
            const scrolls = ox === 'auto' || ox === 'scroll';
            const buried = anc.scrollHeight > anc.clientHeight + 1;
            if (!scrolls) {
              push('clipped', el, `cut by ${describe(anc)} (overflow-x ${ox})`);
            } else if (inRow) {
              // QA D2321: a row's pay / edit / delete control must be on screen
              // without scrolling the table sideways (sticky actions column).
              push(
                'clipped',
                el,
                `row control off the side of ${describe(anc)} (needs sideways scroll)`,
              );
            } else if (buried) {
              push(
                'clipped',
                el,
                `off the side of ${describe(anc)}, whose sideways scrollbar is below ${anc.scrollHeight - anc.clientHeight}px of vertical scroll`,
              );
            }
            handled = true;
            break;
          }
        }
        anc = style.position === 'fixed' ? null : anc.parentElement;
      }
      // Nothing between it and a position:fixed box (a drawer) or the page cut
      // it off: then only the viewport can.
      if (!handled && (rect.right > window.innerWidth + 1 || rect.left < -1)) {
        push(
          'clipped',
          el,
          `off the side of the viewport (${Math.round(rect.left)}–${Math.round(rect.right)}px)`,
        );
      }
    });

    // (c) text or card content spilling past its own box.
    document.querySelectorAll('body *').forEach((el) => {
      if (!(el instanceof HTMLElement)) return;
      const tag = el.tagName;
      if (
        ['SCRIPT', 'STYLE', 'SVG', 'svg', 'PATH', 'path', 'TABLE', 'TBODY', 'THEAD', 'TR'].includes(
          tag,
        )
      )
        return;
      const cls = typeof el.className === 'string' ? el.className : '';
      if (/material-(symbols|icons)/.test(cls)) return;
      const ownText = Array.from(el.childNodes).some(
        (n) => n.nodeType === Node.TEXT_NODE && (n.textContent ?? '').trim().length > 0,
      );
      const cardLike = /(^|\s)[\w-]*(card|kpi|stat|tile|metric)[\w-]*(\s|$)/.test(cls);
      if (!ownText && !cardLike) return;
      // QA D2431 (r64): a text box squeezed to a sliver prints one letter per
      // line (the insured invoice card on a phone). Nothing spills, so the
      // overflow test below cannot see it: a box with words in it, narrower
      // than three letters and taller than four lines, is a failure.
      if (ownText && (el.textContent ?? '').trim().length >= 6) {
        const box = el.getBoundingClientRect();
        const st = getComputedStyle(el);
        const font = parseFloat(st.fontSize) || 14;
        const line = parseFloat(st.lineHeight) || font * 1.3;
        if (
          box.height > 1 &&
          box.width < font * 2 &&
          box.height > line * 4 &&
          st.writingMode.startsWith('horizontal') &&
          !el.closest('[hidden], [aria-hidden="true"], .sr-only, .visually-hidden')
        ) {
          push(
            'squeezed-text',
            el,
            `${Math.round(box.width)}px wide, ${Math.round(box.height)}px tall: one letter per line`,
          );
          return;
        }
      }
      if (el.scrollWidth <= el.clientWidth + 1 || el.clientWidth === 0) return;
      const style = getComputedStyle(el);
      if (style.display === 'inline' || style.display === 'contents') return;
      if (style.overflowX === 'auto' || style.overflowX === 'scroll') return;
      if (style.textOverflow === 'ellipsis') return;
      if (el.closest('.cdk-visually-hidden, .sr-only, .visually-hidden')) return;
      if (!visible(el)) return;
      // Inputs report their value's width; a long typed value scrolls inside the field.
      if (['INPUT', 'TEXTAREA', 'SELECT'].includes(tag)) return;
      push(
        'text-overflow',
        el,
        `scrollWidth ${el.scrollWidth}px > clientWidth ${el.clientWidth}px`,
      );
    });

    // (d) QA D2462 / D2321 / D2400 / D2436 (r64): a table wider than its scroll
    // box. At a desktop width (1024 px and up) every column must be on screen —
    // the sticky actions column must not sit over Statut and the money columns.
    // Narrower, the table may scroll in place, but only with a visible cue: the
    // sticky actions cell's shadow, or the scroll box's fading edge (styles.scss,
    // "scroll cue"). A column under the sticky cell counts as hidden.
    const desktop = window.innerWidth >= 1024;
    document.querySelectorAll('table').forEach((table) => {
      if (!visible(table)) return;
      let scroller: Element | null = table.parentElement;
      while (scroller && scroller !== document.body) {
        if (scroller.classList.contains('content')) return; // page scroll: rule (a)
        const ox = getComputedStyle(scroller).overflowX;
        if (ox !== 'visible' && ox !== 'clip') break;
        scroller = scroller.parentElement;
      }
      if (!scroller || scroller === document.body) return;
      if (scroller.scrollWidth <= scroller.clientWidth + 1) return;
      const box = scroller.getBoundingClientRect();
      const viewRight = box.left + scroller.clientLeft + scroller.clientWidth;
      const head = table.tHead?.rows[0] ?? table.rows[0];
      if (!head) return;
      const cells = Array.from(head.cells);
      const sticky = cells.filter((c) => getComputedStyle(c).position === 'sticky');
      const edge = Math.min(viewRight, ...sticky.map((c) => c.getBoundingClientRect().left));
      const hidden = cells
        .filter((c) => !sticky.includes(c) && c.getBoundingClientRect().right > edge + 2)
        .map((c) => (c.textContent ?? '').replace(/\s+/g, ' ').trim() || '(no header)');
      if (!hidden.length) return;
      if (desktop) {
        push(
          'hidden-columns',
          table,
          `columns ${hidden.join(', ')} hidden in ${describe(scroller)} at a desktop width ` +
            `(table ${scroller.scrollWidth}px in ${scroller.clientWidth}px; ` +
            cells
              .map(
                (c) =>
                  `${(c.textContent ?? '').trim().slice(0, 14)} ${Math.round(c.getBoundingClientRect().width)}`,
              )
              .join(' | ') +
            ')',
        );
        return;
      }
      // QA D2798 (r65): between a phone and a desktop the LAST column stays on
      // screen whatever it holds (« État », « Adresse IP », a price).
      const last = cells[cells.length - 1];
      if (
        window.innerWidth >= 600 &&
        cells.length >= 2 &&
        last.colSpan === 1 &&
        !table.closest('.fc, .mat-calendar, [data-no-sticky]') &&
        last.getBoundingClientRect().right > viewRight + 2
      ) {
        push(
          'hidden-last-column',
          table,
          `last column « ${(last.textContent ?? '').replace(/\s+/g, ' ').trim()} » is off screen in ` +
            `${describe(scroller)} (position ${getComputedStyle(last).position})`,
        );
      }
      const shadowed = sticky.some((c) => getComputedStyle(c).boxShadow !== 'none');
      const faded =
        parseFloat(getComputedStyle(scroller).getPropertyValue('--scroll-fade') || '0') > 0;
      if (!shadowed && !faded) {
        push(
          'no-scroll-cue',
          table,
          `columns ${hidden.join(', ')} scroll in ${describe(scroller)} with no visible cue`,
        );
      }
    });

    // (d2) QA D2798 (r65): on a phone a list table is a list of cards. Every
    // table with one plain header row of two columns or more must have been
    // labelled and must really render as cards (a page rule that outranks the
    // card layer, or a table the labeller missed, fails here).
    if (window.innerWidth < 600) {
      document.querySelectorAll('table').forEach((table) => {
        if (!visible(table) || table.closest('.fc, .mat-calendar, [data-no-cards]')) return;
        const head = table.tHead;
        if (!head || head.rows.length !== 1) return;
        const cells = Array.from(head.rows[0].cells);
        if (cells.length < 2 || cells.some((c) => c.colSpan !== 1 || c.rowSpan !== 1)) return;
        // A header row holding a form control (select all, a column filter) is
        // kept: its table stays a table (design-conventions.ts `isCardTable`).
        if (head.querySelector('input, select, textarea')) return;
        // A body cell that spans rows shifts the columns under it: such a table
        // is left as a table on purpose (design-conventions.ts `isCardTable`).
        const spansRows = Array.from(table.tBodies).some((body) =>
          Array.from(body.rows).some((r) => Array.from(r.cells).some((c) => c.rowSpan > 1)),
        );
        if (spansRows) return;
        // A page with a card layout of its own writes its own data-label and is
        // never marked (the till closing): its table is not the labeller's.
        const ownCards =
          !table.hasAttribute('data-cards') &&
          Array.from(table.tBodies).some((body) =>
            body.querySelector(':scope > tr > [data-label]'),
          );
        if (ownCards) return;
        const row = Array.from(table.tBodies)
          .flatMap((body) => Array.from(body.rows))
          .find((r) => visible(r));
        const cell = row
          ? Array.from(row.cells).find((c) => c.colSpan === 1 && c.rowSpan === 1 && visible(c))
          : undefined;
        const problems: string[] = [];
        if (!table.hasAttribute('data-cards')) problems.push('not marked data-cards');
        if (getComputedStyle(table).display !== 'block') {
          problems.push(`table display ${getComputedStyle(table).display}`);
        }
        if (row && getComputedStyle(row).display !== 'table') {
          problems.push(`row display ${getComputedStyle(row).display}`);
        }
        if (cell) {
          if (!cell.hasAttribute('data-label')) problems.push('cell without data-label');
          else if (
            cell.getAttribute('data-label') !== '' &&
            getComputedStyle(cell).display !== 'table-row'
          ) {
            problems.push(`cell display ${getComputedStyle(cell).display}`);
          }
        }
        if (problems.length) push('no-card-mode', table, problems.join('; '));
      });
    }

    // (e) QA D2461 (r64): a dialog is never wider than the screen.
    document
      .querySelectorAll(
        '[role="dialog"], [aria-modal="true"], .modal, .modal-content, .modal-panel, .modal-card, .modal-box, .dialog-box, .dialog-panel',
      )
      .forEach((el) => {
        if (!visible(el)) return;
        const rect = el.getBoundingClientRect();
        if (rect.left < -1 || rect.right > window.innerWidth + 1) {
          push(
            'dialog-overflow',
            el,
            `dialog ${Math.round(rect.width)}px spans ${Math.round(rect.left)}–${Math.round(rect.right)}px in a ${window.innerWidth}px screen`,
          );
        }
      });

    // (f) QA D2938 (r66): a dialog is never taller than the screen, and what it
    // holds can be reached. The vitals dialog ran from -109 to 877 px on a 768 px
    // screen with nothing that scrolled, so « Enregistrer » could not be clicked.
    const scrolls = (el: Element) => {
      const overflow = getComputedStyle(el).overflowY;
      return (
        (overflow === 'auto' || overflow === 'scroll') && el.scrollHeight > el.clientHeight + 1
      );
    };
    document
      .querySelectorAll(
        '[role="dialog"][aria-modal="true"]:not([class*="drawer"], [class*="panel"], [class*="overlay"]), .modal, .modal-content, .modal-panel, .modal-card, .modal-box, .dialog-box, .dialog-panel',
      )
      .forEach((el) => {
        if (!visible(el)) return;
        const rect = el.getBoundingClientRect();
        if (rect.top < -1 || rect.bottom > window.innerHeight + 1) {
          push(
            'dialog-height',
            el,
            `dialog ${Math.round(rect.height)}px spans ${Math.round(rect.top)}–${Math.round(rect.bottom)}px in a ${window.innerHeight}px-high screen`,
          );
          return;
        }
        // Inside the screen: every button is on screen, or in a box that scrolls to it.
        el.querySelectorAll('button, [role="button"], input[type="submit"]').forEach((button) => {
          if (!visible(button)) return;
          const b = button.getBoundingClientRect();
          if (b.top >= rect.top - 1 && b.bottom <= rect.bottom + 1) return;
          let scroller: Element | null = button.parentElement;
          while (scroller && scroller !== el.parentElement) {
            if (scrolls(scroller)) return;
            scroller = scroller.parentElement;
          }
          push(
            'dialog-height',
            button,
            `button at ${Math.round(b.top)}–${Math.round(b.bottom)}px is outside its dialog (${Math.round(rect.top)}–${Math.round(rect.bottom)}px) and nothing scrolls to it`,
          );
        });
      });

    // (g) QA D3057 (r68): in card mode, what a card holds stays inside the card.
    if (window.innerWidth < 600) {
      document.querySelectorAll('table[data-cards] > tbody > tr').forEach((row) => {
        if (!visible(row)) return;
        const card = row.getBoundingClientRect();
        if (card.width === 0) return;
        for (const el of Array.from(row.querySelectorAll('*'))) {
          if (!visible(el)) continue;
          const r = el.getBoundingClientRect();
          if (r.width === 0 || r.height === 0) continue;
          if (r.right > card.right + 1 || r.left < card.left - 1) {
            push(
              'card-overflow',
              el,
              `spans ${Math.round(r.left)}–${Math.round(r.right)}px in a card at ${Math.round(card.left)}–${Math.round(card.right)}px`,
            );
            break;
          }
        }
      });
    }

    // (h) r104: a toast never covers the open dialog's action bar. A toast-sized probe goes into
    // the shell's toast stack where a real toast would, is measured, and is removed.
    const stack = document.querySelector<HTMLElement>('.toast-container');
    const dialogs = Array.from(
      document.querySelectorAll<HTMLElement>('[aria-modal="true"], dialog[open]'),
    ).filter((d) => visible(d) && !d.classList.contains('sidebar'));
    if (stack && dialogs.length) {
      const probe = document.createElement('div');
      probe.style.cssText = 'width: 320px; max-width: 100%; height: 56px; flex: none;';
      stack.appendChild(probe);
      const toast = probe.getBoundingClientRect();
      probe.remove();
      const BAR =
        '.modal-actions, .modal-footer, .dialog-actions, .dialog-footer, .form-actions, ' +
        '.drawer-actions, .drawer-footer, footer';
      for (const dialog of dialogs) {
        let buttons = Array.from(dialog.querySelectorAll<HTMLElement>(`:is(${BAR}) button`));
        if (!buttons.length) {
          // No named action bar: the dialog's last button and the buttons beside it, outside its
          // title bar (a read-only drawer's only button is its close button, in the header).
          const all = Array.from(dialog.querySelectorAll<HTMLElement>('button')).filter(
            (b) => visible(b) && !b.closest('header, [class*="header"]'),
          );
          const last = all.at(-1);
          buttons = last ? all.filter((b) => b.parentElement === last.parentElement) : [];
        }
        for (const button of buttons.filter(visible)) {
          const r = button.getBoundingClientRect();
          const x = Math.min(r.right, toast.right) - Math.max(r.left, toast.left);
          const y = Math.min(r.bottom, toast.bottom) - Math.max(r.top, toast.top);
          if (x > 1 && y > 1) {
            push(
              'toast-over-dialog',
              button,
              `a toast at ${Math.round(toast.left)}–${Math.round(toast.right)} × ` +
                `${Math.round(toast.top)}–${Math.round(toast.bottom)}px covers this dialog action`,
            );
          }
        }
      }
    }

    // (i) QA R108-04: a hint is read whole. A placeholder does not wrap, so it must fit its field;
    // a hint or helper text wraps, so nothing may cut it (an ellipsis, a line clamp, a hidden
    // overflow on itself or on a box around it).
    const TEXT_INPUTS = new Set([
      '',
      'text',
      'search',
      'email',
      'tel',
      'url',
      'number',
      'password',
    ]);
    document.querySelectorAll<HTMLInputElement>('input[placeholder]').forEach((input) => {
      const placeholder = input.placeholder.replace(/\s+/g, ' ').trim();
      if (!placeholder || input.value) return;
      const type = (input.getAttribute('type') ?? '').toLowerCase();
      if (!TEXT_INPUTS.has(type) || !visible(input)) return;
      // Measured as the field lays it out: the placeholder typed in, in the placeholder's font, then
      // taken out again (no event fires). A search field keeps room for its clear button, a padded
      // field for its icons; a font measured on its own knows neither. The text is measured 6 %
      // larger: a phone's fallback font runs wider than this machine's (QA R108-04: the price-change
      // reason fit here and was cut on the tester's phone), so a hint must fit with that to spare.
      const ph = getComputedStyle(input, '::placeholder');
      const inline = input.getAttribute('style');
      input.style.fontStyle = ph.fontStyle;
      input.style.fontWeight = ph.fontWeight;
      input.style.fontSize = `${(parseFloat(ph.fontSize) || 14) * 1.06}px`;
      input.style.fontFamily = ph.fontFamily;
      input.style.letterSpacing = ph.letterSpacing;
      if (type === 'password' || type === 'number') input.type = 'text';
      input.value = placeholder;
      const text = input.scrollWidth;
      const room = input.clientWidth;
      input.value = '';
      if (type === 'password' || type === 'number') input.type = type;
      if (inline === null) input.removeAttribute('style');
      else input.setAttribute('style', inline);
      if (text > room + 1) {
        push(
          'clipped-hint',
          input,
          `placeholder « ${placeholder} » needs ${text}px, the field shows ${room}px`,
        );
      }
    });
    const described = new Set<Element>();
    document.querySelectorAll('[aria-describedby]').forEach((field) => {
      for (const id of (field.getAttribute('aria-describedby') ?? '').split(/\s+/)) {
        const hint = id ? document.getElementById(id) : null;
        if (hint) described.add(hint);
      }
    });
    const HINT_CLASS = /(^|[\s_-])[\w-]*(hint|help|helper)[\w-]*(\s|$)/i;
    const hints = new Set<Element>(described);
    document.querySelectorAll('small, [class*="hint"], [class*="help"]').forEach((el) => {
      if (
        el.tagName === 'SMALL' ||
        HINT_CLASS.test(typeof el.className === 'string' ? el.className : '')
      ) {
        hints.add(el);
      }
    });
    hints.forEach((el) => {
      if (!(el instanceof HTMLElement)) return;
      if (/material-(symbols|icons)/.test(el.className)) return;
      if (['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON'].includes(el.tagName)) return;
      if (!(el.textContent ?? '').trim() || !visible(el)) return;
      const st = getComputedStyle(el);
      const block = st.display !== 'inline' && st.display !== 'contents';
      const cutX =
        block &&
        el.scrollWidth > el.clientWidth + 1 &&
        el.clientWidth > 0 &&
        (st.textOverflow === 'ellipsis' ||
          (st.overflowX !== 'visible' && st.overflowX !== 'auto' && st.overflowX !== 'scroll'));
      const cutY =
        block &&
        el.scrollHeight > el.clientHeight + 1 &&
        el.clientHeight > 0 &&
        st.overflowY !== 'visible' &&
        st.overflowY !== 'auto' &&
        st.overflowY !== 'scroll';
      if (cutX || cutY) {
        push(
          'clipped-hint',
          el,
          `hint cut ${cutX ? `sideways (${el.scrollWidth}px of text in ${el.clientWidth}px, ` + `white-space ${st.whiteSpace}, text-overflow ${st.textOverflow})` : `below (${el.scrollHeight}px of text in ${el.clientHeight}px)`}`,
        );
        return;
      }
      const rect = el.getBoundingClientRect();
      for (let anc = el.parentElement; anc && anc !== document.body; anc = anc.parentElement) {
        const ox = getComputedStyle(anc).overflowX;
        if (ox === 'visible') continue;
        if (ox === 'auto' || ox === 'scroll') break;
        const box = anc.getBoundingClientRect();
        const left = box.left + anc.clientLeft;
        if (rect.right > left + anc.clientWidth + 1 || rect.left < left - 1) {
          push('clipped-hint', el, `hint cut by ${describe(anc)} (overflow-x ${ox})`);
        }
        break;
      }
    });

    return out as LayoutOffender[];
  });
}

/**
 * r104 (Low): a field inside a bordered box (a search box: icon, then field) shows ONE border and ONE
 * focus ring. Every visible field whose parent or grandparent is a box drawn with a border all round
 * and hugging the field is focused in turn: the field must not be boxed itself (a box in a box), must
 * draw no outline or shadow of its own when focused (a ring inside the box), and the box must show
 * that it holds the focus. Focus moves, so this runs apart from auditLayout, after it.
 */
export async function auditNestedBorders(page: Page): Promise<LayoutOffender[]> {
  return page.evaluate(() => {
    const out: { kind: string; selector: string; detail: string }[] = [];
    const drawn = (s: CSSStyleDeclaration, side: string) =>
      Number.parseFloat(s.getPropertyValue(`border-${side}-width`)) > 0 &&
      s.getPropertyValue(`border-${side}-style`) !== 'none' &&
      !/rgba\(0, 0, 0, 0\)|transparent/.test(s.getPropertyValue(`border-${side}-color`));
    const boxed = (s: CSSStyleDeclaration) =>
      ['top', 'right', 'bottom', 'left'].every((side) => drawn(s, side));
    const name = (el: Element) =>
      [el.tagName.toLowerCase(), ...Array.from(el.classList).filter((c) => !c.startsWith('ng-'))]
        .slice(0, 3)
        .join('.');
    const fields = Array.from(
      document.querySelectorAll<HTMLElement>(
        "input:not([type='checkbox'], [type='radio'], [type='range'], [type='file'], [type='hidden'], [type='color']), select, textarea",
      ),
    ).filter((f) => {
      const r = f.getBoundingClientRect();
      return r.width > 2 && r.height > 2 && !f.closest('[hidden], [aria-hidden="true"]');
    });
    const before = document.activeElement as HTMLElement | null;
    for (const field of fields) {
      const own = field.getBoundingClientRect();
      let box: Element | null = null;
      for (
        let up = field.parentElement, depth = 0;
        up && depth < 2;
        up = up.parentElement, depth++
      ) {
        const r = up.getBoundingClientRect();
        if (boxed(getComputedStyle(up)) && r.height < own.height + 28) {
          box = up;
          break;
        }
      }
      if (!box) continue;
      const where = `${name(box)} > ${name(field)}`;
      if (boxed(getComputedStyle(field))) {
        out.push({
          kind: 'nested-border',
          selector: where,
          detail: 'a bordered field in a bordered box',
        });
        continue;
      }
      const look = (s: CSSStyleDeclaration) =>
        `${s.outlineStyle} ${s.outlineWidth}|${s.boxShadow}|${s.borderTopColor}`;
      const rest = look(getComputedStyle(box));
      field.focus({ preventScroll: true });
      const f = getComputedStyle(field);
      if (
        (f.outlineStyle !== 'none' && Number.parseFloat(f.outlineWidth) > 0) ||
        f.boxShadow !== 'none'
      ) {
        out.push({
          kind: 'nested-border',
          selector: where,
          detail: `focused, the field draws its own ring (outline ${f.outlineStyle}, shadow ${f.boxShadow}) inside its box`,
        });
      }
      if (look(getComputedStyle(box)) === rest) {
        out.push({
          kind: 'nested-border',
          selector: where,
          detail: 'focused, the box shows no focus',
        });
      }
      field.blur();
    }
    before?.focus?.({ preventScroll: true });
    return out as LayoutOffender[];
  });
}

/**
 * QA R105-01 / R105-02 (`left-edge`, at a phone width): a stacked page header or filter bar reads
 * from one left edge. A page header that the shared phone rule turns into a column must not centre
 * its blocks (/on-call: title, icon and refresh button each at their own indent above the filters),
 * and in a filter bar (.filter-bar, .filters-bar) each field starts at the bar's left edge and
 * fills the line (/mortality's « Du / Au » side by side, /lab-outbox's select after its label,
 * /on-call's dates at a desktop width). Buttons and chips may still wrap side by side.
 */
export async function auditLeftEdges(page: Page): Promise<LayoutOffender[]> {
  return page.evaluate(() => {
    const out: { kind: string; selector: string; detail: string }[] = [];
    const visible = (el: Element) => {
      const r = el.getBoundingClientRect();
      return r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden';
    };
    const name = (el: Element) =>
      [el.tagName.toLowerCase(), ...Array.from(el.classList).filter((c) => !c.startsWith('ng-'))]
        .slice(0, 3)
        .join('.');
    // #1709 review: the content box, inside the border as well as the padding.
    const contentEdges = (el: Element) => {
      const r = el.getBoundingClientRect();
      const s = getComputedStyle(el);
      const px = (v: string) => Number.parseFloat(v) || 0;
      return {
        left: r.left + px(s.borderLeftWidth) + px(s.paddingLeft),
        right: r.right - px(s.borderRightWidth) - px(s.paddingRight),
      };
    };
    for (const header of document.querySelectorAll('.page-header')) {
      if (!visible(header)) continue;
      const s = getComputedStyle(header);
      if (s.display !== 'flex' || !s.flexDirection.startsWith('column')) continue;
      const { left } = contentEdges(header);
      for (const child of Array.from(header.children).filter(visible)) {
        const off = child.getBoundingClientRect().left - left;
        if (Math.abs(off) > 2) {
          out.push({
            kind: 'left-edge',
            selector: name(child),
            detail: `stacked page header: starts ${Math.round(off)}px from its left edge`,
          });
        }
      }
    }
    const loose =
      'button, a, .btn, [class*="btn"], [class*="chip"], [class*="pill"], [class*="badge"]';
    const searchy = '.search-box, .search-bar, .search-input-wrap, [class*="search"]';
    const control =
      'input:not([type="checkbox"], [type="radio"], [type="hidden"]), select, textarea';
    for (const bar of document.querySelectorAll('.filter-bar, .filters-bar')) {
      if (!visible(bar) || bar.closest('[role="dialog"], .modal, .modal-content')) continue;
      const { left, right } = contentEdges(bar);
      const fields = Array.from(bar.children).filter(
        (c) =>
          visible(c) &&
          !c.matches(loose) &&
          !c.matches('.material-symbols-outlined, .material-icons'),
      );
      for (const field of fields) {
        const r = field.getBoundingClientRect();
        if (Math.abs(r.left - left) > 2) {
          out.push({
            kind: 'left-edge',
            selector: `${name(bar)} > ${name(field)}`,
            detail: `filter field starts ${Math.round(r.left - left)}px from the bar's left edge`,
          });
        } else if (Math.abs(right - r.right) > 2) {
          out.push({
            kind: 'left-edge',
            selector: `${name(bar)} > ${name(field)}`,
            detail:
              right > r.right
                ? `filter field stops ${Math.round(right - r.right)}px short of the bar's right edge`
                : `filter field runs ${Math.round(r.right - right)}px past the bar's right edge`,
          });
        }
      }
      // #1709 review: a full-width wrapper (a label, a field group) may still hold a short or
      // indented control, so each control inside a field is measured, and so is every wrapper
      // between it and the field (#1710 review: a narrow wrapper round a full-width select), each
      // against the content box of the element holding it (a padded card such as /mortality's
      // .filter-row keeps its own inset). A search box inside the field keeps its icon beside its
      // input, and an element sharing its line with another control or a button, bare or wrapped
      // (a date-and-time pair, a date field's calendar), is not held to its parent's width.
      const action = `${loose}, ${control}`;
      // #1713 review: the line is the control's own (`line`), not the wrapper's, all the way up:
      // a narrow wrapper spanning two rows does not share the control's line with a button that
      // sits beside its second row.
      const sharesLine = (node: Element, parent: Element, line: DOMRect) => {
        const r = line;
        // #1713 review: the line is shared with a control or button itself, measured on its own
        // box: a wrapper spanning two rows with its button on the second shares nothing with
        // the first.
        return Array.from(parent.children).some((sib) => {
          // #1713 review: a wrapper with no box of its own (display: contents) still holds a
          // visible button; visibility is tested on the action, not on the wrapper.
          if (sib === node) return false;
          const actions = [
            ...(sib.matches(action) ? [sib] : []),
            ...Array.from(sib.querySelectorAll(action)),
          ].filter(visible);
          return actions.some((a) => {
            const o = a.getBoundingClientRect();
            return o.top < r.bottom - 1 && o.bottom > r.top + 1;
          });
        });
      };
      const reported = new Set<Element>();
      for (const field of fields) {
        for (const el of Array.from(field.querySelectorAll(control))) {
          if (!visible(el)) continue;
          const search = el.closest(searchy);
          if (search && (search === field || field.contains(search))) continue;
          const line = el.getBoundingClientRect();
          for (let node: Element = el; node !== field && node.parentElement;) {
            const parent: Element = node.parentElement;
            if (!reported.has(node) && !sharesLine(node, parent, line)) {
              const r = node.getBoundingClientRect();
              const edge = contentEdges(parent);
              const where = `${name(bar)} > … ${name(node)}`;
              let detail = '';
              if (Math.abs(r.left - edge.left) > 2) {
                detail = `filter control starts ${Math.round(r.left - edge.left)}px from its field's left edge`;
              } else if (Math.abs(edge.right - r.right) > 2) {
                detail =
                  edge.right > r.right
                    ? `filter control stops ${Math.round(edge.right - r.right)}px short of its field's right edge`
                    : `filter control runs ${Math.round(r.right - edge.right)}px past its field's right edge`;
              }
              if (detail) {
                reported.add(node);
                out.push({ kind: 'left-edge', selector: where, detail });
                break;
              }
            }
            node = parent;
          }
        }
      }
    }
    return out as LayoutOffender[];
  });
}

export const LAYOUT_WIDTHS = [1366, 1024, 768, 390] as const;

/**
 * r104 (Low): a populated list is also measured at 1440 and 1280 px. A page's desktop-only rules
 * (a column's min-width, a button label kept on one line) start at 1280 or 1440, and the pinned
 * « Actions » column covered « Prescripteur » on /pharmacy/dispensing at 1440 while 1366 and 1024
 * were measured clean.
 */
export const TABLE_WIDTHS = [1440, 1366, 1280, 1024, 768, 390] as const;

/**
 * The screen height each width is measured at. QA D2938 (r66): 1366 is the
 * 1366×768 laptop the wards use, not a 900 px desktop: a dialog that fits in
 * 900 px can still put its Save button under a laptop's screen. A phone is
 * 390×844.
 */
export function heightFor(width: number): number {
  if (width < 600) return 844;
  return width === 1366 ? 768 : 900;
}

/** Run the audit at every width, resizing in place (no reload: keeps the guard fast). */
export async function auditAtWidths(
  page: Page,
  where: string,
  widths: readonly number[] = LAYOUT_WIDTHS,
): Promise<{ where: string; width: number; offender: LayoutOffender }[]> {
  const found: { where: string; width: number; offender: LayoutOffender }[] = [];
  for (const width of widths) {
    await page.setViewportSize({ width, height: heightFor(width) });
    // A phone opens with the navigation drawer closed; resizing a desktop page
    // down leaves it open over the content. Close it as a phone user would.
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    // A drawer sliding in is measured where it lands, not mid-flight.
    await page.evaluate(() =>
      Promise.race([
        Promise.all(document.getAnimations().map((a) => a.finished.catch(() => undefined))),
        new Promise((r) => setTimeout(r, 1500)),
      ]),
    );
    // Two frames: one for the resize, one for any ResizeObserver-driven re-layout.
    await page.evaluate(
      () => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))),
    );
    for (const offender of await auditLayout(page)) found.push({ where, width, offender });
  }
  return found;
}

export function formatOffenders(
  list: { where: string; width: number; offender: LayoutOffender }[],
): string {
  return list
    .map(
      (o) =>
        `[${o.offender.kind}] ${o.where} @${o.width}px: ${o.offender.selector} — ${o.offender.detail}`,
    )
    .join('\n');
}
