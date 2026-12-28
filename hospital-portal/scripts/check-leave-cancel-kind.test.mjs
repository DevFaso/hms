import assert from 'node:assert/strict';
import { test } from 'node:test';

import { checkLeaveCancelKind, findings } from './check-leave-cancel-kind.mjs';

const kinds = (text) => findings('x.ts', text).map((f) => f.kind);

test('the defect itself: the kind chosen from the browser date', () => {
  const source = `
    cancelKind(leave: StaffLeaveResponse): LeaveActionKind {
      if (leave.status !== 'APPROVED') return 'CANCEL_REQUEST';
      return leave.startDate < this.toISODate(new Date()) ? 'END_EARLY' : 'CANCEL_APPROVED';
    }`;
  assert.deepEqual(kinds(source), ['CANCEL_REQUEST', 'END_EARLY', 'CANCEL_APPROVED']);
  assert.equal(findings('x.ts', source)[1].line, 4);
});

test('a kind assigned, or passed as a literal argument, is chosen too', () => {
  assert.deepEqual(kinds(`const kind = "END_EARLY";`), ['END_EARLY']);
  assert.deepEqual(kinds(`this.askLeaveAction('CANCEL_APPROVED', leave)`), ['CANCEL_APPROVED']);
  assert.deepEqual(kinds(`cancelLeave(leave.id, leave.status, 'END_EARLY')`), ['END_EARLY']);
  assert.deepEqual(
    findings(
      'x.html',
      `(click)="askLeaveAction(started(leave) ? 'END_EARLY' : 'CANCEL_APPROVED', leave)"`,
    ).length,
    2,
  );
});

test('reading the server kind, comparing with it and typing it are fine', () => {
  assert.deepEqual(
    kinds(`
      export type StaffLeaveCancellationKind = 'CANCEL_REQUEST' | 'CANCEL_APPROVED' | 'END_EARLY';
      export type LeaveActionKind =
        'APPROVE' | 'REFUSE' | 'CANCEL_REQUEST' | 'CANCEL_APPROVED' | 'END_EARLY';
      return leave.canCancel === true ? (leave.cancellationKind ?? null) : null;
      if (kind === 'END_EARLY' || kind !== 'CANCEL_APPROVED') {}
    `),
    [],
  );
  assert.deepEqual(
    kinds(`@if (action.kind === 'CANCEL_APPROVED' || action.kind === 'END_EARLY') {`),
    [],
  );
});

test('a kind named in a comment is not code', () => {
  assert.deepEqual(
    kinds(`
      // return 'END_EARLY'
      /* x = 'CANCEL_APPROVED' */
      <!-- (click)="ask('END_EARLY')" -->
    `),
    [],
  );
});

test('the portal as it stands passes', () => {
  assert.equal(checkLeaveCancelKind(), true);
});
