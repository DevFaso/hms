import { focusFirstInvalid, invalidMessageId } from './invalid-fields';

/**
 * A number field holding text the browser cannot read as a number.
 *
 * Firefox and Safari let any character into an `<input type="number">`
 * ("38 5", "37°", "12a"); Chrome lets "e", "+" and "-" in ("1e", "37-").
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

/** The rendered, enabled number fields of `root` whose text is not a number. */
export function invalidNumberInputs(root: ParentNode | null | undefined): HTMLInputElement[] {
  if (!root) return [];
  return Array.from(root.querySelectorAll<HTMLInputElement>('input[type="number"]')).filter(
    (el) => !el.disabled && el.closest('[hidden]') === null && holdsUnreadableNumber(el),
  );
}

/** Set on a field this check marked, so it only ever clears its own mark. */
const OWN_MARK = 'data-number-entry-invalid';

let nextId = 0;

/**
 * Marks `el` as holding no readable number: `aria-invalid`, and the shared
 * message under it (`.invalid-field-msg`, `role="alert"`, named by
 * `aria-describedby`), the same shape as every other refused field.
 */
export function markUnreadableNumber(el: HTMLInputElement, message: string): void {
  if (!el.id) el.id = `number-entry-${++nextId}`;
  const msgId = invalidMessageId(el.id);
  let msg = el.ownerDocument.getElementById(msgId);
  if (!msg) {
    msg = el.ownerDocument.createElement('small');
    msg.id = msgId;
    msg.className = 'invalid-field-msg';
    msg.setAttribute('role', 'alert');
    (el.closest("[class*='input-wrapper']") ?? el).insertAdjacentElement('afterend', msg);
  }
  msg.textContent = message;
  el.setAttribute('aria-invalid', 'true');
  el.setAttribute(OWN_MARK, 'true');
  const described = (el.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean);
  if (!described.includes(msgId)) described.push(msgId);
  el.setAttribute('aria-describedby', described.join(' '));
}

/** Removes the mark {@link markUnreadableNumber} set, and nothing a form set itself. */
export function clearUnreadableNumber(el: HTMLInputElement): void {
  if (el.getAttribute(OWN_MARK) !== 'true') return;
  const msgId = invalidMessageId(el.id);
  el.ownerDocument.getElementById(msgId)?.remove();
  el.removeAttribute(OWN_MARK);
  el.removeAttribute('aria-invalid');
  const rest = (el.getAttribute('aria-describedby') ?? '')
    .split(/\s+/)
    .filter((t) => t !== '' && t !== msgId);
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
 * is marked, so it follows the current language. Returns the uninstaller.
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
      clearUnreadableNumber(el);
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
