// Review of #1729 (High, privacy): a document belongs to the patient, order or
// specimen on screen when it was asked for. The document context let it go on
// a change of path only, so two switches slipped through:
//  - /prescriptions?patientId=A to ?patientId=B (a query-only navigation);
//  - the lab's specimen dialog opened for another order (no navigation).
// Patient A's ordonnance or specimen label, still on its way or blocked, was
// then opened or offered on patient B.
//
// Class: a page that opens documents switches its subject (patient, order,
// specimen, encounter, invoice) without changing its path, and never tells
// DocumentContextService, so the previous subject's document reads are not
// cancelled and its blocked-PDF offer stays.
//
// Rule: every component that opens a document (openForPrint, the blocked-PDF
// service's open, a `responseType: 'blob'` read, or a call to a service
// method that sends one) either calls `documentContext.subjectChanged()` where
// its subject changes, or is listed below with the reason it has no in-page
// subject switch. A new document page fails the build until it does one or
// the other.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

import { componentSources } from './component-sources.mjs';
import {
  blobReaders,
  documentOpenings,
  injectedFields,
  scopeSwitches,
  unsignalledSubjectAssignments,
  signalsSubjectChange,
  stuckOnCancel,
} from './document-subject-scan.mjs';
import { PORTAL_DIR } from './template-gate.mjs';

/**
 * Document pages with no subject switch of their own: why. `signalledBy`: the
 * host page that owns the subject and calls subjectChanged() for it (checked).
 */
const NO_IN_PAGE_SUBJECT = {
  'src/app/super-admin/watch/watch.ts': {
    why: "the watch agents' findings workbook: no patient, no selected record",
  },
  'src/app/billing/cash-session/cash-session.component.ts': {
    why: "the till's cash sheets: no patient; each sheet is asked from its own row",
  },
  'src/app/billing/cash-session/cash-supervisor.component.ts': {
    why: "the day's cash report and journal for a date: no patient, no selected record",
  },
  'src/app/billing/insurer-claims/claim-batch-detail.component.ts': {
    why: 'one claim batch, fixed by the route path (/…/claim-batches/:id): a path change',
  },
  'src/app/billing/insurer-claims/insurer-receivables.component.ts': {
    why: "the hospital's receivables exports (ageing, reconciliation): no patient",
  },
  'src/app/billing/price-list/price-list.component.ts': {
    why: "the hospital's price list export: no patient",
  },
  'src/app/billing/refunds/invoice-refunds.component.ts': {
    why: "the refunds of the invoice open in billing's detail; billing says when that invoice changes",
    signalledBy: 'src/app/billing/billing.ts',
  },
  'src/app/chat/chat.ts': {
    why: 'attachments are kept by their own id and drawn on their own message only: nothing is opened or offered',
  },
  'src/app/clinical-rules/clinical-rules.component.ts': {
    why: "the hospital's sign-off pack: no patient; a hospital change is already a context change",
  },
  'src/app/encounters/medical-certificate-dialog/medical-certificate-dialog.component.ts': {
    why: 'a dialog for one visit, made anew on each open; the visits page says when its visit changes',
    signalledBy: 'src/app/encounters/encounters.ts',
  },
  'src/app/lab/lab-test-config/lab-test-config.ts': {
    why: "the hospital's test catalogue export: no patient",
  },
  'src/app/patient-portal/my-billing/my-billing.component.ts': {
    why: "the signed-in patient's own invoices: one person per session (identityEnded$)",
  },
  'src/app/patient-portal/my-documents/my-documents.component.ts': {
    why: "the signed-in patient's own documents: one person per session (identityEnded$)",
  },
  'src/app/patient-portal/my-imaging/my-imaging.component.ts': {
    why: "the reader's own imaging, or a grantor's fixed by the route path (/my-family-access/:id)",
  },
  'src/app/patient-portal/my-medications/my-medications.component.ts': {
    why: "the signed-in patient's own prescriptions: one person per session (identityEnded$)",
  },
  'src/app/patient-portal/my-records/record-rights.component.ts': {
    why: "the signed-in patient's own record copy: one person per session (identityEnded$)",
  },
  'src/app/patients/documents-tab/documents-tab.component.ts': {
    why: "a tab of the patient's chart, whose patient is the route path (/patients/:id)",
  },
  'src/app/patients/patient-detail.ts': {
    why: 'the patient is the route path (/patients/:id): another patient is a path change',
  },
  'src/app/patients/patient-photo/patient-photo.component.ts': {
    why: "the photo in the patient's chart header, whose patient is the route path (/patients/:id)",
  },
  'src/app/pharmacy/pharmacy-claims.ts': {
    why: "the pharmacy's claim exports by status: no selected patient",
  },
  'src/app/roi/roi.ts': {
    why: 'the record copies of a list of requests, each asked from its own row; no selected patient or request',
  },
  'src/app/super-admin/audit-search/audit-search.ts': {
    why: 'the audit search export of the filters on screen: no selected patient',
  },
};

test('every page that opens a document says when its subject changes, or says why it has none', () => {
  const sources = componentSources();
  const readers = blobReaders(sources);
  const byFile = new Map(sources.map((s) => [s.file, s.text]));
  const silent = [];
  const redundant = [];
  const seen = new Set();
  for (const { file, text } of sources) {
    const openings = documentOpenings(text, readers);
    if (openings.length === 0) continue;
    seen.add(file);
    const signals = signalsSubjectChange(text);
    if (file in NO_IN_PAGE_SUBJECT) {
      if (signals) redundant.push(file);
    } else if (!signals) {
      silent.push(`${file}:${openings[0].line} (${openings.map((o) => o.what).join(', ')})`);
    }
  }
  assert.deepEqual(
    silent,
    [],
    "opens a document: call DocumentContextService.subjectChanged() where the page's patient/order/specimen/encounter/invoice changes without a path change, or list it in NO_IN_PAGE_SUBJECT with why it has none",
  );
  assert.deepEqual(redundant, [], 'calls subjectChanged(): remove it from NO_IN_PAGE_SUBJECT');
  const stale = Object.keys(NO_IN_PAGE_SUBJECT).filter((f) => !seen.has(f));
  assert.deepEqual(stale, [], 'listed but no longer opens a document: remove it');
  for (const [file, { why, signalledBy }] of Object.entries(NO_IN_PAGE_SUBJECT)) {
    assert.ok(why.trim().length >= 20, `${file}: say why the page has no subject switch`);
    if (signalledBy) {
      assert.ok(
        signalsSubjectChange(byFile.get(signalledBy) ?? ''),
        `${file}: its host ${signalledBy} must call subjectChanged()`,
      );
    }
  }
  // The scan must keep finding the two pages of the finding: an empty scan passes nothing.
  for (const file of ['src/app/prescriptions/prescriptions.ts', 'src/app/lab/lab.ts']) {
    assert.ok(seen.has(file), `${file}: the scan no longer sees its document read`);
  }
  assert.ok(readers.length >= 20, `only ${readers.length} blob readers found: the scan is broken`);
});

/**
 * Review of #1729 (Rex, at bc988bfc8): the dispensing page closed its form on a
 * switch of pharmacy but kept the previous pharmacy's lot label, still on its
 * way or blocked and offered. On a page that opens documents, a handler that
 * switches the page's pharmacy, store or hospital calls subjectChanged() in its
 * own body, unless it only fills a field of a form (listed with why).
 */
const FORM_FIELD_SWITCHES = {
  'src/app/lab/lab.ts#onHospitalChange':
    "the hospital field of the new-order form; the specimen dialog's order is signalled by openSpecimens",
  'src/app/prescriptions/prescriptions.ts#onDispatchPharmacyChange':
    'the pharmacy an e-prescription is dispatched to: a field of the dispatch, not the prescription on screen',
};

test('on a page that opens documents, a switch of pharmacy, store or hospital is a switch of subject', () => {
  const sources = componentSources();
  const readers = blobReaders(sources);
  const silent = [];
  const listed = new Set();
  const found = [];
  for (const { file, text } of sources) {
    if (documentOpenings(text, readers).length === 0) continue;
    for (const { method, line, signals } of scopeSwitches(text)) {
      const key = `${file}#${method}`;
      found.push(key);
      if (key in FORM_FIELD_SWITCHES) {
        listed.add(key);
        if (signals)
          silent.push(`${key}: calls subjectChanged(); remove it from FORM_FIELD_SWITCHES`);
      } else if (!signals) {
        silent.push(`${file}:${line} ${method}`);
      }
    }
  }
  assert.deepEqual(
    silent,
    [],
    "switches the page's pharmacy/store/hospital: call DocumentContextService.subjectChanged() in the handler, or list it in FORM_FIELD_SWITCHES with why it only fills a form field",
  );
  const stale = Object.keys(FORM_FIELD_SWITCHES).filter((k) => !listed.has(k));
  assert.deepEqual(stale, [], 'listed but no longer a switch on a document page: remove it');
  for (const [key, why] of Object.entries(FORM_FIELD_SWITCHES)) {
    assert.ok(why.trim().length >= 20, `${key}: say why it only fills a form field`);
  }
  // The finding's own handler must stay in sight: an empty scan passes nothing.
  assert.ok(
    found.includes('src/app/pharmacy/dispensing.ts#onPharmacyChange'),
    'the scan no longer sees dispensing',
  );
});

test('self-test: a scope switch is found, and only a call in its own body counts', () => {
  const page = `@Component({})
export class P {
  onPharmacyChange(): void {
    this.closeForm();
  }
  async onStoreChange(next: string): Promise<void> {
    // this.documentContext.subjectChanged();
    this.store = next;
  }
  onSourceHospitalChange(id: string): void {
    this.documentContext.subjectChanged();
    this.load(id);
  }
  other(): void {
    this.documentContext.subjectChanged();
  }
}`;
  assert.deepEqual(
    scopeSwitches(page).map(({ method, signals }) => [method, signals]),
    [
      ['onPharmacyChange', false],
      ['onStoreChange', false],
      ['onSourceHospitalChange', true],
    ],
  );
});

test('a document read cancelled by a change of subject never leaves its page busy', () => {
  const sources = componentSources();
  const readers = blobReaders(sources);
  const stuck = [];
  let checked = 0;
  for (const { file, text } of sources) {
    if (documentOpenings(text, readers).length === 0) continue;
    checked++;
    for (const { line, what } of stuckOnCancel(text, readers))
      stuck.push(`${file}:${line} (${what})`);
  }
  assert.deepEqual(
    stuck,
    [],
    'sets a busy flag back only in next/error: a read cancelled by the document interceptor completes without a value. Reset it in finalize(() => ...) (or a complete handler)',
  );
  assert.ok(checked >= 20, `only ${checked} document pages scanned: the scan is broken`);
});

test('self-test: a busy flag reset only in next/error is found; finalize or complete clears it', () => {
  const readers = [{ service: 'XService', method: 'labelPdf', file: 'x.service.ts' }];
  const page = (subscribe) => `@Component({})
export class P {
  private readonly svc = inject(XService);
  print(): void {
    this.printing.set(true);
    this.svc
      .labelPdf('a')
${subscribe}
  }
}`;
  const bare = `      .subscribe({
        next: () => this.printing.set(false),
        error: () => this.printing.set(false),
      });`;
  assert.equal(stuckOnCancel(page(bare), readers).length, 1);
  const finalized = `      .pipe(finalize(() => this.printing.set(false)))
      .subscribe({ next: () => undefined });`;
  assert.equal(stuckOnCancel(page(finalized), readers).length, 0);
  const completed = `      .subscribe({
        next: () => this.printing.set(false),
        error: () => this.printing.set(false),
        complete: () => this.printing.set(false),
      });`;
  assert.equal(stuckOnCancel(page(completed), readers).length, 0);
  const noFlag = `      .subscribe({ next: (b) => save(b), error: () => this.failed.set(true) });`;
  assert.equal(stuckOnCancel(page(noFlag), readers).length, 0);
  // A comment naming finalize is not code.
  const commented = `      // finalize(() => ...) is not needed
      .subscribe({ next: () => this.downloadingId.set(null) });`;
  assert.equal(stuckOnCancel(page(commented), readers).length, 1);
});

test("a page's document subject changes, to another one or back to none, only past subjectChanged()", () => {
  const offenders = [];
  let seen = 0;
  for (const { file, text } of componentSources()) {
    if (!/@Component\s*\(/.test(text)) continue;
    for (const { line, field, why } of unsignalledSubjectAssignments(text)) {
      offenders.push(`${file}:${line} ${field} (${why})`);
    }
    if (/this\.rowsPatientId\s*=/.test(text)) seen++;
  }
  assert.deepEqual(
    offenders,
    [],
    "assign the page's subject field next to DocumentContextService.subjectChanged() (one setter for every transition, null included)",
  );
  assert.ok(seen >= 1, 'the scan no longer sees the prescriptions subject field');
});

test('self-test: a subject set back to null without the call is found; a setter that signals is not', () => {
  const unsignalled = `@Component({})
class P {
  load() {
    this.rowsPatientId = null;
    this.list();
  }
}`;
  assert.deepEqual(unsignalledSubjectAssignments(unsignalled), [
    { line: 4, field: 'rowsPatientId', why: 'outside setRowsPatient' },
  ]);
  // Review of #1743 (gpt-6.2-astra): a call nearby under « if (id) » never signals the way back to
  // none, and a field with a setter is written only there.
  const conditional = `@Component({})
class P {
  load(id: string | null) {
    if (id) this.documentContext.subjectChanged();
    this.ordersSubjectId = id;
  }
  pick(id: string | null) {
    if (id) this.documentContext.subjectChanged();
    this.rowsPatientId = id;
  }
}`;
  assert.deepEqual(
    unsignalledSubjectAssignments(conditional).map((h) => [h.line, h.why]),
    [
      [5, 'subjectChanged() under a condition that skips a transition'],
      [9, 'outside setRowsPatient'],
    ],
  );
  const setter = `@Component({})
class P {
  private setRowsPatient(id: string | null): void {
    if (id === this.rowsPatientId) return;
    this.rowsPatientId = id;
    this.documentContext.subjectChanged();
  }
  open(o: O) {
    if (this.specimensSubjectId !== o.id) this.documentContext.subjectChanged();
    this.specimensSubjectId = o.id;
  }
}`;
  assert.deepEqual(unsignalledSubjectAssignments(setter), []);
  assert.deepEqual(unsignalledSubjectAssignments('this.rowsPatientId === null;'), []);
});

test('the document context treats subject query parameters as another subject and offers subjectChanged()', () => {
  const src = readFileSync(resolve(PORTAL_DIR, 'src/app/core/document-context.service.ts'), 'utf8');
  assert.match(src, /^\s{2}subjectChanged\(\): void \{\s*this\.subject\$\.next\(\);/m);
  assert.match(src, /merge\([^]*this\.subject\$[^]*\)\.pipe\(/);
  assert.match(src, /pageSubject\(e\.url\)\s*!==\s*pageSubject\(this\.router\.url\)/);
  const keys = /SUBJECT_QUERY_KEYS[^=]*=\s*\[([^\]]*)\]/.exec(src)?.[1] ?? '';
  for (const key of ['patientId', 'encounterId', 'order', 'invoiceId']) {
    assert.ok(keys.includes(`'${key}'`), `SUBJECT_QUERY_KEYS lacks ${key}`);
  }
  for (const key of ['tab', 'page', 'q', 'status']) {
    assert.ok(!keys.includes(`'${key}'`), `${key} is a view of the same subject, not another one`);
  }
});

test('self-test: readers, openings and the subject call are found; comments and strings are not code', () => {
  const service = {
    file: 'src/app/services/x.service.ts',
    text: `@Injectable({ providedIn: 'root' })
export class XService {
  private readonly http = inject(HttpClient);
  list(): Observable<X[]> {
    return this.http.get<X[]>('/x');
  }
  labelPdf(id: string): Observable<Blob> {
    return this.http.get(\`/x/\${id}.pdf\`, { responseType: 'blob' });
  }
  receipt(
    id: string,
  ): Observable<HttpResponse<Blob>> {
    return this.http.get(\`/r/\${id}\`, { observe: 'response', responseType: 'blob' });
  }
}`,
  };
  const readers = blobReaders([service]);
  assert.deepEqual(
    readers.map((r) => `${r.service}.${r.method}`),
    ['XService.labelPdf', 'XService.receipt'],
  );

  const page = (body) => `@Component({ selector: 'app-x', template: '' })
export class XPage {
  private readonly svc = inject(XService);
  private readonly print = inject(PrintLabelService);
  private readonly pdf = inject(BlockedPdfService);
  readonly frame = signal(1);
${body}
}`;
  const what = (body) => documentOpenings(page(body), readers).map((h) => h.what);
  assert.deepEqual(what('a() { this.svc.labelPdf(id).subscribe(); }'), ['XService.labelPdf']);
  assert.deepEqual(what('a() { this.svc\n      .receipt(id)\n      .subscribe(); }'), [
    'XService.receipt',
  ]);
  assert.deepEqual(what('a(b: Blob) { this.print.openForPrint(b, "x.pdf"); }'), ['openForPrint']);
  assert.deepEqual(what('a(b: Blob) { this.pdf.open(b, "x.pdf"); }'), ['BlockedPdfService.open']);
  assert.deepEqual(what("a() { this.http.get('/y', { responseType: 'blob' }); }"), ['blob read']);
  // Not a document read: a JSON read of the same service, a signal named like a reader, a comment.
  assert.deepEqual(what('a() { this.svc.list(); this.frame(); }'), []);
  assert.deepEqual(what('// this.svc.labelPdf(id)\na() {}'), []);
  // A method of the same name on another service is not this reader.
  assert.deepEqual(
    documentOpenings(
      '@Component({})\nexport class Y { private readonly other = inject(OtherService);\n a() { this.other.labelPdf(1); } }',
      readers,
    ),
    [],
  );
  // A service is not a page.
  assert.deepEqual(documentOpenings(service.text, readers), []);
  assert.deepEqual(injectedFields('constructor(private readonly svc: XService) {}', 'XService'), [
    'svc',
  ]);

  assert.ok(signalsSubjectChange('a() { this.documentContext.subjectChanged(); }'));
  assert.ok(!signalsSubjectChange('// this.documentContext.subjectChanged();'));
  assert.ok(!signalsSubjectChange("const s = 'documentContext.subjectChanged()';"));
  assert.ok(!signalsSubjectChange('subjectChanged(): void {}'));
});
