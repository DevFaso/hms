// Guard: a staff-scheduling action the server offers and no screen calls.
//
// The portal could not ask for, approve, refuse or cancel a staff leave: the
// planning listed the requests with a status badge and no action, while
// `requestLeave`, `decideLeave` and `cancelLeave` sat in StaffSchedulingService
// with no caller. Approved leave decides what can be booked, so a rule nobody
// can operate from the screen.
//
// The class: a method of StaffSchedulingService that no screen calls. Each
// method of the service must be called from a non-spec source of the app; the
// ones still unbuilt are listed below with what they are waiting for, and a
// listed method that has gained a caller (or no longer exists) fails too, so the
// list never outlives what it excused.
//
// The leave actions are held to more: called from the planning page, and each
// reachable from a control of its template (a method only a spec calls is not a
// caller).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

import { componentSources } from './component-sources.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const appDir = join(here, '..', '..', 'src', 'app');
const SERVICE = 'src/app/services/staff-scheduling.service.ts';

/** Methods of the service no screen calls yet, and what each waits for. */
const NOT_BUILT_YET = {
  updateShift:
    'editing a planned shift from the week grid (the page creates shifts and does not edit them)',
  updateShiftStatus: 'cancelling or completing a shift from the week grid',
  checkAvailability:
    'asking whether a staff member is available at a time (the booking forms ask the appointment endpoints)',
  createAvailability: 'recording a day off or the hours of one day for a staff member',
};

/** The public methods of the service class: `name(…): Observable<…> {`. */
export function serviceMethods(source) {
  const body = source.slice(source.indexOf('export class StaffSchedulingService'));
  return [...body.matchAll(/^ {2}(\w+)\([^)]*\)?[^{;]*: Observable<[^;]*?\{$/gms)].map((m) => m[1]);
}

/** The non-spec sources, other than the service, that call `.method(`. */
export function callersOf(method, sources) {
  const call = new RegExp(`\\.${method}\\(`);
  return sources.filter((s) => s.file !== SERVICE && call.test(s.text)).map((s) => s.file);
}

const sources = componentSources();
/** A source as the repository holds it: a Windows checkout reads CRLF. */
const read = (...path) => readFileSync(join(appDir, ...path), 'utf8').replaceAll('\r\n', '\n');
const service = read('services', 'staff-scheduling.service.ts');
const methods = serviceMethods(service);

test('the service is read: its methods are found', () => {
  for (const known of ['listLeaves', 'requestLeave', 'decideLeave', 'cancelLeave', 'createShift']) {
    assert.ok(
      methods.includes(known),
      `${known} was not found in ${SERVICE}: the guard reads nothing`,
    );
  }
});

test('every staff-scheduling method has a caller, or is listed as not built yet', () => {
  const orphans = methods.filter(
    (method) => !(method in NOT_BUILT_YET) && callersOf(method, sources).length === 0,
  );
  assert.deepEqual(
    orphans,
    [],
    `no screen calls ${orphans.join(', ')}: wire it to a control, or list it in NOT_BUILT_YET with its reason`,
  );
});

test('the not-built list names only methods that exist and still have no caller', () => {
  for (const method of Object.keys(NOT_BUILT_YET)) {
    assert.ok(
      methods.includes(method),
      `${method} is listed as not built yet and is no longer in the service`,
    );
    assert.deepEqual(
      callersOf(method, sources),
      [],
      `${method} has a caller now: remove it from NOT_BUILT_YET`,
    );
  }
});

test('the leave actions are called from the planning page and reachable from its template', () => {
  const page = 'src/app/scheduling/scheduling.ts';
  for (const method of ['requestLeave', 'decideLeave', 'cancelLeave']) {
    assert.ok(callersOf(method, sources).includes(page), `${page} no longer calls ${method}`);
  }
  const component = read('scheduling', 'scheduling.ts');
  const template = read('scheduling', 'scheduling.html');
  // Each write, the component method that makes it, and the click that reaches that method.
  const chain = [
    ['requestLeave', 'submitLeave', /\(click\)="submitLeave\(\)"/],
    ['decideLeave', 'confirmLeaveAction', /\(click\)="confirmLeaveAction\(\)"/],
    ['cancelLeave', 'confirmLeaveAction', /\(click\)="confirmLeaveAction\(\)"/],
  ];
  for (const [write, handler, click] of chain) {
    const start = component.indexOf(`  ${handler}(): void {`);
    assert.ok(start >= 0, `${handler}() is gone from the planning page`);
    const end = component.indexOf('\n  }\n', start);
    assert.match(
      component.slice(start, end),
      new RegExp(`\\.${write}\\(`),
      `${handler}() no longer calls ${write}`,
    );
    assert.match(template, click, `no control of the planning page calls ${handler}()`);
  }
  // The controls that open the request form and each confirmation.
  assert.match(template, /\(click\)="openLeaveModal\(\)"/, '« Request leave » opens nothing');
  // The cancellation is asked with the kind the server named (`cancelKind(leave); as cancelling`).
  assert.match(
    template,
    /@if \(cancelKind\(leave\); as cancelling\)/,
    'the cancellation is not offered',
  );
  for (const opened of [`'APPROVE'`, `'REFUSE'`, 'cancelling']) {
    assert.ok(
      template.includes(`(click)="askLeaveAction(${opened}, leave)"`),
      `no control asks to confirm ${opened}`,
    );
  }
});

test('serviceMethods and callersOf read what they claim', () => {
  const sample = [
    'export class StaffSchedulingService {',
    '  private readonly http = inject(HttpClient);',
    '  one(): Observable<A> {',
    '    return this.http.get<A>("/a");',
    '  }',
    '  two(filters?: {',
    '    a?: string;',
    '  }): Observable<B[]> {',
    '    return this.http.get<B[]>("/b");',
    '  }',
    '}',
  ].join('\n');
  assert.deepEqual(serviceMethods(sample), ['one', 'two']);
  const files = [
    { file: SERVICE, text: 'this.one()' },
    { file: 'src/app/x.ts', text: 'this.svc.one().subscribe()' },
    { file: 'src/app/y.ts', text: 'this.svc.oneMore()' },
  ];
  assert.deepEqual(callersOf('one', files), ['src/app/x.ts']);
  assert.deepEqual(callersOf('two', files), []);
});

// The confirmations and the cancel command build their keys from the action's kind
// (`'SCHEDULING.LEAVE.CONFIRM.' + kind + '_TITLE'`), which the referenced-key check cannot follow.
test('every leave action has its words in English, French and Spanish', () => {
  const component = read('scheduling', 'scheduling.ts');
  const union = /export type LeaveActionKind =([^;]+);/.exec(component);
  assert.ok(union, 'LeaveActionKind is gone from the planning page');
  const kinds = [...union[1].matchAll(/'(\w+)'/g)].map((m) => m[1]);
  assert.deepEqual(kinds, ['APPROVE', 'REFUSE', 'CANCEL_REQUEST', 'CANCEL_APPROVED', 'END_EARLY']);
  const cancelKinds = kinds.filter((kind) => kind !== 'APPROVE' && kind !== 'REFUSE');
  for (const lang of ['en', 'fr', 'es']) {
    const leave = JSON.parse(read('..', 'assets', 'i18n', `${lang}.json`)).SCHEDULING.LEAVE;
    const missing = [
      ...kinds.flatMap((kind) =>
        ['TITLE', 'TEXT', 'BUTTON']
          .filter((part) => !leave.CONFIRM?.[`${kind}_${part}`])
          .map((part) => `CONFIRM.${kind}_${part}`),
      ),
      ...kinds.filter((kind) => !leave.ARIA?.[kind]).map((kind) => `ARIA.${kind}`),
      ...cancelKinds.filter((kind) => !leave.ACTION?.[kind]).map((kind) => `ACTION.${kind}`),
    ];
    assert.deepEqual(missing, [], `${lang}.json lacks SCHEDULING.LEAVE.${missing.join(', ')}`);
  }
});
