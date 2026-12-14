import { dateFieldProblem } from './date-text';
import { focusFirstInvalid } from './invalid-fields';

/**
 * r100 review (#1667): a date field keeps the last VALID day in the model while its text is half
 * typed or impossible (`31/02/2027`), so a submit that reads the model would send the old day while
 * the screen shows a refused one (a wrong stock expiry). Every committing button of a form that
 * holds such a field is refused, here, before any handler runs: the field says why
 * (`.invalid-field-msg`, `aria-invalid`) and takes the focus.
 */

/** The date fields of `root` that are rendered, enabled and hold text that is not a real day (a bound is the form's own rule: a stored past day may sit under a `min`). */
export function invalidDateInputs(root: ParentNode | null | undefined): HTMLInputElement[] {
  if (!root) return [];
  return Array.from(root.querySelectorAll<HTMLInputElement>('input[data-date-field]')).filter(
    (el) => !el.disabled && el.closest('[hidden]') === null && dateFieldProblem(el, false) !== null,
  );
}

/** Shows each refused field's message (as when it is left) and focuses the first. True when any. */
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

const CONTAINERS = 'form, dialog, [role="dialog"], [aria-modal="true"]';
/** A button that sends or applies: a submit, or a primary / danger / success one. */
const COMMITTING =
  /\b(?:btn-)?(?:primary|danger|success|warning)\b|\bbtn-(?:save|submit|confirm)\b/;

function isCommitting(button: HTMLButtonElement): boolean {
  return button.type === 'submit' || COMMITTING.test(button.className);
}

/**
 * The part of the page the button commits: its form or dialog, else the nearest ancestor (up to
 * five levels) that holds a date field beside it.
 */
export function commitRegion(button: HTMLElement): HTMLElement | null {
  const container = button.closest<HTMLElement>(CONTAINERS);
  if (container) return container;
  let node = button.parentElement;
  for (let depth = 0; node && depth < 5; depth++, node = node.parentElement) {
    if (node.querySelector('input[data-date-field]')) return node;
  }
  return null;
}

let listeners = 0;

function onClick(event: Event): void {
  const target = event.target instanceof Element ? event.target.closest('button') : null;
  if (!target || target.disabled || !isCommitting(target)) return;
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
