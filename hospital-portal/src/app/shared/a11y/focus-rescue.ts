/**
 * QA D1202 / D1198 / D1199 / D1197 (round 22; the D1146 / D1125 class of
 * rounds 20–21): after a submit, a panel toggle or a close, the keyboard fell
 * to the page body. The next Tab started again from the top of the page, and
 * a screen reader announced nothing.
 *
 * Every instance was the same event: the control that held focus went away
 * (a submitted dialog closed and the row that opened it was re-rendered; the
 * "Configurer TOTP" button was replaced by the QR panel; the recall's
 * "Fermer" left with its row; "Révoquer" removed the family member). Round
 * 20 and 21 fixed the screens they named, one handler at a time, and the next
 * round found the class on the screens nobody had named.
 *
 * So this is one choke point for the whole portal, installed at bootstrap
 * (app.config.ts): when the focused element is REMOVED from the page (or
 * disabled) and focus lands on the body, focus moves to the nearest part of
 * the page that is still there — the closest surviving ancestor of the
 * element that had it (a table, a card, a dialog), made focusable for the
 * script only (`tabindex="-1"`, no visible tab stop) — so the next Tab goes to
 * the next control in that place. A disabled control that is enabled again
 * (a submit button that disabled itself while saving) gets the focus back.
 *
 * It never takes focus the reader moved on purpose: a click on the page
 * background (focus leaves an element that is still there) disarms it until
 * the next focus. Screens that know a better target (the panel that replaced
 * the button) still focus it themselves; this runs after them and only when
 * focus is on the body.
 *
 * `scripts/lib/focus-after-action.test.mjs` fails the build if app.config.ts
 * stops installing it.
 *
 * QA D1220 (round 23): the place the rescue moves focus to is a STAND-IN, not
 * a destination. An inline editor closed by Escape or "Abandonner" knows the
 * real target (its pencil, rendered again a tick later), but it saw focus
 * already on the rescued price cell (TD) or lines TBODY — "not the body" —
 * and gave up. `focusFell()` answers "did the keyboard fall?" for every late
 * return: focus on the body OR still on a stand-in counts as fallen.
 *
 * QA D1283 / D1284 (round 27; the D1004 / D1260 / D1270 sibling): after a
 * SUCCESSFUL dialog action the screen reloads its list under a loading flag
 * (`@if (!loading())`), so the opener (the row's "Donner", the lab order's
 * void button) is destroyed with the whole table, the nearest surviving
 * ancestor is the page component itself, and focus ended on
 * `APP-NURSE-STATION` / `APP-LAB` (or the eMAR's `SECTION`). Escape worked
 * because nothing reloads on a cancel. Two rules, for every dialog of the
 * portal at once:
 *
 * - the control that was lost is AWAITED: when the list comes back, its twin
 *   (the same control of the same row: {@link FocusKey}) takes focus; if the
 *   control left its row (the dose was given, the order voided), the row's
 *   first action does;
 * - until then focus waits on a stand-in that is never a component host
 *   (`app-…`): the place the panel named (`data-focus-return`, selectors
 *   tried in order, `||`-separated: the active tab, the filter), else the
 *   page's heading (`h1` / `h2`). When the row never comes back (the order
 *   left the list), the stand-in is where focus stays.
 *
 * The dialog directives hand their opener to {@link awaitReturn} when it is
 * not on the page as they close (focus-return.ts `restoreFocus`).
 *
 * QA r117 RT-G defect 1 (the focus trap of a refused date): a control the
 * reader LEAVES (Tab, a click on the next field) is not a control that was
 * lost. A field that draws its message as it is left (the shared date and
 * time fields, any `(blur)` handler that changes the page) woke the observer
 * between the `blur` and the `focus` of the next field, while the document's
 * active element is the body: the rescue read that as "focus fell" and put
 * focus back in the field being left, so the next keystrokes went into the
 * date. A `blur` of a control that is still on the page and still enabled is
 * the reader (or a screen) moving on: the rescue stays out until the move has
 * ended ({@link leaving}). A control that blurs because it was disabled or
 * removed is still rescued as before.
 */

import { topLayerHost } from './overlay-stack';

/** The ancestors of the focused element, nearest first, recorded while it is on the page. */
let trail: HTMLElement[] = [];
/** The element that had focus. */
let held: HTMLElement | null = null;
/** False after the reader moved focus off a still-present element to the page on purpose. */
let armed = false;
let installedOn: Document | null = null;
/** The element focus was moved to as a stand-in (a surviving ancestor), until anything else takes focus. */
let standIn: HTMLElement | null = null;
let observer: MutationObserver | null = null;
/**
 * The control focus is leaving on purpose (QA r117): it blurred while still on
 * the page and enabled. Until the move ends (the next focus, or the end of the
 * task) the rescue does nothing: focus is on its way somewhere, not lost.
 */
let leaving: HTMLElement | null = null;
const listeners: [string, EventListener, boolean][] = [];

/**
 * What identifies a control across a re-render (QA D1283): the same tag, the
 * same id / test id, or the same name and text, in the row with the same
 * signature. Taken while the control is on the page.
 */
export interface FocusKey {
  readonly tag: string;
  readonly id: string;
  readonly testid: string;
  readonly name: string;
  readonly row: string | null;
  /** Where a panel said focus goes when this control leaves (`data-focus-return`). */
  readonly returnTo: readonly string[];
}

/** A row of a list or table: its controls are told apart by the row's signature. */
const ROW = '[data-row-key], tr, li, [role="row"]';
const FOCUSABLE = [
  'button:not([disabled])',
  'a[href]',
  'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex="0"]',
].join(', ');
/** How long a lost control is awaited (a reload over a slow network included). */
const AWAIT_MS = 15_000;

/**
 * The control lost with the last removal, or handed over by a closing dialog.
 * `old`: for a control the rescue saw removed (not a dialog's opener), the
 * elements already on the page then — never its twin, so a same-named button
 * elsewhere on the page cannot take the focus.
 */
let awaited: { keys: FocusKey[]; until: number; old: WeakSet<Element> | null } | null = null;
/** The key of {@link held}, taken when it received focus (its row may be gone later). */
let heldKey: FocusKey | null = null;

const squash = (text: string | null | undefined): string =>
  (text ?? '').replaceAll(/\s+/g, ' ').trim().slice(0, 160);

function nameOf(el: Element): string {
  const label = el.getAttribute('aria-label') ?? el.getAttribute('title') ?? '';
  return `${squash(label)}|${squash(el.textContent)}`;
}

function rowSignature(row: Element): string {
  const key = row.getAttribute('data-row-key');
  if (key) return `key:${key}`;
  // A table row: its first two cells (patient and drug, order number and patient).
  if (row.tagName === 'TR') {
    return [...row.children]
      .slice(0, 2)
      .map((c) => squash(c.textContent))
      .join(' | ');
  }
  return squash(row.firstElementChild?.textContent ?? row.textContent);
}

/** The key of `el`, taken while it is on the page. */
export function focusKeyOf(el: HTMLElement): FocusKey {
  const row = el.closest(ROW);
  const hint = el.closest('[data-focus-return]')?.getAttribute('data-focus-return') ?? '';
  return {
    tag: el.tagName,
    id: el.id,
    testid: el.getAttribute('data-testid') ?? '',
    name: nameOf(el),
    row: row && row !== el ? rowSignature(row) : null,
    returnTo: hint
      .split('||')
      .map((x) => x.trim())
      .filter((x) => x !== ''),
  };
}

function usable(el: Element): el is HTMLElement {
  return (
    el instanceof HTMLElement &&
    el.isConnected &&
    !isDisabled(el) &&
    el.closest('[hidden]') === null
  );
}

function isNew(el: Element): boolean {
  return !awaited?.old?.has(el);
}

function sameControl(el: HTMLElement, key: FocusKey): boolean {
  if (key.id) return el.id === key.id;
  if (key.testid) return el.dataset['testid'] === key.testid;
  return nameOf(el) === key.name;
}

function firstMatch(doc: Document, selector: string): HTMLElement | null {
  try {
    return [...doc.querySelectorAll(selector)].find(usable) ?? null;
  } catch {
    // A malformed hint is ignored, never thrown into the page.
    return null;
  }
}

/** The same control in the same row, or (gone from its row) the row's first action. */
function inSameRow(doc: Document, same: HTMLElement[], row: string): HTMLElement | null {
  const twin = same.find((el) => {
    const r = el.closest(ROW);
    return r !== null && rowSignature(r) === row;
  });
  if (twin) return twin;
  const again = [...doc.querySelectorAll(ROW)].find((r) => isNew(r) && rowSignature(r) === row);
  return again ? ([...again.querySelectorAll(FOCUSABLE)].find(usable) ?? null) : null;
}

/** The control of `key` on the page again, or (gone from its row) the row's next action. */
function twinOf(doc: Document, key: FocusKey): HTMLElement | null {
  const same = [...doc.querySelectorAll(key.tag)].filter(
    (el): el is HTMLElement => usable(el) && isNew(el) && sameControl(el, key),
  );
  if (key.row !== null) return inSameRow(doc, same, key.row);
  // Outside a row only an unambiguous control is the twin.
  return key.id || key.testid || same.length === 1 ? (same[0] ?? null) : null;
}

/** The first place a panel named for its lost controls (`data-focus-return`) that is on the page. */
function namedPlace(doc: Document): HTMLElement | null {
  for (const key of awaited?.keys ?? []) {
    for (const selector of key.returnTo) {
      const target = firstMatch(doc, selector);
      if (target) return target;
    }
  }
  return null;
}

/**
 * QA D1283: a closing dialog whose opener is not on the page (it is being
 * re-rendered with its list) hands its key here; when the twin is back and
 * focus has fallen (body or stand-in), the twin takes it.
 */
export function awaitReturn(keys: readonly FocusKey[]): void {
  if (keys.length === 0) return;
  awaited = { keys: [...keys], until: performance.now() + AWAIT_MS, old: null };
  armed = true;
}

/** Focuses the awaited control's twin if it is back; whether it did. */
function returnToTwin(doc: Document): boolean {
  if (!awaited) return false;
  if (performance.now() > awaited.until) {
    awaited = null;
    return false;
  }
  for (const key of awaited.keys) {
    const twin = twinOf(doc, key);
    if (twin) {
      awaited = null;
      twin.focus({ preventScroll: true });
      return true;
    }
  }
  return false;
}

/** A component's host element: a custom element (`app-lab`), or Angular's marks on a root. */
function isComponentHost(el: HTMLElement): boolean {
  return (
    el.tagName.includes('-') ||
    [...el.attributes].some((a) => a.name === 'ng-version' || a.name.startsWith('_nghost'))
  );
}

const HEADING = 'h1, h2, h3, h4, h5, h6, [role="heading"]';
/** An item of a list: a heading inside one titles that item, not the list around it. */
const ITEM = `${ROW}, [role="listitem"], [role="option"], [role="button"], article`;
/** Places announced by their role and name (a named dialog, landmark, region or table). */
const NAMED_ROLE =
  /^(?:dialog|alertdialog|region|navigation|complementary|form|search|table|grid|tabpanel)$/;
const NAMED_TAG = new Set(['DIALOG', 'NAV', 'ASIDE', 'SECTION', 'FORM', 'TABLE']);
/** An open dialog: focus never waits behind it while it is still on the page (QA D1298). */
const OPEN_DIALOG =
  '[role="dialog"][aria-modal="true"], [role="alertdialog"][aria-modal="true"], dialog[open]';

function hasName(el: HTMLElement): boolean {
  if (squash(el.getAttribute('aria-label')) !== '') return true;
  const ids = (el.getAttribute('aria-labelledby') ?? '').split(' ').filter((id) => id !== '');
  if (ids.some((id) => squash(el.ownerDocument.getElementById(id)?.textContent) !== ''))
    return true;
  return el.tagName === 'TABLE' && squash(el.querySelector('caption')?.textContent) !== '';
}

/** On the page, rendered (a `display: none` box has no client rects) and not hidden from assistive technology. */
function shown(el: HTMLElement): boolean {
  return (
    usable(el) && el.closest('[aria-hidden="true"]') === null && el.getClientRects().length > 0
  );
}

/**
 * QA D1297: a place a screen reader announces when it takes focus: a heading
 * with text, the page's main landmark, or a dialog, landmark, region or table
 * with a name. A bare `div`, `tbody` or list announces nothing.
 */
export function isNamedPlace(el: HTMLElement): boolean {
  if (el.matches(HEADING)) return squash(el.textContent) !== '';
  const role = el.getAttribute('role') ?? '';
  if (el.tagName === 'MAIN' || role === 'main') return true;
  return (NAMED_ROLE.test(role) || NAMED_TAG.has(el.tagName)) && hasName(el);
}

/** The heading that titles `place`: its first heading with text, not one inside an item of it. */
function headingOf(place: HTMLElement): HTMLElement | null {
  return (
    [...place.querySelectorAll<HTMLElement>(HEADING)].find((h) => {
      if (!shown(h) || squash(h.textContent) === '') return false;
      const item = h.parentElement?.closest(ITEM);
      return !item || item === place || !place.contains(item);
    }) ?? null
  );
}

/** The dialog on top of the page, still open (the one the keyboard belongs to). */
function topOpenDialog(doc: Document): HTMLElement | null {
  const top = topLayerHost();
  if (top && shown(top)) return top;
  return [...doc.querySelectorAll<HTMLElement>(OPEN_DIALOG)].filter(shown).at(-1) ?? null;
}

/**
 * QA D1297 / D1298 (round 28; the D1283 / D1004 sibling): where focus waits
 * when the control that had it is gone. Round 27 ruled out the page host but
 * still used the nearest surviving ancestor as it was, so focus rested on an
 * anonymous `div.portal-page`, a `tbody`, a board column or the chart's
 * container — and, with a detail dialog still open, on the page's H1 behind
 * it. Now, nearest first: the row the control sat in, if it survived (its
 * first action); then the nearest ancestor that is a named place, or that a
 * heading titles; never a place outside the dialog still open on top (that
 * dialog's own heading, else the dialog, instead); last, the page's heading
 * or main landmark. A component host is never a stand-in: its heading is.
 */
function standInFrom(doc: Document, places: HTMLElement[]): HTMLElement | null {
  const top = topOpenDialog(doc);
  const row = places.find((el) => el.matches(ROW));
  if (row && (!top || top.contains(row))) {
    const action = [...row.querySelectorAll(FOCUSABLE)].find(usable);
    if (action) return action;
  }
  for (const place of places) {
    if (top && !top.contains(place)) break;
    if (isNamedPlace(place) && !isComponentHost(place)) return place;
    const heading = headingOf(place);
    if (heading) return heading;
  }
  if (top) return headingOf(top) ?? top;
  const main = doc.querySelector<HTMLElement>('main, [role="main"]');
  return headingOf(main ?? doc.body) ?? main;
}

function onFocusIn(event: Event): void {
  const target = event.target;
  if (!(target instanceof HTMLElement) || target === target.ownerDocument.body) return;
  leaving = null;
  if (target !== standIn) {
    standIn = null;
    // Focus went somewhere on purpose (the reader, a screen, the twin itself).
    awaited = null;
    heldKey = focusKeyOf(target);
  }
  held = target;
  armed = true;
  trail = [];
  for (
    let el = target.parentElement;
    el && el !== target.ownerDocument.body;
    el = el.parentElement
  ) {
    trail.push(el);
  }
}

function stopAwaiting(): void {
  awaited = null;
}

/**
 * QA r117: `blur` comes first (before `focusout`, before the observer's
 * callback for anything a blur handler changed), so this is where a move is
 * told apart from a loss. Read at the event itself: a control disabled or
 * removed a moment ago is already disabled or off the page here.
 */
function onBlur(event: Event): void {
  const target = event.target;
  if (!(target instanceof HTMLElement) || !target.isConnected || isDisabled(target)) return;
  leaving = target;
  setTimeout(() => {
    if (leaving !== target) return;
    leaving = null;
    // Left to the page, and gone with its own blur (an inline editor that
    // closes when left): nothing took focus, so it is rescued now.
    if (!target.isConnected) rescueFocus(target.ownerDocument);
  }, 0);
}

function onFocusOut(event: Event): void {
  const target = event.target;
  if (!(target instanceof HTMLElement)) return;
  // Decided after the event: removed elements fire focusout in some browsers.
  setTimeout(() => {
    const doc = target.ownerDocument;
    if (
      held === target &&
      target.isConnected &&
      !isDisabled(target) &&
      doc.activeElement === doc.body
    ) {
      armed = false;
    }
  }, 0);
}

function isDisabled(el: HTMLElement): boolean {
  return (el as HTMLButtonElement).disabled === true || el.closest('[inert]') !== null;
}

function focusPlace(el: HTMLElement): void {
  if (!el.hasAttribute('tabindex') && !el.matches('a[href], button, input, select, textarea')) {
    el.setAttribute('tabindex', '-1');
  }
  // Marked before focusing: the focusin it fires must not clear it.
  standIn = el;
  el.focus({ preventScroll: true });
}

/**
 * Moves focus to `el` as a stand-in: a later, more precise return (the
 * control that opened an inline form, rendered again) still takes over.
 */
export function focusStandIn(el: HTMLElement): void {
  focusPlace(el);
}

/**
 * QA D1220: has the keyboard fallen — on the page body, or still on a
 * stand-in the rescue (or `focusStandIn`) put it on? A late focus return
 * (an inline form's opener, a row editor's pencil) goes ahead only then, so
 * it never takes focus the reader moved on purpose, and never yields to a
 * stand-in.
 */
export function focusFell(doc: Document = document): boolean {
  const active = doc.activeElement;
  // Focus moved on from the stand-in (even with no rescue installed to see it).
  if (standIn !== null && active !== standIn) standIn = null;
  return active === null || active === doc.body || (standIn !== null && active === standIn);
}

/** Runs after the page changed: rescues focus that fell to the body. */
export function rescueFocus(doc: Document = document): void {
  if (!armed || leaving !== null) return;
  // QA D1283: the lost control is back (its list reloaded): focus returns to
  // it; or the place its panel named has appeared: a better stand-in.
  if (awaited && focusFell(doc)) {
    if (returnToTwin(doc)) return;
    const named = namedPlace(doc);
    if (named && named !== standIn) {
      focusPlace(named);
      return;
    }
  }
  if (!held) return;
  const active = doc.activeElement;
  if (active !== null && active !== doc.body) return;
  if (held.isConnected) {
    // Still on the page: back to it once it can take focus again.
    if (!isDisabled(held)) held.focus({ preventScroll: true });
    return;
  }
  if (!awaited && heldKey) {
    const key = heldKey;
    awaited = {
      keys: [key],
      until: performance.now() + AWAIT_MS,
      old: new WeakSet(doc.querySelectorAll(`${key.tag}, ${ROW}`)),
    };
  }
  if (returnToTwin(doc)) return;
  // A stand-in while the list reloads: the place the panel named (the active
  // tab, the filter), else the nearest surviving part of the page. The twin
  // still takes over when it is back.
  const named = namedPlace(doc);
  if (named) {
    focusPlace(named);
    return;
  }
  const places = trail.filter((el) => el.isConnected && !el.closest('[inert]'));
  const place = standInFrom(doc, places);
  if (place) focusPlace(place);
}

/** Installs the rescue on `doc` (once). */
export function installFocusRescue(doc: Document = document): void {
  if (installedOn === doc || typeof MutationObserver === 'undefined') return;
  uninstallFocusRescue();
  installedOn = doc;
  const add = (type: string, fn: EventListener) => {
    doc.addEventListener(type, fn, true);
    listeners.push([type, fn, true]);
  };
  add('focusin', onFocusIn);
  add('blur', onBlur);
  add('focusout', onFocusOut);
  // The reader acting (a click, a key) ends any wait for a lost control.
  add('pointerdown', stopAwaiting);
  add('keydown', stopAwaiting);
  observer = new MutationObserver(() => rescueFocus(doc));
  observer.observe(doc.body, {
    childList: true,
    subtree: true,
    attributes: true,
    attributeFilter: ['disabled', 'inert', 'hidden'],
  });
}

/** The document the rescue is installed on (the app-start wiring spec reads it). */
export function focusRescueInstalledOn(): Document | null {
  return installedOn;
}

/** Test seam: removes the rescue and forgets what it held. */
export function uninstallFocusRescue(): void {
  if (installedOn) {
    for (const [type, fn, capture] of listeners) installedOn.removeEventListener(type, fn, capture);
  }
  listeners.length = 0;
  observer?.disconnect();
  observer = null;
  installedOn = null;
  standIn = null;
  trail = [];
  held = null;
  heldKey = null;
  awaited = null;
  armed = false;
  leaving = null;
}
