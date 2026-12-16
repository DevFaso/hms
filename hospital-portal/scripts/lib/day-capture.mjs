// Follow-up to #1674 (day change): a page captured « today » once, when it was built, in a field
// (`readonly date = signal(localDateString())`, `maxDate = today()`), and showed or bound that day
// after midnight: the cash journal was exported for yesterday, a desk opened on yesterday.
//
// Rule: no class field of a component, directive or service is initialized with today's date. The
// day a page shows comes from `followingToday()` / `followingPeriod()` (shared/local-day.service.ts),
// which follow the calendar until the reader picks a day; a limit reads `LocalDayService.today()`
// (or `utcToday()`, `hospitalToday()`) live: through a getter, a `computed`, or the signal itself.
// A day read inside a function (a method, a getter, a callback) is read when it runs: not a capture.
//
// Review of #1687: read on the TypeScript syntax tree. A line pattern flagged a live read
// (`computed(() => this.clock.today())`) and missed a capture split over lines or one of the
// newer readers (`this.clock.utcToday()`).
import ts from 'typescript';

/** Calls that read today's date when evaluated, by the name called (`x()` or `a.b.x()`). */
const DAY_READERS = new Set([
  'localDateString',
  'cashDay',
  'today',
  'freshToday',
  'utcDateString',
  'utcToday',
  'hospitalToday',
  'hospitalDateString',
  'todayIso',
  'isoToday',
  'todayDate',
  'daysAgo',
]);

const calledName = (call) => {
  const callee = call.expression;
  if (ts.isIdentifier(callee)) return callee.text;
  if (ts.isPropertyAccessExpression(callee)) return callee.name.text;
  return null;
};

const isNewDate = (node) =>
  ts.isNewExpression(node) &&
  ts.isIdentifier(node.expression) &&
  node.expression.text === 'Date' &&
  (node.arguments?.length ?? 0) === 0;

/** `new Date().toISOString().slice(0, 10)` (or `substring`), or `toLocalDateString(new Date())`. */
function readsTodayByHand(call) {
  const callee = call.expression;
  if (
    ts.isPropertyAccessExpression(callee) &&
    ['slice', 'substring'].includes(callee.name.text) &&
    ts.isCallExpression(callee.expression) &&
    ts.isPropertyAccessExpression(callee.expression.expression) &&
    callee.expression.expression.name.text === 'toISOString' &&
    isNewDate(callee.expression.expression.expression)
  ) {
    return true;
  }
  return calledName(call) === 'toLocalDateString' && call.arguments.some(isNewDate);
}

/** Whether evaluating `node` now (a field initializer) reads today; function bodies are skipped. */
function readsToday(node) {
  if (ts.isFunctionLike(node)) return false;
  if (ts.isCallExpression(node) && (DAY_READERS.has(calledName(node)) || readsTodayByHand(node))) {
    return true;
  }
  return ts.forEachChild(node, (child) => readsToday(child) || undefined) ?? false;
}

/** Each class field of `source` initialized with today's date: `{ line, text }`. */
export function capturedDays(source) {
  const sf = ts.createSourceFile('x.ts', source, ts.ScriptTarget.Latest, true);
  const found = [];
  const visit = (node) => {
    if (ts.isPropertyDeclaration(node) && node.initializer && readsToday(node.initializer)) {
      const { line } = sf.getLineAndCharacterOfPosition(node.getStart(sf));
      found.push({ line: line + 1, text: node.getText(sf).split('\n')[0].trim() });
    }
    ts.forEachChild(node, visit);
  };
  visit(sf);
  return found;
}
