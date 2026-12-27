#!/usr/bin/env node
import { checkFrenchJargon } from './check-french-jargon.mjs';
import { checkFrenchStatusAgreement } from './check-french-status-agreement.mjs';
import { checkFrenchSentenceCase } from './check-french-sentence-case.mjs';
import { checkDisplayDates } from './check-display-dates.mjs';
import { checkClinicalFormControls } from './check-clinical-form-controls.mjs';
import { checkBrowserStorage } from './check-browser-storage.mjs';
import { checkFrenchApostrophes } from './check-french-apostrophes.mjs';
import { checkFrenchGlossary } from './check-french-glossary.mjs';
import { checkServerActionFlags } from './check-server-action-flags.mjs';
import { checkTreatmentDuration } from './check-treatment-duration.mjs';
import { checkLoadErrorAbsence } from './check-load-error-absence.mjs';
import { checkLeaveCancelKind } from './check-leave-cancel-kind.mjs';
/**
 * The round-16 regression gates (and the round-17 person-search and translate-params gates, and
 * the round-18 required-refusal gate, the round-29 form-behaviour gate, the
 * round-30 list-caps gate) in one
 * process (`npm run guards`).
 *
 * Each gate can run on its own (`node scripts/check-a11y-dialogs.mjs`), but CI
 * runs them together: the templates (every `.html` plus every inline
 * `template:`, parsed with the TypeScript compiler) and the `.ts` sources are
 * read ONCE and handed to all six, and every gate is evaluated even when an
 * earlier one failed — so one push shows every class that regressed, not just
 * the first.
 *
 * Flags are passed through: `--report-only` prints and never fails,
 * `--write-baseline` rewrites every gate's pins (read the diff).
 *
 * The gates and what each catches: docs/qa/regression-guards.md.
 */
import { checkPresentation } from './check-presentation-regressions.mjs';
import { checkFormControls } from './check-form-controls.mjs';
import { evaluateGate } from './lib/baseline.mjs';
import { loadTemplates } from './lib/template-gate.mjs';
import { componentSources } from './lib/component-sources.mjs';
import { gate as dialogs } from './check-a11y-dialogs.mjs';
import { gate as names } from './check-a11y-names.mjs';
import { gate as picker } from './check-patient-picker.mjs';
import { gate as money } from './check-money-format.mjs';
import { gate as literals } from './check-ts-literals.mjs';
import { gate as fragments } from './check-uuid-fragments.mjs';
import { gate as personSearch } from './check-person-search.mjs';
import { gate as translateParams } from './check-translate-params.mjs';
import { gate as requiredRefusal } from './check-required-refusal.mjs';
import { gate as formBehaviour } from './check-form-behaviour.mjs';
import { gate as listCaps } from './check-list-caps.mjs';
import { gate as destructiveConfirm } from './check-destructive-confirm.mjs';
import { gate as eventCancel } from './check-event-cancel.mjs';
import { gate as changeDetection } from './check-change-detection.mjs';
import { gate as superAdminClinical } from './check-superadmin-clinical-gates.mjs';
import { gate as designTokens } from './check-design-tokens.mjs';

const argv = process.argv.slice(2);
// The `.ts` sources are read once and handed to the template loader, so a
// sibling `.ts` (an inline template's class, an .html's component) is never read twice.
const components = componentSources();
const ctx = { components, templates: loadTemplates(components) };

let failed = 0;
if (!checkFrenchApostrophes()) failed++;
if (!checkFrenchJargon()) failed++;
if (!checkFrenchStatusAgreement()) failed++;
if (!checkFrenchSentenceCase()) failed++;
if (!checkDisplayDates(ctx)) failed++;
if (!checkFrenchGlossary()) failed++;
if (!checkClinicalFormControls(ctx)) failed++;
if (!checkBrowserStorage(ctx)) failed++;
if (!checkServerActionFlags()) failed++;
if (!checkTreatmentDuration()) failed++;
if (!checkLoadErrorAbsence(ctx)) failed++;
if (!checkLeaveCancelKind()) failed++;
for (const gate of [
  dialogs,
  names,
  picker,
  money,
  literals,
  fragments,
  personSearch,
  translateParams,
  requiredRefusal,
  formBehaviour,
  listCaps,
  destructiveConfirm,
  eventCancel,
  changeDetection,
  superAdminClinical,
  designTokens,
]) {
  if (!evaluateGate(gate, argv, ctx)) failed++;
}
if (!checkPresentation(ctx)) failed++;
if (!checkFormControls(ctx)) failed++;
if (failed > 0) {
  console.error(`\n${failed} regression gate(s) failed — see docs/qa/regression-guards.md`);
  process.exit(1);
}
