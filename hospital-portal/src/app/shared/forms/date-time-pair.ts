/**
 * Review of #1674 (round 2): the half of a date-and-time pair ({@link DateTimeFieldComponent}) left
 * empty while the other half holds text. The pair holds no model value then, so a form would send
 * no time at all and the server would take « now »; the empty half is refused with its own message
 * (« Saisissez l'heure. »), as a draft the field refuses is.
 */
export const DATE_PAIR_CHANGE = 'date-pair-change';

/** True when `input` is the empty half of a pair whose other half holds text. */
export function pairHalfMissing(input: HTMLInputElement): boolean {
  if (input.value.trim() !== '' || input.disabled) return false;
  const pair = input.closest<HTMLElement>('[data-date-time-field]');
  if (!pair || pair.closest('[hidden]') !== null) return false;
  const other = Array.from(pair.querySelectorAll<HTMLInputElement>('input')).find(
    (el) => el !== input && !el.disabled,
  );
  return other !== undefined && other.value.trim() !== '';
}
