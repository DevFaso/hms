// QA OFF-04 (Rex on #1940): a dashboard figure whose read failed is shown as unknown, never as
// zero, and a zero that WAS read is never masked because some other read failed. So every figure
// of the dashboard names the reads it is counted from; none is bound to « any read failed ».
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const template = readFileSync(
  new URL('../src/app/dashboard/dashboard.html', import.meta.url),
  'utf8',
);

test('every dashboard figure is bound to its own reads', () => {
  const figures = template.split('class="stat-value"').length - 1;
  const bound = template.match(
    /\[appUnreadZero\]="(?:unreadOf\('[^"]+'\)|statUnread\(stat\.key\))"/g,
  );
  assert.ok(figures > 0, 'the dashboard has figures');
  assert.equal(bound?.length ?? 0, figures, 'each figure names the reads it is counted from');
  assert.ok(!template.includes('[appUnreadZero]="dataUnread()"'), 'none is bound to any failure');
});
