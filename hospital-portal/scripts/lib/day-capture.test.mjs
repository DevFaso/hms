// Follow-up to #1674 (day change): no page captures « today » in a field when it is built.
// See day-capture.mjs for the rule.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { walk } from './walk.mjs';
import { capturedDays } from './day-capture.mjs';

const appDir = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'src', 'app');

/** The clock itself reads the day to hold it; test helpers set the mock clock. */
const OWNERS = new Set(['shared/local-day.service.ts']);

test('no component field captures today when it is built: it follows LocalDayService', () => {
  const problems = [];
  let files = 0;
  for (const file of walk(appDir, ['.ts'])) {
    if (file.endsWith('.spec.ts')) continue;
    const rel = relative(appDir, file).replaceAll('\\', '/');
    if (OWNERS.has(rel) || rel.startsWith('testing/')) continue;
    files++;
    for (const { line, text } of capturedDays(readFileSync(file, 'utf8'))) {
      problems.push(`${rel}:${line} ${text}`);
    }
  }
  assert.ok(files > 500, `every source file must be read, saw ${files}`);
  assert.deepEqual(
    problems,
    [],
    'a day shown or seeded: followingToday() (shared/local-day.service.ts); a limit: a getter on LocalDayService.today()',
  );
});

test('the scan sees the shapes that went stale overnight and passes the fixes', () => {
  const stale = [
    '  readonly date = signal(this.clock.freshToday());',
    '  readonly maxDate = today();',
    '  readonly date = signal(today());',
    '  selectedDate = signal<string>(localDateString());',
    '  rangeStart = shiftDay(this.clock.freshToday(), -30);',
    '  private readonly day = new Date().toISOString().slice(0, 10);',
  ];
  for (const line of stale) assert.equal(capturedDays(`class A {\n${line}\n}`).length, 1, line);
  const fixed = [
    '  readonly date = followingToday(() => this.load());',
    '  readonly today = inject(LocalDayService).today;',
    '  get maxDate(): string {',
    '    const today = localDateString();',
    '    this.date.set(value || this.clock.today());',
  ];
  for (const line of fixed) assert.deepEqual(capturedDays(`class A {\n${line}\n}`), [], line);
});
