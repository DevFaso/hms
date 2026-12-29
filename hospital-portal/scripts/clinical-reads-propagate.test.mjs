// Rex F5 on #1940: a clinical read that fails is an error for the page that asked. A service that
// answers `of([])`, `of({})` or `of(0)` for a failure hands the page a successful empty answer:
// the physician worklist showed zero patients during an outage. The services that feed the
// dashboard, the worklist and the nurse station do not catch their read errors; the page does,
// and says the read failed.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

// The code only: a comment may name what was removed.
const source = (path) =>
  readFileSync(new URL(`../src/app/${path}`, import.meta.url), 'utf8')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/^\s*\/\/.*$/gm, '');

test('the dashboard service catches no clinical read', () => {
  const service = source('services/dashboard.service.ts');
  const caught = service.match(/catchError\(/g)?.length ?? 0;
  // The two that remain are the super-admin activity feeds (no patient care is decided on them):
  // one logs and answers an empty feed, the other answers null, which its page shows as unavailable.
  assert.equal(caught, 2, 'a new catchError in dashboard.service.ts: let the error reach the page');
  assert.match(service, /private getSuperAdminRecent[\s\S]{0,400}catchError\(/);
  assert.match(service, /getRecentActivity[\s\S]{0,400}catchError\(/);
});

test('the nurse and refill services catch no read', () => {
  for (const path of ['services/nurse-task.service.ts', 'services/refill-approval.service.ts']) {
    assert.ok(
      !source(path).includes('catchError'),
      `${path} must let a failed read reach the page`,
    );
  }
});

test('the dashboard reads the patient home lists with their errors', () => {
  const page = source('dashboard/dashboard.ts');
  // The getMy… forms answer an empty list for a failure; the readMy… forms carry the error.
  const swallowed = page.match(
    /portalService\s*\.\s*getMy(?:Appointments|Medications|LabResults|Invoices)\(/g,
  );
  assert.equal(
    swallowed,
    null,
    'use readMyAppointments / readMyMedications / readMyLabResults / readMyInvoices',
  );
});

test('no dashboard read ignores its error', () => {
  const page = source('dashboard/dashboard.ts');
  for (const read of ['getWorklist', 'getPatientFlow', 'getInbox', 'getClinicalDashboard']) {
    const calls = [...page.matchAll(new RegExp(`dashboardService\\s*\\.\\s*${read}\\(`, 'g'))];
    assert.ok(calls.length > 0, `${read} is read by the dashboard`);
    for (const call of calls) {
      const body = page.slice(call.index, call.index + 900);
      const subscribe = body.slice(0, body.indexOf('});') + 3);
      assert.match(subscribe, /error: \(err: unknown\)/, `${read}: the failure is handled`);
      assert.doesNotMatch(subscribe, /error: \(\) => undefined/, `${read}: the failure is said`);
    }
  }
});
