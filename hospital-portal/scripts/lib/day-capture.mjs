// Follow-up to #1674 (day change): a page captured « today » once, when it was built, in a field
// (`readonly date = signal(localDateString())`, `maxDate = today()`), and showed or bound that day
// after midnight: the cash journal was exported for yesterday, a desk opened on yesterday.
//
// Rule: no class field of a component, directive or service is initialized with today's date. The
// day a page shows comes from `followingToday()` (shared/local-day.service.ts), which follows the
// calendar until the reader picks a day; a limit reads `LocalDayService.today()` (or `utcToday()`)
// live, through a getter or the signal itself. A day computed inside a method is read when it runs
// and is not a capture.

/** What reads today's date when evaluated. */
const CAPTURE =
  /\b(?:localDateString|cashDay|today|freshToday|utcDateString|todayIso|isoToday)\(\s*\)|new Date\(\)\.toISOString\(\)\.slice\(\s*0\s*,\s*10\s*\)|toLocalDateString\(new Date\(\)\)/;

/** A class field initializer: two-space indent, optional modifiers, a name, an optional type, `=`. */
const FIELD =
  /^ {2}(?:(?:readonly|private|protected|public|static|override)\s+)*[A-Za-z_$][\w$]*\??(?:\s*:\s*[^=;(]+)?\s*=\s*(.+)$/;

/** Each class field of `source` initialized with today's date: `{ line, text }`. */
export function capturedDays(source) {
  const found = [];
  source.split('\n').forEach((text, i) => {
    const field = FIELD.exec(text);
    if (field && CAPTURE.test(field[1])) found.push({ line: i + 1, text: text.trim() });
  });
  return found;
}
