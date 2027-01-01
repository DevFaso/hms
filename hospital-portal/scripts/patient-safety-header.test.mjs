import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import assert from 'node:assert/strict';

/**
 * QA r70 D3220 (owner priority): the blood group was recorded on the chart and shown on no screen where a
 * clinical decision is made. The class: a clinical screen that names a patient without the patient-safety
 * header. Every screen below works on ONE patient at a time (a consultation, a lab order, a dispensing, a
 * discharge, a vitals capture, a care note, a visit) and must carry <app-patient-safety-header>, which must
 * render the blood group, labelled, with « Non renseigné » when none is recorded.
 *
 * A new clinical screen joins CLINICAL_SCREENS; the front desk's screens never do (RCPT-CLIN: the blood group is
 * clinical, and the storyboard the header reads refuses the desk).
 */
const read = (rel) => readFileSync(fileURLToPath(new URL(rel, import.meta.url)), 'utf8');

const CLINICAL_SCREENS = {
  'consultation detail': '../src/app/consultations/consultations.html',
  'encounter detail (the doctor’s visit)': '../src/app/encounters/encounters.html',
  'lab order detail': '../src/app/lab/lab.html',
  'pharmacy dispensing': '../src/app/pharmacy/dispensing.html',
  'discharge summary (write and read)': '../src/app/discharge/discharge.html',
  'nurse station (vitals, care note)': '../src/app/nurse-station/nurse-station.html',
  // QA D3867: the prescription dialog shows the allergies and the dated weight before the order is created.
  'new prescription dialog': '../src/app/prescriptions/prescriptions.html',
  // QA D3220 (remainder, r77): the labour and delivery card and the post-partum watch, where a haemorrhage is seen.
  'labour and delivery card': '../src/app/maternity/labor-tab.html',
  'post-partum watch': '../src/app/maternity/postpartum-tab.html',
};

/** QA D3220: the screens whose header also offers the request for blood, beside the group. */
const BLOOD_REQUEST_SCREENS = [
  'labour and delivery card',
  'post-partum watch',
  'new prescription dialog',
];

const HEADER_TEMPLATE =
  '../src/app/shared/patient-safety-header/patient-safety-header.component.html';

for (const [name, path] of Object.entries(CLINICAL_SCREENS)) {
  test(`${name} carries the patient-safety header`, () => {
    const html = read(path);
    assert.match(
      html,
      /<app-patient-safety-header\b[^>]*\[patientId\]=/,
      `${path} has no safety header`,
    );
  });
}

/**
 * QA r126 A-02: the pharmacist's paediatric dose review showed the medicine and the dose only. The class: a dialog
 * in which a pharmacist or a verifier judges ONE order of one patient. Each names the patient and carries the
 * header, read through the order's strip for a role that does not read the chart.
 */
const ORDER_REVIEW_DIALOGS = {
  'paediatric dose review': ['rx-dose-review-modal', 'rx-dose-review-patient'],
  'pharmacist verification': ['rx-verify-modal', 'rx-verify-patient'],
};

for (const [name, [dialog, patientLine]] of Object.entries(ORDER_REVIEW_DIALOGS)) {
  test(`${name}: the dialog names the patient and shows the age and weight band`, () => {
    const html = read(CLINICAL_SCREENS['new prescription dialog']);
    const start = html.indexOf(`data-testid="${dialog}"`);
    assert.ok(start > 0, `${dialog} not found`);
    const end = html.indexOf('<div class="modal-actions">', start);
    const body = html.slice(start, end);
    assert.match(body, new RegExp(`data-testid="${patientLine}"[\\s\\S]*patientFullName`));
    assert.match(
      body,
      /<app-patient-safety-header\b[^>]*\[patientId\]=[^>]*\[dispensePrescriptionId\]="reviewReadsChart\(\) \? null : /,
      `${dialog} has no patient band`,
    );
  });
}

for (const name of BLOOD_REQUEST_SCREENS) {
  test(`${name}: the header offers the request for blood`, () => {
    const html = read(CLINICAL_SCREENS[name]);
    assert.match(
      html,
      // The post-partum watch offers it on the mother's section only (on the newborn's it would be made out to her).
      /<app-patient-safety-header\b[^>]*\[bloodRequest\]="(?:true|section\(\) === 'mother')"/,
      `${CLINICAL_SCREENS[name]} shows the blood group with no way to ask for blood`,
    );
  });
}

test('the request for blood opens the blood bank with the patient in the navigation state, not the URL', () => {
  const header = read(HEADER_TEMPLATE);
  assert.match(
    header,
    /@if \(bloodRequest\(\)\) \{\s*<app-blood-request-link \[patientId\]="patientId\(\)"/,
  );
  const link = read('../src/app/shared/blood-request-link/blood-request-link.component.ts');
  assert.match(link, /routerLink="\/transfusions"/);
  assert.match(link, /\[state\]="state\(\)"/);
  assert.doesNotMatch(link, /queryParams/);
  // Offered to the roles the endpoint admits, from the one map the backend mirrors.
  assert.match(link, /actionRoles\('transfusionRequestCreate'\)/);
  // The delivery's alerts (the haemorrhage one) carry the action too.
  assert.match(
    read(CLINICAL_SCREENS['labour and delivery card']),
    /record\.alerts\?\.length[\s\S]{0,200}<app-blood-request-link \[patientId\]="p\.id"/,
  );
  // And the blood bank opens its own request form for that patient.
  assert.match(read('../src/app/transfusion/transfusion.ts'), /takeBloodRequestPatient\(\)/);
});

/**
 * The control-flow blocks (`@if (…) {`, `@for`, `@else`, …) still open at `index` of an Angular template, outermost
 * first, each named by its opener. Interpolations, attribute values and comments are blanked first (same length,
 * so the index still points at the same place), since their braces are not blocks.
 */
function openBlocksAt(html, index) {
  const blank = (m) => m.replace(/[^\n]/g, ' ');
  const code = html
    .replace(/<!--[\s\S]*?-->/g, blank)
    .replace(/\{\{[\s\S]*?\}\}/g, blank)
    .replace(/"[^"]*"/g, blank);
  const stack = [];
  for (let i = 0; i < index; i++) {
    if (code[i] === '{') {
      const before = code.slice(0, i);
      const at = before.lastIndexOf('@');
      stack.push(at >= 0 ? before.slice(at).replace(/\s+/g, ' ').trim() : '?');
    } else if (code[i] === '}') {
      stack.pop();
    }
  }
  return stack;
}

/**
 * QA D3220 (remainder, r81/r82): the header sat inside the « in labour » branch only, so the delivered card (and the
 * card of a labour closed by a transfer) showed no blood group and no allergies. The class: a mother's maternity
 * record whose header lives inside one state of the record. Each record below carries ONE header directly under
 * its `@if (patient())` block, outside every state, and every state of the record sits in that same block.
 */
const MOTHER_RECORDS = {
  'labour and delivery card': {
    path: CLINICAL_SCREENS['labour and delivery card'],
    states: [
      "@if (startFormOpen() && capabilities.canWrite('clinicalWrite'))",
      '@if (activeEpisode(); as episode)',
      '@if (closedByTransfer(); as episode)',
      "@if (episode.status === 'DELIVERED' && delivery(); as record)",
      '@if (episodes().length > 1)',
    ],
  },
  'post-partum watch (mother and newborn sections)': {
    path: CLINICAL_SCREENS['post-partum watch'],
    states: ["@if (section() === 'mother')", "@if (section() === 'newborn')"],
  },
};

for (const [name, { path, states }] of Object.entries(MOTHER_RECORDS)) {
  test(`${name}: the safety header covers every state of the record (delivered, closed included)`, () => {
    const html = read(path);
    const headers = [...html.matchAll(/<app-patient-safety-header\b/g)];
    assert.equal(headers.length, 1, `${path}: one header for the whole record, not one per state`);
    assert.deepEqual(
      openBlocksAt(html, headers[0].index),
      ['@if (patient())'],
      `${path}: the header is inside a state branch, so another state renders without it`,
    );
    for (const opener of states) {
      const at = html.indexOf(opener);
      assert.ok(at > headers[0].index, `${path}: « ${opener} » is gone or above the header`);
      assert.equal(
        openBlocksAt(html, at)[0],
        '@if (patient())',
        `${path}: « ${opener} » is outside the record the header covers`,
      );
    }
  });
}

test('the newborn section names the mother on her header, so her group is never read as the baby’s', () => {
  assert.match(
    read(CLINICAL_SCREENS['post-partum watch']),
    /<app-patient-safety-header\b[^>]*\[showName\]="section\(\) === 'newborn'"/,
  );
});

test('the guard’s block reader sees a header nested in a state branch', () => {
  const nested = `@if (patient()) {\n  @if (delivered()) {\n    <app-patient-safety-header [patientId]="p.id" />\n  }\n}`;
  assert.deepEqual(openBlocksAt(nested, nested.indexOf('<app-patient-safety-header')), [
    '@if (patient())',
    '@if (delivered())',
  ]);
});

test('the discharge summary shows the header where it is written and where it is read', () => {
  const html = read(CLINICAL_SCREENS['discharge summary (write and read)']);
  assert.ok((html.match(/<app-patient-safety-header\b/g) ?? []).length >= 2);
});

test('the safety header renders the blood group, labelled, and says when none is recorded', () => {
  const html = read(HEADER_TEMPLATE);
  assert.match(html, /'PATIENT_SAFETY\.BLOOD_GROUP' \| translate/);
  assert.match(html, /p\.bloodType/);
  // QA D3901: through the shared component, which says « Non renseigné » when no group is recorded.
  assert.match(html, /<app-blood-group-status\b[^>]*\[status\]="p\.bloodGroup"/);
  assert.match(
    read('../src/app/shared/blood-group-status/blood-group-status.component.html'),
    /'PATIENT_SAFETY\.NOT_DOCUMENTED' \| translate/,
  );
  // The other safety items the brief names: allergies and weight.
  assert.match(html, /'PATIENT_SAFETY\.ALLERGIES' \| translate/);
  assert.match(html, /latestWeightKg/);
});

test('the chart banner and the printed visit summary name the blood group too', () => {
  assert.match(
    read('../src/app/patients/storyboard-banner/storyboard-banner.component.html'),
    /'PATIENT_SAFETY\.BLOOD_GROUP' \| translate/,
  );
  assert.match(
    read('../src/app/encounters/visit-summary-sections/visit-summary-sections.component.html'),
    /patientBloodType/,
  );
  assert.match(read('../src/app/nurse-station/nurse-station.html'), /p\.bloodType/);
});

test('the front desk screens never carry the clinical header', () => {
  for (const path of [
    '../src/app/reception/checkin-dialog/checkin-dialog.component.html',
    '../src/app/reception/flow-board/flow-board.component.html',
    '../src/app/patients/patient-form.html',
  ]) {
    const html = read(path);
    assert.doesNotMatch(html, /<app-patient-safety-header\b/, `${path} is a desk screen`);
  }
});
