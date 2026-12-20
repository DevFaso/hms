import { ElementRef, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

import {
  FieldRefusal,
  REFUSAL_CODE_ATTR,
  focusFirstInvalid,
  invalidMessageId,
} from './invalid-fields';

/**
 * A number field holding text the browser keeps but cannot read as a number.
 *
 * Firefox and Safari let any character into an `<input type="number">`
 * ("38 5", "37°", "37x"); Chrome lets only "e", "+", "-" and the separators in
 * ("1e", "37e", "37-") and drops any other letter as it is typed ("37x" stays
 * "37", a number).
 * The browser then reports an empty value, exactly as for a field left
 * empty: a form reading `value` saved the reading as missing (a vital sign,
 * a quantity) and said nothing. Only `validity.badInput` tells the two apart.
 *
 * {@link installNumberEntryCheck} marks such a field as soon as the reader
 * leaves it, on every page; the submit guard (`appSubmitGuard`) refuses a
 * form that still holds one.
 */
export function holdsUnreadableNumber(el: Element | null): boolean {
  return el instanceof HTMLInputElement && el.type === 'number' && !!el.validity?.badInput;
}

/**
 * Whether field `id` of `root` holds text the browser cannot read as a number. For a block reason or a save
 * that reads the field's model: an empty model with this true is "not a number", never "left empty", and
 * its own reason for the field ("required", "greater than zero") gives way to `COMMON.NUMBER_INVALID`
 * (QA R110-04: one message for the field at a time).
 */
export function unreadableNumberIn(root: ParentNode | null | undefined, id: string): boolean {
  return !!root && holdsUnreadableNumber(root.querySelector(`#${CSS.escape(id)}`));
}

/** The rendered, enabled number fields of `root` whose text is not a number. */
export function invalidNumberInputs(root: ParentNode | null | undefined): HTMLInputElement[] {
  if (!root) return [];
  return Array.from(root.querySelectorAll<HTMLInputElement>('input[type="number"]')).filter(
    (el) => !el.disabled && el.closest('[hidden]') === null && holdsUnreadableNumber(el),
  );
}

/**
 * The code of the shared "not a number" refusal (`COMMON.NUMBER_INVALID`), set
 * on its message ({@link REFUSAL_CODE_ATTR}) by this check and by a Save that
 * refuses a field so ({@link numberRefusal}). Ownership is read from it, never
 * from the message's translated text: a language change between the refusal
 * and the correction left the field marked (PR #1728 review).
 */
export const NUMBER_REFUSAL = 'number-invalid';

/** Field `id` refused as holding no readable number, with `message` (`COMMON.NUMBER_INVALID`). */
export function numberRefusal(id: string, message: string): FieldRefusal {
  return { id, message, code: NUMBER_REFUSAL };
}

/** Set on a field this check marked, so it only ever clears its own mark. */
const OWN_MARK = 'data-number-entry-invalid';
/** The text of another check's message this check replaced, put back when it clears. */
const PRIOR_TEXT = 'data-number-entry-prior-message';
/** Set when the field was already marked invalid by another check. */
const PRIOR_INVALID = 'data-number-entry-prior-invalid';

let nextId = 0;

/**
 * The unreadable number fields among `ids` in `root`, each refused with
 * `message`, in the order of `ids`.
 */
export function unreadableNumberRefusals(
  root: ParentNode | null | undefined,
  ids: readonly string[],
  message: string,
): FieldRefusal[] {
  if (!root) return [];
  return ids
    .filter((id) => holdsUnreadableNumber(root.querySelector(`#${CSS.escape(id)}`)))
    .map((id) => numberRefusal(id, message));
}

/**
 * For a save that refuses field by field with its own reasons (`refuseFields`
 * with a list of {@link FieldRefusal}) and so carries no submit guard (QA
 * D1342): its refusals, with every unreadable number field among `ids` refused
 * as such — in place of the reason the save gave it (an unreadable amount
 * reads as empty, so it was refused as "required"), or added when the save
 * read it as a field left empty and let it go. In the order of `ids`, then
 * the refusals of fields outside them. One press names the unreadable
 * reading beside every other reason, and nothing is sent.
 */
export function withUnreadableNumbers(
  root: ParentNode | null | undefined,
  ids: readonly string[],
  refusals: readonly FieldRefusal[],
  message: string,
): FieldRefusal[] {
  const unreadable = unreadableNumberRefusals(root, ids, message);
  if (unreadable.length === 0) return [...refusals];
  const bad = new Set(unreadable.map((r) => r.id));
  const merged = [...unreadable, ...refusals.filter((r) => !bad.has(r.id))];
  const rank = (id: string) => {
    const at = ids.indexOf(id);
    return at < 0 ? ids.length : at;
  };
  return merged.sort((a, b) => rank(a.id) - rank(b.id));
}

/**
 * Marks `el` as holding no readable number: `aria-invalid`, and the shared
 * message under it (`.invalid-field-msg`, `role="alert"`, named by
 * `aria-describedby`), the same shape as every other refused field.
 */
export function markUnreadableNumber(el: HTMLInputElement, message: string): void {
  if (!el.id) el.id = `number-entry-${++nextId}`;
  const msgId = invalidMessageId(el.id);
  let msg = el.ownerDocument.getElementById(msgId);
  // A Save that refused the field as "not a number" while the reader was still
  // in it (refuseFields, withUnreadableNumbers) set this same reason: that mark
  // is this check's to lift, not another check's to put back (PR #1728 review).
  if (el.getAttribute(OWN_MARK) !== 'true' && !isNumberRefusal(el, msg)) {
    // Another check's mark on the field (a range refused on the last Save) is
    // kept, to be put back when this one goes (PR #1714 review).
    if (msg) el.setAttribute(PRIOR_TEXT, msg.textContent ?? '');
    if (el.getAttribute('aria-invalid') === 'true') el.setAttribute(PRIOR_INVALID, 'true');
  }
  if (!msg) {
    msg = el.ownerDocument.createElement('small');
    msg.id = msgId;
    msg.className = 'invalid-field-msg';
    msg.setAttribute('role', 'alert');
    (el.closest("[class*='input-wrapper']") ?? el).insertAdjacentElement('afterend', msg);
  }
  msg.textContent = message;
  msg.setAttribute(REFUSAL_CODE_ATTR, NUMBER_REFUSAL);
  el.setAttribute('aria-invalid', 'true');
  el.setAttribute(OWN_MARK, 'true');
  const described = (el.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean);
  if (!described.includes(msgId)) described.push(msgId);
  el.setAttribute('aria-describedby', described.join(' '));
}

/** Whether `el` is refused now, and the message shown under it is the shared "not a number" refusal. */
function isNumberRefusal(el: HTMLInputElement, msg: Element | null): boolean {
  return (
    el.getAttribute('aria-invalid') === 'true' &&
    msg?.getAttribute(REFUSAL_CODE_ATTR) === NUMBER_REFUSAL
  );
}

/**
 * Removes the mark {@link markUnreadableNumber} set, and nothing another check
 * set: a message and `aria-invalid` that were there before it are put back,
 * for that check to lift on its own terms, and a refusal another check showed
 * since (a Save's range or "required") stays (PR #1728 review). With
 * `answered` (an edit of the reader's, a number the page wrote), a field a Save
 * refused as "not a number" ({@link numberRefusal}) loses it too, though the
 * reader corrected it before leaving the field: the field is readable now, and
 * the reason no longer holds. Leaving the field alone does not lift it (a count
 * redrawn empty stays refused until an edit). Both are read from the shown
 * message's code ({@link NUMBER_REFUSAL}), never from its text.
 */
export function clearUnreadableNumber(el: HTMLInputElement, answered = false): void {
  const own = el.getAttribute(OWN_MARK) === 'true';
  if (!own && !el.id) return;
  const msgId = invalidMessageId(el.id);
  const msg = el.id ? el.ownerDocument.getElementById(msgId) : null;
  const shown = isNumberRefusal(el, msg);
  if (!own && !(answered && shown)) return;
  const prior = el.getAttribute(PRIOR_TEXT);
  const wasInvalid = el.getAttribute(PRIOR_INVALID) === 'true';
  el.removeAttribute(OWN_MARK);
  el.removeAttribute(PRIOR_TEXT);
  el.removeAttribute(PRIOR_INVALID);
  // Another refusal replaced this check's message since it was set: it is the one shown, and not this check's.
  if (msg && msg.getAttribute(REFUSAL_CODE_ATTR) !== NUMBER_REFUSAL) return;
  if (prior !== null && msg) {
    msg.textContent = prior;
    msg.removeAttribute(REFUSAL_CODE_ATTR);
    if (!wasInvalid) el.removeAttribute('aria-invalid');
    return;
  }
  msg?.remove();
  if (!wasInvalid) el.removeAttribute('aria-invalid');
  const rest = (el.getAttribute('aria-describedby') ?? '')
    .split(/\s+/)
    .filter((t) => t !== '' && t !== msgId);
  if (rest.length > 0) el.setAttribute('aria-describedby', rest.join(' '));
  else el.removeAttribute('aria-describedby');
}

/**
 * For a number field the page removes: the refusal message shown for it (this check's, or a Save's through
 * `refuseFields`) goes with it. Both insert the message beside the field, outside the view that drew the
 * field, so a branch that swapped the field for something else (an unpriced amount for a priced one)
 * left "not a number" beside a figure nothing could be typed into (PR #1728 review). Only the message the
 * field names in `aria-describedby` goes, and not while another field on the page names it (a field drawn
 * again under the same id).
 */
export function removeFieldMessage(el: HTMLInputElement): void {
  if (!el.id) return;
  const msgId = invalidMessageId(el.id);
  const described = (el.getAttribute('aria-describedby') ?? '').split(/\s+/);
  if (!described.includes(msgId)) return;
  const names = (node: Element) =>
    node !== el && (node.getAttribute('aria-describedby') ?? '').split(/\s+/).includes(msgId);
  const root = el.getRootNode();
  const scopes: ParentNode[] = [el.ownerDocument];
  if (root !== el && root !== el.ownerDocument) scopes.push(root as ParentNode);
  for (const scope of scopes) {
    if (Array.from(scope.querySelectorAll('[aria-describedby]')).some(names)) return;
  }
  for (const scope of scopes) scope.querySelector(`#${CSS.escape(msgId)}`)?.remove();
  const rest = described.filter((t) => t !== '' && t !== msgId);
  if (rest.length > 0) el.setAttribute('aria-describedby', rest.join(' '));
  else el.removeAttribute('aria-describedby');
}

/**
 * Marks every unreadable number field of `root` and focuses the first (unless
 * `focus` is false). Returns whether any was refused. The submit guard calls
 * it for every guarded form.
 */
export function refuseUnreadableNumbers(
  root: ParentNode | null | undefined,
  message: string,
  bad: readonly HTMLInputElement[] = invalidNumberInputs(root),
  focus = true,
): boolean {
  if (bad.length === 0) return false;
  for (const el of bad) markUnreadableNumber(el, message);
  if (focus)
    focusFirstInvalid(
      root,
      bad.map((el) => el.id),
    );
  return true;
}

/**
 * Wires the check on the whole document (capture phase, before any
 * component): leaving a number field whose text is not a number marks it;
 * correcting or emptying it removes the mark. `message` is read when a field
 * is marked, so it follows the current language (the mark is lifted by its
 * code, whatever language it was written in). Returns the uninstaller.
 */
export function installNumberEntryCheck(doc: Document, message: () => string): () => void {
  const onLeave = (event: Event): void => {
    const el = event.target;
    if (!(el instanceof HTMLInputElement) || el.type !== 'number') return;
    if (holdsUnreadableNumber(el)) markUnreadableNumber(el, message());
    else clearUnreadableNumber(el);
  };
  const onEdit = (event: Event): void => {
    const el = event.target;
    if (el instanceof HTMLInputElement && el.type === 'number' && !holdsUnreadableNumber(el))
      clearUnreadableNumber(el, true);
  };
  doc.addEventListener('focusout', onLeave, true);
  doc.addEventListener('change', onLeave, true);
  doc.addEventListener('input', onEdit, true);
  return () => {
    doc.removeEventListener('focusout', onLeave, true);
    doc.removeEventListener('change', onLeave, true);
    doc.removeEventListener('input', onEdit, true);
  };
}

/**
 * For a save that is no guarded submit: called in a component's field
 * initialiser, returns a check that marks every unreadable number field of
 * the component (or only those among `ids`: a row's own fields), focuses the
 * first and says whether there was one — the save then sends nothing.
 *
 * ```ts
 * private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
 * save(): void {
 *   if (this.refuseUnreadableNumbers()) return;
 * ```
 *
 * `scripts/lib/number-entry-submit.test.mjs` fails the build for a save of a
 * number field that neither carries the submit guard nor refuses this way.
 */
export function injectUnreadableNumberCheck(): (ids?: readonly string[]) => boolean {
  // Optional, as the components that use it may be built outside a template
  // (a class a spec constructs with no element): there is no field to read then.
  const host = inject<ElementRef<HTMLElement>>(ElementRef, { optional: true });
  const translate = inject(TranslateService);
  return (ids) => {
    const root = host?.nativeElement;
    if (!root) return false;
    const found = invalidNumberInputs(root);
    const bad = ids ? found.filter((el) => ids.includes(el.id)) : found;
    return refuseUnreadableNumbers(root, translate.instant('COMMON.NUMBER_INVALID'), bad);
  };
}
