import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const read = (p) => readFileSync(new URL('../../src/app/' + p, import.meta.url), 'utf8');
test('lab display paging keeps the full-list read and filters before slicing', () => {
  const source = read('lab/lab.ts');
  assert.match(source, /this\.labService\.listOrders\(\)/);
  assert.match(source, /return this\.filtered\(\)\.slice\(start, start \+ this.orderPageSize\)/);
  const template = read('lab/lab.html');
  assert.match(template, /@for \(order of pagedOrders\(\); track order.id\)/);
  assert.match(
    template,
    /<app-range-pager[\s\S]*?\[total\]="filtered\(\).length"[\s\S]*?\(pageChange\)="setOrderPage\(\$event\)"/,
  );
  assert.match(source, /this\.computeStats\(list\)/);
  const stats = source.slice(
    source.indexOf('  private computeStats('),
    source.indexOf('  setTab('),
  );
  assert.ok(stats.includes('this.stats.set('));
  assert.doesNotMatch(stats, /pagedOrders|orderPageSize/);
});
