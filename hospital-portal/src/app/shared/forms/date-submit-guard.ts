import { dateFieldProblem } from './date-text';
import { focusFirstInvalid } from './invalid-fields';
import { timeFieldProblem } from './time-text';

/**
 * r100 review (#1667): a date field keeps the last VALID day in the model while its text is half
 * typed or impossible (`31/02/2027`), so a submit that reads the model would send the old day while
 * the screen shows a refused one (a wrong stock expiry). Every committing button of a form that
 * holds such a field is refused, here, before any handler runs: the field says why
 * (`.invalid-field-msg`, `aria-invalid`) and takes the focus.
 */

/**
 * The date and time fields of `root` that are rendered, enabled and hold text the field refuses:
 * not a real day or time, or (for a day typed this session) outside its `min`/`max`; a stored day
 * under a bound is exempt. QA R101-06: a time field (`appTimeField`) holds a form as a date field does.
 */
export function invalidDateInputs(root: ParentNode | null | undefined): HTMLInputElement[] {
  if (!root) return [];
  return [...refusedDateTexts(root), ...halfFilledPairs(root)];
}

/**
 * QA R101-06 review: a date-and-time pair with one half filled and the other empty holds no model
 * value (as the native input held none), so a form would send no time at all and the server would
 * take « now ». The empty half is refused, as a draft the field refuses is; a wholly empty
 * optional pair is not.
 */
function halfFilledPairs(root: ParentNode): HTMLInputElement[] {
  const out: HTMLInputElement[] = [];
  for (const pair of Array.from(root.querySelectorAll<HTMLElement>('[data-date-time-field]'))) {
    const halves = Array.from(pair.querySelectorAll<HTMLInputElement>('input')).filter(
      (el) => !el.disabled,
    );
    if (pair.closest('[hidden]') !== null || halves.length !== 2) continue;
    const empty = halves.filter((el) => el.value.trim() === '');
    if (empty.length === 1) out.push(empty[0]);
  }
  return out;
}

function refusedDateTexts(root: ParentNode): HTMLInputElement[] {
  return Array.from(
    root.querySelectorAll<HTMLInputElement>('input[data-date-field], input[data-time-field]'),
  ).filter(
    (el) =>
      !el.disabled &&
      el.closest('[hidden]') === null &&
      (el.hasAttribute('data-time-field')
        ? timeFieldProblem(el)
        : dateFieldProblem(el, el.hasAttribute('data-date-edited'))) !== null,
  );
}

/** Shows each refused field's message (as when it is left) and focuses the first. True when any. An empty half of a pair is marked by its pair. */
export function refuseInvalidDates(
  root: ParentNode | null | undefined,
  bad: readonly HTMLInputElement[] = invalidDateInputs(root),
  focus = true,
): boolean {
  if (bad.length === 0) return false;
  for (const el of bad) el.dispatchEvent(new Event('blur'));
  if (focus) {
    focusFirstInvalid(
      root,
      bad.map((el) => el.id),
    );
  }
  return true;
}

const CONTAINERS =
  'form, dialog, [role="dialog"], [role="alertdialog"], [aria-modal="true"], .modal, [appModalDialog], [appDialogA11y], [appDialogFocus], [data-submit-scope], [data-date-guard-region]';

/** A dismissal word: Annuler, Fermer, Retour, Cancel, Close, Back (also an i18n key's last segment). */
const DISMISS_WORD =
  /^(?:.*\.)?(?:annuler|fermer|retour|cancel|close|dismiss|back|cancelar|cerrar|volver)$/i;
const DISMISS_LABEL = /\b(?:close|fermer|annuler|cancel|retour|back|cerrar|cancelar|volver)\b/i;

/**
 * Default-deny: while a region holds a date draft the field refuses, EVERY button click and form
 * submit in it is refused, except a control that only dismisses or navigates: it keeps working so
 * the reader can always back out. Such a button is marked `data-date-guard="allow"`; the guard also
 * recognises the usual shapes (close crosses, Annuler / Fermer / Retour, dialog-close attributes,
 * tabs and disclosure toggles). A save that does not look like any of these is therefore refused
 * by default, never let through by a missing class.
 *
 * A filter bar's « Effacer les filtres » is marked `data-date-guard="clear"`: it is never refused,
 * and the drafts the fields refuse are emptied first (see `clearRefusedDates`).
 */
export function isDismissal(button: HTMLElement): boolean {
  if (button.getAttribute('data-date-guard') === 'allow') return true;
  if (
    button.hasAttribute('mat-dialog-close') ||
    button.hasAttribute('data-dismiss') ||
    button.hasAttribute('data-bs-dismiss')
  )
    return true;
  if (/\b(?:btn-close|close|close-btn|modal-close)\b/.test(button.className)) return true;
  const role = button.getAttribute('role');
  if (
    role === 'tab' ||
    button.hasAttribute('aria-expanded') ||
    button.hasAttribute('aria-selected')
  )
    return true;
  const label = button.getAttribute('aria-label') ?? '';
  if (label && DISMISS_LABEL.test(label)) return true;
  const text = (button.textContent ?? '').replace(/\s+/g, ' ').trim();
  return text !== '' && DISMISS_WORD.test(text);
}

/**
 * The part of the page a button commits: its form, its dialog, or a section marked
 * `data-date-guard-region` (as `data-submit-scope` marks one for the submit guard). Never a guess
 * from the surrounding markup: a header button must not be held by an unrelated filter field
 * elsewhere on the page. A button outside every region commits nothing the guard knows of.
 */
export function commitRegion(button: HTMLElement): HTMLElement | null {
  return button.closest<HTMLElement>(CONTAINERS);
}

/**
 * QA R101-12: a « clear filters » button resets the model, but a refused draft never reached the
 * model, so its text (and its message) would stay on screen over an empty filter. Each refused
 * field of the region is emptied through the field itself, as if the reader had cleared it.
 */
export function clearRefusedDates(root: ParentNode | null | undefined): void {
  // Review of #1674: a refused half of a date-and-time pair empties the whole pair. Its model is
  // already '' (a pair holds both halves or nothing), so the reset writes no new value and the
  // other half, typed but never sent, would stay on screen over the cleared filter.
  const fields = new Set<HTMLInputElement>();
  for (const el of invalidDateInputs(root)) {
    const pair = el.closest<HTMLElement>('[data-date-time-field]');
    const halves = pair ? Array.from(pair.querySelectorAll<HTMLInputElement>('input')) : [el];
    for (const half of halves) fields.add(half);
  }
  for (const el of fields) {
    if (el.value === '') continue;
    el.value = '';
    el.dispatchEvent(new Event('input', { bubbles: true }));
  }
}

let listeners = 0;

function onClick(event: Event): void {
  const target = event.target instanceof Element ? event.target.closest('button') : null;
  if (!target || target.disabled) return;
  if (target.getAttribute('data-date-guard') === 'clear') {
    clearRefusedDates(commitRegion(target));
    return;
  }
  if (isDismissal(target)) return;
  const region = commitRegion(target);
  const bad = invalidDateInputs(region);
  if (bad.length === 0) return;
  event.preventDefault();
  event.stopImmediatePropagation();
  refuseInvalidDates(region, bad);
}

function onSubmit(event: Event): void {
  const form = event.target instanceof HTMLFormElement ? event.target : null;
  const bad = invalidDateInputs(form);
  if (bad.length === 0) return;
  event.preventDefault();
  event.stopImmediatePropagation();
  refuseInvalidDates(form, bad);
}

/** One capture listener pair for the whole document, while any date field exists (ref-counted). */
export function holdDateSubmitGuard(): () => void {
  if (listeners++ === 0) {
    document.addEventListener('click', onClick, true);
    document.addEventListener('submit', onSubmit, true);
  }
  let released = false;
  return () => {
    if (released) return;
    released = true;
    if (--listeners === 0) {
      document.removeEventListener('click', onClick, true);
      document.removeEventListener('submit', onSubmit, true);
    }
  };
}
