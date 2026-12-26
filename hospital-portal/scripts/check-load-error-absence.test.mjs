import { test } from 'node:test';
import assert from 'node:assert/strict';

import {
  asksServer,
  componentFindings,
  errorCallbacks,
  loadErrorAbsenceFindings,
  templateFindings,
} from './check-load-error-absence.mjs';

test('the portal passes (QA r121 S-1)', () => {
  assert.deepEqual(loadErrorAbsenceFindings(), []);
});

test('the S-1 shape fails: every error but the restricted 403 is "not available here"', () => {
  const source = `this.patientService.getById(id).subscribe({
    next: (p) => this.patient.set(p),
    error: (err: HttpErrorResponse) => {
      this.loading.set(false);
      if (err.status === 403 && err.error?.code === 'CHART_RESTRICTED') {
        this.restricted.set(true);
        return;
      }
      this.unavailable.set(true);
    },
  });`;
  const findings = componentFindings(source, 'x.ts');
  assert.equal(findings.length, 1);
  assert.match(findings[0], /x\.ts:3: .*unavailable/);
});

test('asking isRecordAbsent first passes', () => {
  const source = `load().subscribe({
    error: (err: unknown) => {
      if (isRecordAbsent(err)) {
        this.unavailable.set(true);
        return;
      }
      this.loadFailed.set(true);
    },
  });`;
  assert.deepEqual(componentFindings(source, 'x.ts'), []);
});

test('a "not found" toast for any failure fails, as a block or as an expression', () => {
  const block = `x.subscribe({ error: () => { this.toast.error(this.translate.instant('APPOINTMENTS.NOT_FOUND')); } });`;
  const expression = `x.subscribe({ next: (e) => this.open(e), error: () => this.toast.error(this.translate.instant('ENCOUNTERS.NOT_FOUND')), });`;
  const fallback = `x.subscribe({ error: (err) => { this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.CHECKOUT_DISPENSE_NOT_FOUND')); } });`;
  for (const source of [block, expression, fallback]) {
    assert.equal(componentFindings(source, 'x.ts').length, 1, source);
  }
});

test('a state named for the absence fails in a signal, a union state and a field', () => {
  for (const body of [
    'this.notFound.set(true)',
    "this.chartCheck.set('unavailable')",
    "this.pageState = 'not-found'",
  ]) {
    assert.equal(
      componentFindings(`x.subscribe({ error: () => ${body} });`, 'x.ts').length,
      1,
      body,
    );
  }
});

test('catchError and try/catch are error callbacks too', () => {
  const piped = `x.pipe(catchError(() => { this.notFound.set(true); return of(null); }))`;
  const awaited = `try { await firstValueFrom(x); } catch (e) { this.notFound.set(true); }`;
  assert.equal(componentFindings(piped, 'x.ts').length, 1);
  assert.equal(componentFindings(awaited, 'x.ts').length, 1);
});

test('the 404 asked directly passes; an absence said outside an error callback is not this gate', () => {
  const direct = `x.subscribe({ error: (err) => { if (err.status === 404) this.pageState = 'not-found'; else this.pageState = 'error'; } });`;
  const empty = `x.subscribe({ next: (rows) => { if (!rows.length) this.toast.info(this.translate.instant('X.NOT_FOUND')); } });`;
  assert.deepEqual(componentFindings(direct, 'x.ts'), []);
  assert.deepEqual(componentFindings(empty, 'x.ts'), []);
});

test('a brace in a string or a comment does not end the callback early', () => {
  const source = `x.subscribe({ error: () => {
    const s = '}'; // }
    this.notFound.set(true);
  } });`;
  assert.equal(errorCallbacks(source).length, 1);
  assert.equal(componentFindings(source, 'x.ts').length, 1);
});

test('an exemption is per file and per token', () => {
  const source = `x.subscribe({ error: () => this.toast.error(this.translate.instant('IMAGING.ORDER_NOT_FOUND')) });`;
  const exempt = { 'a.ts': { 'IMAGING.ORDER_NOT_FOUND': 'reads as a failed read' } };
  assert.deepEqual(componentFindings(source, 'a.ts', exempt), []);
  assert.equal(componentFindings(source, 'b.ts', exempt).length, 1);
});

test('a template that shows "not found" needs a component that asks for the 404', () => {
  const html = `@if (!loading() && !staff()) { <h3>{{ 'STAFF.NOT_FOUND' | translate }}</h3> }`;
  const blind = `error: () => { this.toast.error('x'); this.loading.set(false); }`;
  const asks = `error: (err) => { if (!isRecordAbsent(err)) { this.loadFailed.set(true); } }`;
  assert.equal(templateFindings(html, 'x.html', blind).length, 1);
  assert.deepEqual(templateFindings(html, 'x.html', asks), []);
  assert.deepEqual(templateFindings('<p>{{ "X.EMPTY" | translate }}</p>', 'x.html', blind), []);
});

test('review of #1857: a 404 or the helper named in a comment or a string is not asking the server', () => {
  const pharmacy = `x.subscribe({ error: (err) => {
    // QA r121 S-1: "not found" only on the server's 404; any other failure is a failed read.
    this.toast.error(refusalReason(err) ?? this.translate.instant('PHARMACY.CHECKOUT_DISPENSE_NOT_FOUND'));
  } });`;
  const block = `x.subscribe({ error: () => {
    /* kept for the 404: isRecordAbsent(err) */
    this.notFound.set(true);
  } });`;
  const message = `x.subscribe({ error: () => { console.warn('404?'); this.notFound.set(true); } });`;
  for (const source of [pharmacy, block, message]) {
    assert.equal(componentFindings(source, 'x.ts').length, 1, source);
  }
  assert.equal(asksServer('// 404'), false);
  assert.equal(asksServer('if (err.status === 404) return;'), true);
});

test('review of #1857: a component whose only 404 is in its documentation does not cover its template', () => {
  const html = `@if (!loading() && !staff()) { <h3>{{ 'STAFF.NOT_FOUND' | translate }}</h3> }`;
  const documented = `/**
   * QA r121 S-1: "not found" is kept for the server's 404, and anything else offers to try again.
   */
  loadStaff() { x.subscribe({ error: () => { this.loading.set(false); } }); }`;
  assert.equal(templateFindings(html, 'x.html', documented).length, 1);
});
