// QA R107-04 guard: every row of a patient-portal list names the hospital it came from.
//
// A patient registered at two hospitals saw, on « Mes visites » and « Mes factures », which
// hospital each visit and invoice came from, but not on « Mes résultats » or « Mes
// médicaments »: the backend sent the hospital, the portal's row types dropped it. The same gap
// sat on the vaccinations card, the documents, the past appointments, the surgical history, the
// proxy viewer's tables and the patient's dashboard widgets.
//
// The class: a list of the patient's records rendered without the record's own hospital. So:
//
//   1. Every `@for` in every template under src/app/patient-portal (and the patient widgets of
//      the dashboard) renders the shared label, `class="pli-hospital"` (the visits list's), or is
//      listed in EXEMPT below with why its rows carry no hospital (a picker, a chip list, a
//      patient-reported entry, or a row whose DTO has no hospital yet, with its defect id).
//      A new portal list fails here until it decides.
//   2. The row types the labels read declare the hospital, in the portal service and in the
//      backend DTO the portal reads — from the record's own hospital, never the caller's.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

import { templatesIn } from './inline-templates.mjs';

const PORTAL = fileURLToPath(new URL('../../', import.meta.url));
const APP = join(PORTAL, 'src', 'app');
const CORE_DTO = join(
  PORTAL,
  '..',
  'hospital-core',
  'src',
  'main',
  'java',
  'com',
  'example',
  'hms',
  'payload',
  'dto',
);

/** The shared hospital label of a portal row (my-visits' `pli-hospital`). */
const LABEL = /\bpli-hospital\b/;

/**
 * Every `@for` block of a template: its iterable expression, its body and its 1-based line.
 * The header's parentheses and the body's braces are matched (interpolations and object
 * literals in a translate call are balanced, so they count out).
 */
export function forBlocks(text) {
  const blocks = [];
  const head = /@for\s*\(/g;
  for (let m = head.exec(text); m; m = head.exec(text)) {
    let i = m.index + m[0].length;
    let depth = 1;
    const start = i;
    while (i < text.length && depth > 0) {
      if (text[i] === '(') depth++;
      else if (text[i] === ')') depth--;
      i++;
    }
    const header = text.slice(start, i - 1);
    const open = text.indexOf('{', i);
    let j = open + 1;
    depth = 1;
    while (j < text.length && depth > 0) {
      if (text[j] === '{') depth++;
      else if (text[j] === '}') depth--;
      j++;
    }
    const iterable = /\bof\s+([^;]+?)\s*;/.exec(header)?.[1]?.replace(/\s+/g, ' ') ?? header;
    blocks.push({
      iterable,
      body: text.slice(open + 1, j - 1),
      line: text.slice(0, m.index).split('\n').length,
    });
  }
  return blocks;
}

/** The loops of a template that render no hospital label, keyed `file::iterable`. */
export function unlabelledLoops(rel, text, lineOffset = 0) {
  return forBlocks(text)
    .filter((b) => !LABEL.test(b.body))
    .map((b) => ({ key: `${rel}::${b.iterable}`, line: b.line + lineOffset }));
}

/**
 * Loops that render no hospital, each with why. A row of the patient's own clinical or billing
 * record is never exempt for convenience: one whose DTO has no hospital yet is listed with the
 * defect id that owns it.
 */
const EXEMPT = {
  // ── Pickers, choices and filters: no record, nothing to attribute.
  'src/app/patient-portal/my-appointments/my-appointments.component.html::hospitals()':
    'booking picker: the option IS the hospital',
  'src/app/patient-portal/my-appointments/my-appointments.component.html::departments()':
    'booking picker inside the chosen hospital',
  'src/app/patient-portal/my-appointments/my-appointments.component.html::providers()':
    'booking picker inside the chosen hospital',
  'src/app/patient-portal/my-appointments/my-appointments.component.html::openSlots()':
    'booking slot picker inside the chosen hospital',
  'src/app/patient-portal/my-appointments/my-appointments.component.html::rescheduleSlots()':
    "reschedule slot picker inside the appointment's own hospital",
  'src/app/patient-portal/my-appointments/pre-checkin-form/pre-checkin-form.component.html::questionnaires()':
    "questions of one appointment's pre-check-in form",
  'src/app/patient-portal/my-billing/my-billing.component.html::d.lines':
    'lines of one invoice; the invoice row names the hospital',
  'src/app/patient-portal/my-billing/my-billing.component.html::d.adjustments':
    'adjustments of one invoice; the invoice row names the hospital',
  'src/app/patient-portal/my-billing/my-billing.component.html::d.payments':
    'payments of one invoice; the invoice row names the hospital',
  'src/app/patient-portal/my-billing/my-billing.component.html::rejectedShares(d)':
    'payer shares of one invoice; the invoice row names the hospital',
  'src/app/patient-portal/my-billing/my-billing.component.html::d.refunds':
    'refunds of one invoice; the invoice row names the hospital',
  'src/app/patient-portal/my-billing/my-billing.component.html::mobileMoneyOperators':
    'payment method picker',
  'src/app/patient-portal/my-documents/my-documents.component.html::documentTypes':
    'upload type picker',
  'src/app/patient-portal/my-documents/my-documents.component.html::filterTypes': 'filter chips',
  'src/app/patient-portal/my-education/my-education.component.html::stars': 'rating control',
  'src/app/patient-portal/my-screenings/my-screenings.component.html::view.availableLanguages':
    'language picker',
  'src/app/patient-portal/my-screenings/my-screenings.component.html::available()':
    'questionnaires the patient may start (the catalogue, not a record)',
  'src/app/patient-portal/my-family-access/proxy-data-viewer/proxy-data-viewer.component.html::tabs()':
    'tab bar',
  'src/app/patient-portal/my-vitals/my-vitals.component.html::group.vitals':
    'readings of one recorded group (the group is the row)',
  'src/app/patient-portal/my-imaging/my-imaging.component.html::study.reports':
    'reports of one study; the study row names the hospital',
  'src/app/patient-portal/my-imaging/my-imaging.component.html::study.images':
    'images of one study; the study row names the hospital',
  'src/app/patient-portal/my-summaries/my-summaries.component.html::s.diagnoses':
    'diagnoses of one summary; the summary names the hospital',
  'src/app/patient-portal/my-summaries/my-summaries.component.html::s.medications':
    'medications of one summary; the summary names the hospital',
  'src/app/patient-portal/prescription-document/prescription-document.component.html::items()':
    'lines of one prescription; its header names the hospital',
  'src/app/patient-portal/my-appointments/pre-checkin-form/pre-checkin-form.component.html::parsedQuestions().get(q.id) ?? []':
    'answer choices',
  'src/app/patient-portal/my-lab-results/patient-lab-trend.component.ts::axis().ticks':
    "axis ticks of one test's trend chart",
  'src/app/patient-portal/my-lab-results/patient-lab-trend.component.ts::trend().points':
    "points of one test's trend chart; the result rows name the hospital",
  'src/app/patient-portal/my-records/record-rights.component.ts::hospitals()':
    'request form picker: the option IS the hospital',

  // ── Not a hospital's record.
  'src/app/patient-portal/my-medical-history/my-medical-history.component.html::familyHistory()':
    'family history is reported by the patient, not a hospital record',
  'src/app/patient-portal/my-notifications/my-notifications.component.html::notifications()':
    'portal notifications, not a hospital record',
  'src/app/patient-portal/my-education/my-education.component.html::assigned()':
    'education catalogue items, shared across hospitals',
  'src/app/patient-portal/my-education/my-education.component.html::completed()':
    'education catalogue items, shared across hospitals',
  'src/app/patient-portal/my-education/my-education.component.html::questions()':
    "the patient's own questions about a catalogue item",
  'src/app/patient-portal/my-family-access/my-family-access.component.html::proxies()':
    'people the patient granted access to (not a hospital record)',
  'src/app/patient-portal/my-family-access/my-family-access.component.html::endedProxies()':
    'people whose access ended (not a hospital record)',
  'src/app/patient-portal/my-family-access/my-family-access.component.html::proxyAccess()':
    'patients who granted the reader access (not a hospital record)',
  'src/app/patient-portal/my-family-access/proxy-data-viewer/proxy-data-viewer.component.html::summary.allergies':
    'allergy strings: the health summary sends no hospital (same as my-records)',
  'src/app/patient-portal/my-family-access/proxy-data-viewer/proxy-data-viewer.component.html::summary.activeDiagnoses':
    'diagnosis strings: the health summary sends no hospital (R107-04 follow-up)',
  'src/app/patient-portal/my-records/my-records.component.html::summary()!.allergies':
    'allergy strings: the health summary sends no hospital (R107-04 follow-up)',
  'src/app/patient-portal/my-records/my-records.component.html::summary()!.activeDiagnoses.slice(0, conditionRows)':
    'diagnosis strings: the health summary sends no hospital (R107-04 follow-up)',

  // ── Hospital records whose DTO carries no hospital yet (R107-04 follow-up, own PR).
  'src/app/patient-portal/my-medical-history/my-medical-history.component.html::medicalHistory()':
    'R107-04 follow-up: PatientDiagnosisSummary has no hospital',
  'src/app/patient-portal/my-vitals/my-vitals.component.html::groupedVitals()':
    'R107-04 follow-up: the vitals history rows carry no hospital',
  'src/app/patient-portal/my-screenings/my-screenings.component.html::history()':
    'R107-04 follow-up: screening responses carry no hospital',
  'src/app/patient-portal/my-pharmacy-invoices/my-pharmacy-invoices.component.html::payments()':
    'R107-04 follow-up: pharmacy payments carry no hospital',
  'src/app/patient-portal/my-pharmacy-invoices/my-pharmacy-invoices.component.html::claims()':
    'R107-04 follow-up: pharmacy claims carry no hospital',
  'src/app/patient-portal/my-medications/my-medications.component.html::refills()':
    "R107-04 follow-up: a refill request carries no hospital (its prescription's row does)",
};

/** The dashboard's patient widgets: each must name the hospital like the list it previews. */
const DASHBOARD = 'src/app/dashboard/dashboard.html';
const DASHBOARD_PATIENT_LOOPS = [
  'upcomingAppointments()',
  'myMedications().slice(0, 4)',
  'myLabResults().slice(0, 4)',
  'myInvoices().slice(0, 3)',
];

function portalTemplates() {
  return templatesIn(join(APP, 'patient-portal')).map((t) => ({
    ...t,
    rel: relative(PORTAL, t.file).replaceAll('\\', '/'),
  }));
}

test('the scan finds a portal row without the hospital label', () => {
  const html = `
    @for (lab of results(); track lab.id) {
      <span class="pli-title">{{ lab.testName }}</span>
      @if (lab.corrected) { <app-badge [x]="{ a: 1 }" /> }
    }
    @for (enc of visits(); track enc.id) {
      <span class="pli-sub">{{ enc.providerName }} · <span class="pli-hospital">{{ enc.hospitalName }}</span></span>
    }`;
  assert.deepEqual(
    unlabelledLoops('x.html', html).map((l) => l.key),
    ['x.html::results()'],
  );
});

test('the scan reads a nested call in the iterable and matches nested braces', () => {
  const html = `@for (m of medications().slice(0, cardRows); track m.id) {
      @if (m.a) { {{ m.a }} } <span class="pli-hospital">{{ m.hospitalName }}</span>
    }`;
  const [block] = forBlocks(html);
  assert.equal(block.iterable, 'medications().slice(0, cardRows)');
  assert.match(block.body, /pli-hospital/);
});

test('every patient-portal list row names its hospital, or is exempt with a reason', () => {
  const missing = [];
  const unlabelled = new Set();
  for (const t of portalTemplates()) {
    for (const loop of unlabelledLoops(t.rel, t.text, t.lineOffset)) {
      unlabelled.add(loop.key);
      if (!(loop.key in EXEMPT)) missing.push(`${loop.key} (line ${loop.line})`);
    }
  }
  assert.deepEqual(
    missing,
    [],
    'a patient-portal list renders rows without class="pli-hospital" (QA R107-04): name the ' +
      "record's own hospital as my-visits does, or add the loop to EXEMPT with why",
  );
  // An exemption whose loop is gone, or that now shows the hospital, is stale.
  const stale = Object.keys(EXEMPT).filter((key) => !unlabelled.has(key));
  assert.deepEqual(stale, [], 'EXEMPT lists loops that are gone or now show the hospital');
});

test('the patient widgets of the dashboard name the hospital of each row', () => {
  const text = readFileSync(join(PORTAL, DASHBOARD), 'utf8');
  const blocks = forBlocks(text);
  for (const iterable of DASHBOARD_PATIENT_LOOPS) {
    const block = blocks.find((b) => b.iterable === iterable);
    assert.ok(block, `${DASHBOARD}: no @for over ${iterable}`);
    assert.match(block.body, LABEL, `${DASHBOARD}::${iterable} shows no hospital (QA R107-04)`);
  }
});

/** The body of `export interface Name { … }` in a TypeScript source. */
function interfaceBody(source, name) {
  const start = source.indexOf(`export interface ${name} {`);
  assert.ok(start >= 0, `interface ${name} not found`);
  return source.slice(start, source.indexOf('\n}\n', start));
}

test('the portal row types carry the hospital the labels read', () => {
  const service = readFileSync(join(APP, 'services', 'patient-portal.service.ts'), 'utf8');
  const rows = {
    PortalEncounter: 'hospitalName',
    PortalInvoice: 'facility',
    PortalAppointment: 'location',
    LabResultSummary: 'hospitalName',
    MedicationSummary: 'hospitalName',
    PortalPrescription: 'hospitalName',
    ImmunizationSummary: 'hospitalName',
    PatientDocumentResponse: 'hospitalName',
    SurgicalHistorySummary: 'hospitalName',
    AfterVisitSummary: 'hospitalName',
  };
  for (const [type, field] of Object.entries(rows)) {
    assert.match(
      interfaceBody(service, type),
      new RegExp(`\\n\\s+${field}\\??:`),
      `${type} has no ${field} (QA R107-04)`,
    );
  }
  // The mappers that rebuild a row keep the hospital the API sent.
  assert.match(
    service,
    /hospitalName: l\.hospitalName \?\? null/,
    'mapLabResult drops the hospital',
  );
  assert.equal(
    (service.match(/hospitalName: im\.hospitalName \?\? null/g) ?? []).length,
    2,
    'an immunization mapper drops the hospital',
  );
});

test('the backend DTOs the portal lists read carry the record’s hospital', () => {
  for (const dto of [
    'lab/PatientLabResultResponseDTO.java',
    'medication/PatientMedicationResponseDTO.java',
    'medicalhistory/ImmunizationResponseDTO.java',
    'portal/PatientDocumentResponseDTO.java',
    'AppointmentResponseDTO.java',
    'EncounterResponseDTO.java',
  ]) {
    const source = readFileSync(join(CORE_DTO, dto), 'utf8');
    assert.match(source, /private String hospitalName;/, `${dto} has no hospitalName (QA R107-04)`);
  }
});
