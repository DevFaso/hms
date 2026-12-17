import { test } from 'node:test';
import assert from 'node:assert/strict';

import { personSearchFindings } from './person-search-scan.mjs';

test('QA D1020: the patient list shape is caught (raw name compare)', () => {
  const hits = personSearchFindings(
    'result.filter((p) => p.firstName.toLowerCase().includes(term) || p.lastName.toLowerCase().includes(term))',
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [
      ['raw-name', 'p.firstName'],
      ['raw-name', 'p.lastName'],
    ],
  );
});

test('the ?? fallback and ?. shapes are caught', () => {
  const hits = personSearchFindings(
    "(a.patientName ?? '').toLowerCase().includes(term) || s.signedByName?.toLowerCase().includes(q)",
  );
  assert.deepEqual(
    hits.map((h) => h.anchor),
    ['a.patientName', 's.signedByName'],
  );
});

test('QA D1019: a raw phone compare is caught', () => {
  const hits = personSearchFindings('(p.phoneNumberPrimary?.includes(term) ?? false)');
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [['raw-phone', 'p.phoneNumberPrimary']],
  );
});

test('the shared helpers and non-person fields pass', () => {
  assert.deepEqual(
    personSearchFindings('textMatches(a.patientName, term) || h.name.toLowerCase().includes(term)'),
    [],
  );
});

test('R102-01: a medicine, lot, supplier or lab-test name compared raw is caught', () => {
  const hits = personSearchFindings(
    "[i.medicationName, i.medicationCode].some((v) => v?.toLocaleLowerCase().includes(q)) || (o.labTestName ?? '').toLowerCase().includes(term) || lot.supplier?.toLocaleLowerCase().includes(q) || (line.lotNumber ?? '').toLocaleLowerCase().includes(q)",
  );
  assert.deepEqual(
    hits.filter((h) => h.rule === 'raw-medicine').map((h) => h.anchor),
    ['o.labTestName', 'lot.supplier', 'line.lotNumber', 'i.medicationName'],
  );
});

test('R102-01: textMatches on a medicine name passes', () => {
  assert.deepEqual(personSearchFindings('textMatches(i.medicationName, q)'), []);
});

test('R102-01: a medicine list compared through its loop variable is caught', () => {
  const hits = personSearchFindings(
    '[i.medicationName, i.medicationCode].some((v) => v?.toLocaleLowerCase().includes(query))',
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [['raw-medicine', 'i.medicationName']],
  );
  assert.deepEqual(
    personSearchFindings('[i.medicationName].some((v) => textMatches(v, query))'),
    [],
  );
});

test('R102-01: a test name and code list compared through its loop variable is caught', () => {
  const hits = personSearchFindings(
    '[d.testName, d.testCode].some((v) => v?.toLowerCase().includes(q))',
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [['raw-medicine', 'd.testName']],
  );
});

test('R103-01: a staff picker compared on s.name / s.jobTitle is caught', () => {
  const hits = personSearchFindings(
    "allStaff().filter((s) => s.name.toLowerCase().includes(q) || (s.jobTitle ?? '').toLowerCase().includes(q))",
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [
      ['raw-picker', 's.name'],
      ['raw-picker', 's.jobTitle'],
    ],
  );
  assert.deepEqual(
    personSearchFindings('textMatches(s.name, q) || textMatches(s.jobTitle, q)'),
    [],
  );
});

test('a parenthesised fallback chain with a person-name operand is caught', () => {
  const hits = personSearchFindings(
    [
      "(a.patientName ?? a.fullName ?? '').toLowerCase().includes(t)",
      '(x.staffName || x.name).toLowerCase().includes(t)',
      '(r.providerName ?? r.name)?.toLocaleLowerCase().includes(t)',
      "(r.code ?? r.doctorName ?? '').toLowerCase().includes(t)",
    ].join(' || '),
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [
      ['raw-name', 'a.patientName'],
      ['raw-name', 'x.staffName'],
      ['raw-name', 'r.providerName'],
      ['raw-name', 'r.doctorName'],
    ],
  );
});

test('a parenthesised chain with no person-name operand passes', () => {
  assert.deepEqual(
    personSearchFindings(
      "(h.name ?? h.code ?? '').toLowerCase().includes(t) || (x.notes || '').toLocaleLowerCase().includes(t)",
    ),
    [],
  );
});

test('a person name compared with toLocaleLowerCase is caught (panel.ts provider search)', () => {
  const hits = personSearchFindings(
    '(!term || row.providerName?.toLocaleLowerCase().includes(term))',
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [['raw-name', 'row.providerName']],
  );
});

test('a person name listed and compared through the loop variable is caught', () => {
  const hits = personSearchFindings(
    '[row.patientName, row.mrn].some((value) => value?.toLocaleLowerCase().includes(term))',
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [['raw-name', 'row.patientName']],
  );
  assert.deepEqual(
    personSearchFindings('[row.patientName, row.mrn].some((v) => textMatches(v, term))'),
    [],
  );
});

test('the picker and medicine rules read a parenthesised chain the same way', () => {
  const hits = personSearchFindings(
    "(s.jobTitle || s.name).toLowerCase().includes(q) || (i.code ?? i.medicationName ?? '').toLocaleLowerCase().includes(q)",
  );
  assert.deepEqual(
    hits.map((h) => [h.rule, h.anchor]),
    [
      ['raw-medicine', 'i.medicationName'],
      ['raw-picker', 's.jobTitle'],
    ],
  );
});
