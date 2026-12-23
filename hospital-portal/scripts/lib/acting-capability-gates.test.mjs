// QA r96 guard (the K-W12 class): a write offered to a caller the server refuses.
//
// The server answers, hospital by hospital, which groups of writes are open to the caller (GET
// /me/hospital → ActingCapabilitiesService.canWrite('<group>')). A platform administrator holding no
// role at the hospital reads everything and writes nothing there. Round 96 found pages that still
// OFFERED such a write: the button was shown, the dialog opened, and the server answered 403.
//
// Three checks, all read from the sources as text:
//
//  1. The table below: for each page, the write controls it offers. Every occurrence of a control in
//     the template sits inside a condition that asks the server's answer for the group (directly,
//     or through a member of the component whose definition asks it), and the component method
//     returns early without it.
//  2. The class: in EVERY component that injects ActingCapabilitiesService, a method that returns
//     early on `canWrite(…)` is a gated write, so each place the template calls it is gated too. A
//     new write added to a gated page is covered the day its handler is guarded.
//  3. Every page of the table injects the service, and every component that injects it asks it.
//
// A self-test on sample templates proves the scanner sees an ungated control.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

import { componentSources } from './component-sources.mjs';
import {
  capabilitiesNamed,
  classMembers,
  conditionGates,
  controlFlowBlocks,
  earlyReturningMethods,
  gatedMembers,
  methodReturnsEarly,
  ungatedOccurrences,
} from './acting-capability-gates.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const appDir = join(here, '..', '..', 'src', 'app');
const read = (rel) => readFileSync(join(appDir, rel), 'utf8');

/**
 * The write controls of each page, and the group the server files them under
 * (hospital-core SuperAdminOwnRoleWriteGuardTest GROUPS; ActingCapabilities).
 *
 *  - offered:    handlers the template calls; each call is gated AND the method returns early.
 *  - handlers:   methods reached only through an event of a child (no call to gate); return early.
 *  - inline:     template text that performs or opens the write without a method; gated wherever it appears.
 *  - predicates: members the template gates on; their definition asks the server's answer.
 *  - requires:   template text that must be present (a gate handed to a child component).
 */
const PAGES = [
  // ── QA r96 ────────────────────────────────────────────────────────────────
  {
    page: 'maternity labour record',
    file: 'maternity/labor-tab',
    capability: ['clinicalWrite'],
    offered: [
      'openStartForm',
      'submitStart',
      'openEntryForm',
      'submitEntry',
      'openDeliveryForm',
      'submitDelivery',
      'openTransfer',
      'submitTransfer',
      'openArrival',
      'submitArrival',
    ],
    inline: ['entryFormOpen.set(true)', 'startFormOpen.set(true)', 'deliveryFormOpen.set(true)'],
    predicates: ['canTransfer', 'canRecordArrival'],
  },
  {
    page: 'maternity prenatal visits',
    file: 'maternity/prenatal-tab',
    capability: ['appointmentWrite'],
    offered: ['openReschedule', 'submitReschedule', 'openReminder', 'submitReminder'],
    inline: ['routerLink="/appointments/new"'],
    predicates: ['canReschedule', 'canRemind', 'bookLinks'],
  },
  {
    page: 'bed board',
    file: 'bed-board/bed-board',
    capability: ['clinicalWrite'],
    offered: [
      'openPrecautions',
      'submitPrecaution',
      'discontinue',
      'confirmDiscontinue',
      'openTransfer',
      'submitTransfer',
      'completeTransfer',
      'confirmLaborTransferCompletion',
      'cancelTransfer',
      'confirmCancelTransfer',
    ],
  },
  {
    page: 'encounter drawer: the visit steps',
    file: 'encounters/encounters',
    capability: ['clinicalWrite'],
    offered: ['startEncounter', 'completeExamination', 'openCheckout', 'openEdit'],
    inline: ['*ngTemplateOutlet="addendumForm"'],
    predicates: ['canStartEncounter', 'canCompleteExamination', 'canCheckOut', 'canEditEncounter'],
  },
  {
    page: 'encounter drawer: ready for discharge',
    file: 'encounters/encounters',
    capability: ['clinicalWrite', 'appointmentWrite'],
    offered: ['markReadyForDischarge'],
    predicates: ['canMarkReadyForDischarge'],
  },
  {
    page: 'encounter drawer: coverage check and pre-authorisation',
    file: 'encounters/encounters',
    capability: ['patientRecordWrite'],
    offered: ['openEligibilityDialog'],
    requires: [`[open]="showEligibilityDialog() && capabilities.canWrite('patientRecordWrite')"`],
  },
  {
    page: 'patient record',
    file: 'patients/patient-detail',
    capability: ['patientRecordWrite'],
    offered: ['openDemographicsEdit', 'setChartRestriction'],
    inline: ['editingDemographics.set(true)'],
    predicates: ['canEditDemographics', 'canEditPhoto', 'canChangeRestriction'],
    requires: ['[canEdit]="canEditPhoto()"'],
  },
  {
    page: 'emergency access (break-the-glass)',
    file: 'patients/break-glass-banner/break-glass-banner.component',
    capability: ['clinicalWrite', 'patientRecordWrite'],
    offered: ['openModal'],
    handlers: ['submit'],
    predicates: ['canDeclare'],
  },
  {
    page: 'patients list',
    file: 'patients/patient-list',
    capability: ['patientRecordWrite'],
    inline: ['routerLink="/patients/new"'],
  },
  {
    page: 'reception desk',
    file: 'reception/reception-cockpit/reception-cockpit.component',
    capability: ['appointmentWrite'],
    offered: ['openWalkIn', 'openCheckIn'],
    handlers: ['onFlowBoardStatusChanged', 'onCloseUnseenRequested'],
    inline: ['showWalkIn.set(true)', '<app-walkin-dialog', '<app-checkin-dialog'],
    predicates: ['canCheckIn'],
    requires: [`[readOnly]="!capabilities.canWrite('appointmentWrite')"`],
  },
  {
    page: 'reception waiting list',
    file: 'reception/waitlist-panel/waitlist-panel.component',
    capability: ['appointmentWrite'],
    offered: [
      'openAddForm',
      'submitAdd',
      'openOfferModal',
      'submitOffer',
      'acceptOffer',
      'declineOffer',
      'askCloseEntry',
    ],
    handlers: ['closeEntry'],
  },
  {
    page: 'reception recalls',
    file: 'reception/recalls-panel/recalls-panel.component',
    capability: ['appointmentWrite'],
    offered: ['openAddForm', 'submitAdd', 'closeRecall', 'askCancelRecall'],
    handlers: ['cancelRecall'],
    inline: ['routerLink="/appointments/new"'],
  },
  {
    page: 'reception payments due',
    file: 'reception/payment-pending-panel/payment-pending-panel.component',
    capability: ['moneyWrite'],
    offered: ['openPayDialog', 'submitPayment'],
  },
  {
    page: 'panels',
    file: 'panel/panel',
    capability: ['patientRecordWrite'],
    offered: ['openAssign', 'submitAssign', 'openEnd', 'submitEnd'],
    predicates: ['canEmpanel'],
  },
  {
    page: 'lab instruments',
    file: 'lab/lab-instruments/lab-instruments',
    capability: ['labQualityWrite'],
    offered: ['openCreate', 'openEdit', 'save', 'reactivate', 'deactivate'],
    predicates: ['canChange'],
  },
  {
    page: 'lab quality control',
    file: 'lab/lab-qc-dashboard/lab-qc-dashboard',
    capability: ['labQualityWrite'],
    offered: ['openRecordForm', 'recordRun'],
    predicates: ['canRecord'],
  },
  {
    page: 'staff scheduling',
    file: 'scheduling/scheduling',
    capability: ['appointmentWrite'],
    offered: ['openShiftModal', 'openBulkModal', 'submitShift', 'submitBulk'],
    predicates: ['canPlan'],
  },
  // ── #1613 (the first pass): checked by the class rule and the injection rule ──
  { page: 'admissions', file: 'admissions/admissions', capability: ['clinicalWrite'] },
  {
    page: 'appointment detail',
    file: 'appointments/appointment-detail',
    capability: ['appointmentWrite'],
  },
  {
    page: 'appointments list',
    file: 'appointments/appointment-list',
    capability: ['appointmentWrite'],
  },
  { page: 'billing', file: 'billing/billing', capability: ['moneyWrite'] },
  {
    page: 'lab release worklist',
    file: 'lab/lab-release-worklist/lab-release-worklist',
    capability: ['clinicalWrite'],
  },
  {
    page: 'advance directives',
    file: 'patients/advance-directives/advance-directives-tab.component',
    capability: ['clinicalWrite'],
  },
  {
    page: 'fluid balance',
    file: 'patients/fluid-balance/fluid-balance-tab.component',
    capability: ['clinicalWrite'],
  },
  { page: 'dispensing', file: 'pharmacy/dispensing', capability: ['dispensingWrite'] },
  {
    page: 'counter sale',
    file: 'pharmacy/counter-sale',
    capability: ['dispensingWrite'],
    offered: ['submit'],
  },
  { page: 'goods receipt', file: 'pharmacy/goods-receipt', capability: ['stockWrite'] },
  { page: 'inventory', file: 'pharmacy/inventory-dashboard', capability: ['stockWrite'] },
  {
    page: 'pharmacy checkout',
    file: 'pharmacy/pharmacy-checkout',
    capability: ['moneyWrite'],
    offered: ['submit'],
  },
  { page: 'stock adjustment', file: 'pharmacy/stock-adjustment', capability: ['stockWrite'] },
  { page: 'stock count', file: 'pharmacy/stock-count', capability: ['stockWrite'] },
  { page: 'prescriptions', file: 'prescriptions/prescriptions', capability: ['clinicalWrite'] },
  { page: 'record release', file: 'roi/roi', capability: ['recordReleaseDecide'] },
];

/**
 * Class rule exceptions: a guarded method the template calls outside a gated block, and why that
 * call offers no write. `file :: method`. An entry that excuses nothing fails.
 */
const CALLED_UNGATED = {
  'src/app/encounters/encounters.ts :: addAddendum':
    'inside <ng-template #addendumForm>: stamped only by its two outlets, each in a canWrite(clinicalWrite) condition (the table checks the outlets)',
  'src/app/reception/reception-cockpit/reception-cockpit.component.ts :: onFlowBoardStatusChanged':
    'an event of the flow board, which is shown for reading; [readOnly] is handed to it (the table requires it) and the handler returns early',
  'src/app/reception/reception-cockpit/reception-cockpit.component.ts :: onCloseUnseenRequested':
    'an event of the flow board, which is shown for reading; [readOnly] is handed to it (the table requires it) and the handler returns early',
};

/** Components that inject the service without asking it, and why. */
const INJECTS_WITHOUT_ASKING = {
  'src/app/shell/shell.ts':
    'starts the service so the displayed time zone follows the selected hospital; offers no write',
};

const sourcesOf = (file) => ({ html: read(`${file}.html`), ts: read(`${file}.ts`) });

for (const entry of PAGES) {
  test(`r96 capability gate: ${entry.page}`, () => {
    assert.ok(
      existsSync(join(appDir, `${entry.file}.ts`)),
      `${entry.file}.ts no longer exists: update PAGES`,
    );
    const { html, ts } = sourcesOf(entry.file);
    const caps = entry.capability;
    const problems = [];

    if (!/inject\(ActingCapabilitiesService\)/.test(ts)) {
      problems.push(`${entry.file}.ts does not inject ActingCapabilitiesService`);
    }
    for (const name of entry.offered ?? []) {
      const calls = [...html.matchAll(new RegExp(`(?<![\\w$.])${name}\\(`, 'g'))].length;
      if (calls === 0) problems.push(`${name}() is no longer called by the template: update PAGES`);
      for (const hit of ungatedOccurrences(html, ts, `${name}(`, caps)) {
        problems.push(
          `${entry.file}.html:${hit.line} offers ${name}() outside a canWrite(${caps.join('|')}) condition: ${hit.snippet}`,
        );
      }
    }
    for (const name of [...(entry.offered ?? []), ...(entry.handlers ?? [])]) {
      if (!classMembers(ts).has(name)) {
        problems.push(`${entry.file}.ts has no method ${name}: update PAGES`);
      } else if (!methodReturnsEarly(ts, name, caps)) {
        problems.push(
          `${entry.file}.ts ${name}() does not return early without canWrite(${caps.join('|')})`,
        );
      }
    }
    for (const text of entry.inline ?? []) {
      for (const hit of ungatedOccurrences(html, ts, text, caps)) {
        problems.push(
          `${entry.file}.html:${hit.line} has ${text} outside a canWrite(${caps.join('|')}) condition`,
        );
      }
    }
    const gated = gatedMembers(ts, caps);
    for (const name of entry.predicates ?? []) {
      if (gated.get(name) !== 'positive') {
        problems.push(`${entry.file}.ts ${name} no longer asks canWrite(${caps.join('|')})`);
      }
    }
    for (const text of entry.requires ?? []) {
      if (!html.includes(text)) problems.push(`${entry.file}.html no longer has ${text}`);
    }
    assert.deepEqual(problems, []);
  });
}

test('r96 capability gate: a method guarded on canWrite is gated wherever a template calls it', () => {
  const problems = [];
  const excused = new Set();
  for (const { file, text: ts } of componentSources()) {
    if (!/inject\(ActingCapabilitiesService\)/.test(ts)) continue;
    const htmlPath = join(appDir, '..', '..', file.replace(/\.ts$/, '.html'));
    if (!existsSync(htmlPath)) continue;
    const html = readFileSync(htmlPath, 'utf8');
    // Any group the component asks about: which one a control needs is the table's business.
    const caps = capabilitiesNamed(ts);
    for (const name of earlyReturningMethods(ts)) {
      for (const hit of ungatedOccurrences(html, ts, `${name}(`, caps)) {
        const key = `${file} :: ${name}`;
        if (CALLED_UNGATED[key]) excused.add(key);
        else {
          problems.push(
            `${file.replace(/\.ts$/, '.html')}:${hit.line} calls ${name}() outside a canWrite(${caps.join('|')}) condition: ${hit.snippet}`,
          );
        }
      }
    }
  }
  assert.deepEqual(problems, []);
  assert.deepEqual(
    Object.keys(CALLED_UNGATED).filter((key) => !excused.has(key)),
    [],
    'CALLED_UNGATED entries that excuse nothing',
  );
});

test('r96 capability gate: a component that injects the service asks it', () => {
  const silent = [];
  const excused = new Set();
  for (const { file, text } of componentSources()) {
    if (!/inject\(ActingCapabilitiesService\)/.test(text)) continue;
    const htmlPath = join(appDir, '..', '..', file.replace(/\.ts$/, '.html'));
    const html = existsSync(htmlPath) ? readFileSync(htmlPath, 'utf8') : '';
    if (/\bcanWrite\(/.test(text) || /\bcanWrite\(/.test(html)) continue;
    if (INJECTS_WITHOUT_ASKING[file]) excused.add(file);
    else silent.push(file);
  }
  assert.deepEqual(
    silent,
    [],
    'injects ActingCapabilitiesService but neither it nor its template calls canWrite(',
  );
  assert.deepEqual(
    Object.keys(INJECTS_WITHOUT_ASKING).filter((file) => !excused.has(file)),
    [],
    'INJECTS_WITHOUT_ASKING entries that excuse nothing',
  );
});

test('r96 capability gate: the scanner sees an ungated control (self-test)', () => {
  const ts = `
export class Sample {
  protected readonly capabilities = inject(ActingCapabilitiesService);
  readonly canTransfer = computed(
    () => this.capabilities.canWrite('clinicalWrite') && this.roles.has('ROLE_NURSE'),
  );
  readonly readsOnly = () => !this.capabilities.canWrite('clinicalWrite');
  canSee(): boolean {
    return this.roles.has('ROLE_NURSE');
  }
  openTransfer(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.open.set(true);
  }
  unguarded(): void {
    this.open.set(true);
  }
  viaPredicate(): void {
    if (!this.busy() && !this.canTransfer()) return;
    this.open.set(true);
  }
}`;
  const caps = ['clinicalWrite'];
  const offered = (html) => ungatedOccurrences(html, ts, 'openTransfer(', caps).length;

  // Ungated: no condition, a role-only condition, the wrong group, the negation, the @else branch.
  assert.equal(offered(`<button (click)="openTransfer()">x</button>`), 1);
  assert.equal(offered(`@if (canSee()) { <button (click)="openTransfer()">x</button> }`), 1);
  assert.equal(
    offered(
      `@if (capabilities.canWrite('moneyWrite')) { <button (click)="openTransfer()">x</button> }`,
    ),
    1,
  );
  assert.equal(
    offered(
      `@if (!capabilities.canWrite('clinicalWrite')) { <button (click)="openTransfer()">x</button> }`,
    ),
    1,
  );
  assert.equal(offered(`@if (!canTransfer()) { <button (click)="openTransfer()">x</button> }`), 1);
  assert.equal(offered(`@if (readsOnly()) { <button (click)="openTransfer()">x</button> }`), 1);
  assert.equal(
    offered(
      `@if (capabilities.canWrite('clinicalWrite')) { <p>a</p> } @else { <button (click)="openTransfer()">x</button> }`,
    ),
    1,
  );
  assert.equal(
    offered(
      `@if (capabilities.canWrite('clinicalWrite')) { <p>{{ a }}</p> } <button (click)="openTransfer()">x</button>`,
    ),
    1,
  );

  // Gated: directly, through a member, through a negated negative member, nested, with an alias.
  assert.equal(
    offered(
      `@if (capabilities.canWrite('clinicalWrite')) { <button (click)="openTransfer()">x</button> }`,
    ),
    0,
  );
  assert.equal(offered(`@if (canTransfer()) { <button (click)="openTransfer()">x</button> }`), 0);
  assert.equal(offered(`@if (!readsOnly()) { <button (click)="openTransfer()">x</button> }`), 0);
  assert.equal(
    offered(
      `@if (open() && capabilities.canWrite('clinicalWrite')) { @for (b of beds; track b) { @if (b.free) { <a [queryParams]="{ id: b.id }" (click)="openTransfer()">{{ b.label }}</a> } } }`,
    ),
    0,
  );
  assert.equal(
    offered(
      `@if (capabilities.canWrite('clinicalWrite') && target(); as t) { <button (click)="openTransfer()">x</button> }`,
    ),
    0,
  );
  // A comment is not an offer.
  assert.equal(offered(`<!-- (click)="openTransfer()" -->`), 0);

  assert.equal(methodReturnsEarly(ts, 'openTransfer', caps), true);
  assert.equal(methodReturnsEarly(ts, 'viaPredicate', caps), true);
  assert.equal(methodReturnsEarly(ts, 'unguarded', caps), false);
  assert.equal(methodReturnsEarly(ts, 'openTransfer', ['moneyWrite']), false);
  assert.deepEqual(earlyReturningMethods(ts), ['openTransfer']);
  assert.equal(gatedMembers(ts, caps).get('canTransfer'), 'positive');
  assert.equal(gatedMembers(ts, caps).get('readsOnly'), 'negative');
  assert.equal(gatedMembers(ts, caps).has('canSee'), false);
  assert.equal(conditionGates(`a && capabilities.canWrite('clinicalWrite')`, ts, caps), true);
  assert.equal(controlFlowBlocks(`@if (a) { {{ x }} } @else if (b) { y }`).length, 2);
});
