import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

/**
 * QA D6204 (r94), scorecard M6: the pharmacy receipt printed without the « Document de gestion »
 * notice that the invoice, the hospital receipt and the bordereau carry. Every money document the
 * portal shows or prints carries <app-fiscal-notice> (the server's PDFs are held to the same rule
 * by FiscalNoticeCoverageTest in hospital-core).
 *
 * Two checks:
 *  - the money documents known today each still carry the notice;
 *  - any component that prints from the browser (window.print / printOnly) and shows an amount
 *    (`| cfa`) is a money document: it carries the notice, or it is listed below as not one,
 *    with the reason. A new printable receipt therefore cannot ship without the notice.
 */
const APP = fileURLToPath(new URL('../src/app/', import.meta.url));

/** The money documents of the portal: an invoice, a receipt, a bordereau. */
const MONEY_DOCUMENTS = [
  'billing/billing.html', // the invoice panel
  'billing/insurer-claims/claim-batch-detail.component.html', // the bordereau
  'patient-portal/my-billing/my-billing.component.html', // the patient's invoices
  'pharmacy/pharmacy-checkout.html', // the pharmacy receipt (D6204)
  'pharmacy/counter-sale.html', // the counter-sale receipt
];

/** Printable screens that show amounts but are not a document handed to a patient or a payer. */
const NOT_MONEY_DOCUMENTS = {
  // The cashier's own end-of-day count; the server's cash report PDF is exempt for the same reason.
  'billing/cash-closing/cash-closing.component.ts': 'till count sheet',
};

const NOTICE = '<app-fiscal-notice';

function walk(dir, out = []) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const file = join(dir, entry.name);
    if (entry.isDirectory()) walk(file, out);
    else if (entry.name.endsWith('.ts') && !entry.name.endsWith('.spec.ts')) out.push(file);
  }
  return out;
}

const rel = (file) => relative(APP, file).replaceAll('\\', '/');

/** The component's markup: its .html beside it, else the .ts itself (an inline template). */
function templateOf(tsFile, source) {
  const url = /templateUrl:\s*'\.\/([^']+)'/.exec(source);
  if (url) {
    const html = join(tsFile, '..', url[1]);
    return existsSync(html) ? { file: html, text: readFileSync(html, 'utf8') } : null;
  }
  return { file: tsFile, text: source };
}

test('every known money document carries the fiscal notice', () => {
  const missing = MONEY_DOCUMENTS.filter(
    (file) => !readFileSync(join(APP, file), 'utf8').includes(NOTICE),
  );
  assert.deepEqual(missing, [], 'add <app-fiscal-notice [attachment]="…taxAttachment" />');
});

test('every printable screen that shows an amount carries the notice or says why not', () => {
  const failures = [];
  for (const file of walk(APP)) {
    const source = readFileSync(file, 'utf8');
    if (!/\bwindow\.print\(|\bprintOnly\(/.test(source)) continue;
    const template = templateOf(file, source);
    if (!template || !template.text.includes('| cfa')) continue;
    if (template.text.includes(NOTICE)) continue;
    if (NOT_MONEY_DOCUMENTS[rel(file)]) continue;
    failures.push(rel(template.file));
  }
  assert.deepEqual(
    failures,
    [],
    'a printed money document carries <app-fiscal-notice>; list it in NOT_MONEY_DOCUMENTS only if it is not one',
  );
});
