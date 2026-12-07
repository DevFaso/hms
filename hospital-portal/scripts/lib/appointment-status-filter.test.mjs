import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
test('appointment filter covers the complete server status class', () => {
  const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
  const java = read(
    '../../../hospital-core/src/main/java/com/example/hms/enums/AppointmentStatus.java',
  );
  const statuses = java
    .split('public enum AppointmentStatus {')[1]
    .split(';')[0]
    .match(/[A-Z_]+/g);
  const ts = read('../../src/app/appointments/appointment-list.ts').match(
    /filterStatuses:[\s\S]*?= \[([\s\S]*?)\];/,
  )[1];
  assert.deepEqual([...ts.matchAll(/'([A-Z_]+)'/g)].map((m) => m[1]).sort(), statuses.sort());
});
