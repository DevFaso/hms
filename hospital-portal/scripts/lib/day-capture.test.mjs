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
  const field = (body) => capturedDays(`class A {\n${body}\n}`).length;
  const stale = [
    '  readonly date = signal(this.clock.freshToday());',
    '  readonly maxDate = today();',
    '  readonly date = signal(today());',
    '  selectedDate = signal<string>(localDateString());',
    '  rangeStart = shiftDay(this.clock.freshToday(), -30);',
    '  private readonly day = new Date().toISOString().slice(0, 10);',
    // Review of #1687: the newer readers, and a capture split over lines.
    '  readonly day = this.clock.utcToday();',
    '  readonly min = this.clock.hospitalToday();',
    '  readonly date = signal(\n    localDateString(),\n  );',
  ];
  for (const body of stale) assert.equal(field(body), 1, body);
  const fixed = [
    '  readonly date = followingToday(() => this.load());',
    '  readonly period = followingPeriod(30, () => this.load());',
    '  readonly today = inject(LocalDayService).today;',
    '  get maxDate(): string {\n    return this.clock.today();\n  }',
    '  load(): void {\n    const today = localDateString();\n  }',
    '  pick(value: string): void {\n    this.date.set(value || this.clock.today());\n  }',
    // Review of #1687: a computed reads the day when it is read, not when the field is built.
    '  readonly max = computed(() => this.clock.today());',
  ];
  for (const body of fixed) assert.equal(field(body), 0, body);
});
