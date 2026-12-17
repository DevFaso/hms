import { test } from 'node:test';
import assert from 'node:assert/strict';

import {
  ADMIN_ROW_ACTION_SCREENS,
  blockConditions,
  screenFindings,
  serverActionFlagFindings,
} from './check-server-action-flags.mjs';

const screen = {
  template: 'x.html',
  component: 'x.ts',
  rowVar: 'row',
  componentMust: ['readonly can = serverAllows'],
  triggers: {
    'resend(row)': "can(row, 'RESEND_ACTIVATION')",
    'linkOf(row)': "can(row, 'REACTIVATE')",
  },
  exempt: { 'openDetail(row)': 'read-only' },
};
const ts = 'readonly can = serverAllows;';

test('the portal admin screens pass (QA R107-07)', () => {
  assert.deepEqual(serverActionFlagFindings(), []);
});

test('a registered action inside its server check passes', () => {
  const html = `@for (row of rows(); track row.id) {
    @if (can(row, 'RESEND_ACTIVATION')) { <button (click)="resend(row)">r</button> }
    <button (click)="openDetail(row)">v</button>
  }`;
  assert.deepEqual(screenFindings(screen, html, ts), []);
});

test('the R107-07 shape fails: a button shown from the row own flags', () => {
  const html = `@if (!row.confirmationVerified && !row.active) { <button (click)="resend(row)">r</button> }`;
  const findings = screenFindings(screen, html, ts);
  assert.equal(findings.length, 1);
  assert.match(findings[0], /resend\(row\) is rendered without its server check/);
});

test('an else branch does not inherit the check of its if', () => {
  const html = `@if (can(row, 'RESEND_ACTIVATION')) { <i></i> } @else { <button (click)="resend(row)">r</button> }`;
  assert.equal(screenFindings(screen, html, ts).length, 1);
});

test('a new row action nobody registered fails', () => {
  const html = `<button (click)="purge(row)">p</button>`;
  assert.match(screenFindings(screen, html, ts)[0], /purge\(row\) is not registered/);
});

test('a link built in an @if header is checked in that header', () => {
  assert.deepEqual(
    screenFindings(
      screen,
      `@if (can(row, 'REACTIVATE') && linkOf(row); as href) { <a [href]="href"></a> }`,
      ts,
    ),
    [],
  );
  assert.equal(
    screenFindings(screen, `@if (linkOf(row); as href) { <a [href]="href"></a> }`, ts).length,
    1,
  );
});

test('the component must still read the server list', () => {
  assert.match(screenFindings(screen, '', 'readonly can = () => true;')[0], /serverAllows/);
});

test('braces in tags and interpolations are not blocks', () => {
  const html = `@if (ok) { <div [ngClass]="{ a: b }">{{ x ? '{' : '}' }}</div> <b (click)="go(row)"></b> }`;
  assert.deepEqual(blockConditions(html)(html.indexOf('go(row)')), ['ok']);
});

test('every screen names its exemptions with a reason', () => {
  for (const s of ADMIN_ROW_ACTION_SCREENS) {
    for (const [key, why] of Object.entries(s.exempt ?? {})) {
      assert.ok(why && why.length > 10, `${s.template}: ${key} needs a reason`);
    }
  }
});
