/**
 * QA D1072 (WCAG 3.3.1, 2.4.3): a form the browser-side check refuses says
 * WHICH field is wrong, where the reader is looking. The registration form
 * showed only the toast "Veuillez remplir tous les champs obligatoires": the
 * missing field had no `aria-invalid`, focus stayed on the button, and the
 * field stayed scrolled out of view.
 *
 * Every client-side refusal of a form goes through {@link refuseFields} (or,
 * when the template already binds `aria-invalid` and a message per field,
 * {@link focusFirstInvalid}). `scripts/lib/required-refusal.test.mjs` fails the
 * build when a component refuses with a "required / missing" message and does
 * not call one of them in the same method.
 */

/** The ids among `ids` whose element is in `root`, in the order given. */
function elementsById(root: ParentNode, ids: readonly string[]): HTMLElement[] {
  const out: HTMLElement[] = [];
  for (const id of ids) {
    const el = root.querySelector<HTMLElement>(`#${CSS.escape(id)}`);
    if (el) out.push(el);
  }
  return out;
}

/**
 * Scrolls the first element of `ids` found in `root` into view and moves the
 * keyboard focus to it. Runs after the current change-detection pass, so a
 * message or an `aria-invalid` the template binds from the same refusal is
 * already rendered. Returns whether a field was found.
 */
export function focusFirstInvalid(
  root: ParentNode | null | undefined,
  ids: readonly string[],
): boolean {
  if (!root || ids.length === 0) return false;
  const run = (): boolean => {
    const [first] = elementsById(root, ids);
    if (!first) return false;
    first.scrollIntoView?.({ block: 'center', behavior: 'smooth' });
    first.focus({ preventScroll: true });
    return true;
  };
  // Found now (the usual case): focus at once. Otherwise the field may be
  // rendered by this same refusal (an @if on the error), so try once more
  // after the view has updated.
  if (run()) return true;
  setTimeout(run, 0);
  return false;
}

/**
 * Set on the message under a refused field to the {@link FieldRefusal.code} of
 * the refusal it shows, so the check that owns that refusal recognises it by
 * code, whatever language its text was written in (PR #1728 review).
 */
export const REFUSAL_CODE_ATTR = 'data-refusal';

/** The id of the message {@link refuseFields} shows under a refused field. */
export function invalidMessageId(fieldId: string): string {
  return `${fieldId}-invalid-msg`;
}

/**
 * Marks the refused fields: `aria-invalid="true"`, a visible message right
 * under the field (`role="alert"`, the global `.invalid-field-msg` style in styles.scss)
 * that `aria-describedby` points at; clears both from the other fields of
 * `all` (fixed since the last attempt); then focuses and scrolls to the
 * first refused field.
 *
 * For a form whose template does not bind a message per field. A template
 * that does (the patient registration form) calls {@link focusFirstInvalid}.
 *
 * QA D1302 / D1296 / D1306 (D1256 class, round 28): when the refused fields
 * have different reasons (a blank amount AND a blank reference), pass each
 * field with its own message — `[{ id: 'payAmt', message: … }, { id: 'payRef',
 * message: … }]` — so one press names every one of them. A single message
 * for all would print "enter an amount" under the reference, so forms used
 * to refuse the first field only and hide the rest until it was fixed.
 *
 * @param root the form's host element
 * @param invalid the ids of the refused fields in reading order, or each one
 *   with its own message (then `message` is not used)
 * @param all every id this form may refuse, so a fixed field loses its mark
 * @param message the message shown under each refused field (already translated)
 */
export function refuseFields(
  root: ParentNode | null | undefined,
  invalid: readonly string[] | readonly FieldRefusal[],
  all: readonly string[],
  message = '',
): boolean {
  if (!root) return false;
  const reasons = new Map<string, string>();
  const codes = new Map<string, string>();
  for (const entry of invalid) {
    if (typeof entry === 'string') reasons.set(entry, message);
    else {
      reasons.set(entry.id, entry.message);
      if (entry.code) codes.set(entry.id, entry.code);
    }
  }
  const ids = [...reasons.keys()];
  const known = new Set(all);
  for (const el of elementsById(root, [...all, ...ids.filter((id) => !known.has(id))])) {
    const msgId = invalidMessageId(el.id);
    const others = (el.getAttribute('aria-describedby') ?? '')
      .split(/\s+/)
      .filter((t) => t !== '' && t !== msgId);
    let msg = root.querySelector<HTMLElement>(`#${CSS.escape(msgId)}`);
    const reason = reasons.get(el.id);
    if (reason !== undefined) {
      el.setAttribute('aria-invalid', 'true');
      if (!msg) {
        msg = document.createElement('small');
        msg.id = msgId;
        msg.className = 'invalid-field-msg';
        msg.setAttribute('role', 'alert');
        // Keep feedback outside checkbox labels and icon/password input wrappers,
        // so the message cannot become another item in their horizontal layout.
        // QA r129 B-04: the same for any label around a tick box or a radio (`.checkbox-inline`,
        // `.checkbox-field` …): inside it the message squeezed the box to a few pixels.
        const boxLabel = el.matches('input[type="checkbox"], input[type="radio"]')
          ? el.closest('label')
          : null;
        const anchor = el.closest(".checkbox-label, [class*='input-wrapper']") ?? boxLabel ?? el;
        anchor.insertAdjacentElement('afterend', msg);
        // Review of #1955: where several tick-box labels share one wrapping row (the birth plan), the message
        // takes a line of its own under its box; it sat beside the next box.
        const row = anchor === el ? null : anchor.parentElement;
        if (row && getComputedStyle(row).flexWrap.startsWith('wrap')) {
          msg.style.flexBasis = '100%';
        }
      }
      msg.textContent = reason;
      // The refusal's stable code, read by the check that owns it (never its translated text).
      const code = codes.get(el.id);
      if (code) msg.setAttribute(REFUSAL_CODE_ATTR, code);
      else msg.removeAttribute(REFUSAL_CODE_ATTR);
      others.push(msgId);
      clearWhenFilled(root, el);
    } else {
      el.removeAttribute('aria-invalid');
      msg?.remove();
    }
    if (others.length > 0) el.setAttribute('aria-describedby', others.join(' '));
    else el.removeAttribute('aria-describedby');
  }
  return focusFirstInvalid(root, ids);
}

/** The fields that already clear their own mark (one listener pair each). */
const clearing = new WeakSet<HTMLElement>();

/** Whether a form control holds no value (an unticked box, a blank text, an unchosen option). */
function isBlankControl(el: HTMLElement): boolean {
  if (el instanceof HTMLInputElement && (el.type === 'checkbox' || el.type === 'radio')) {
    return !el.checked;
  }
  if (
    el instanceof HTMLInputElement ||
    el instanceof HTMLSelectElement ||
    el instanceof HTMLTextAreaElement
  ) {
    return el.value.trim() === '';
  }
  return false;
}

/**
 * QA D1913 (round 53): a refused field kept its "Ce champ est obligatoire."
 * once it was filled, until the next submit. The mark now leaves as soon as
 * the reader gives the field a value; the next submit checks it again. A
 * field the reader empties again keeps no mark until then either.
 */
function clearWhenFilled(root: ParentNode, el: HTMLElement): void {
  if (clearing.has(el)) return;
  clearing.add(el);
  const clear = (): void => {
    if (el.getAttribute('aria-invalid') !== 'true' || isBlankControl(el)) return;
    const msgId = invalidMessageId(el.id);
    el.removeAttribute('aria-invalid');
    root.querySelector<HTMLElement>(`#${CSS.escape(msgId)}`)?.remove();
    const others = (el.getAttribute('aria-describedby') ?? '')
      .split(/\s+/)
      .filter((t) => t !== '' && t !== msgId);
    if (others.length > 0) el.setAttribute('aria-describedby', others.join(' '));
    else el.removeAttribute('aria-describedby');
  };
  el.addEventListener('input', clear);
  el.addEventListener('change', clear);
}

/** A refused field and the reason shown under it (already translated). */
export interface FieldRefusal {
  readonly id: string;
  readonly message: string;
  /**
   * A stable code for the reason, for a check that later lifts its own refusal
   * and must tell it from another one (`number-invalid`: number-entry.ts).
   * Written on the message as {@link REFUSAL_CODE_ATTR}.
   */
  readonly code?: string;
}

/**
 * The fields of `required` whose value in `values` is blank, in the given
 * order — the ids a form passes to {@link refuseFields}.
 */
export function blankFields(
  values: Readonly<Record<string, unknown>>,
  required: readonly string[],
): string[] {
  return required.filter((key) => {
    const v = values[key];
    return v === null || v === undefined || (typeof v === 'string' && v.trim() === '');
  });
}
