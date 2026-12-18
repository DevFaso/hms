/**
 * QA D1245 / D1089 / D1124 (NOT_FIXED rounds 18–25): a required input that the
 * submit path never checks.
 *
 * The round-22 rule (`required-form-submit.test.mjs`) read only a `<form>`
 * holding a control that carries `required`. Round 25 found the sibling it
 * could not see: the prescription dialog is not a `<form>` (a `.modal` whose
 * "Créer" is a `(click)` button), and its "Nom du patient *" search input
 * carried no `required` — the star was the only sign — so `patientId: ''` was
 * sent and the server answered with a generic 400.
 *
 * Two rules, over every template:
 *
 * - `star-undeclared`: a control whose `<label>` shows the required star
 *   (`Nom du patient *`) declares it — `required`, `[required]`,
 *   `aria-required` / `[attr.aria-required]`, or `required` on
 *   `<app-patient-picker>` (which puts it on its input). The star is what the
 *   reader sees; the attribute is what the submit guard (and a screen reader)
 *   reads.
 * - `unchecked`: every declared-required control is checked by its submit
 *   scope — the closest enclosing `<form>`, dialog (`role="dialog"`,
 *   `<dialog>`, `appDialogA11y`, `appModalDialog`, a `modal` class) or
 *   `[data-submit-scope]` section; outside all of them only a handler that
 *   refuses field by field counts. Checked means a submit button of the scope
 *   carries `submitGuardRequired` (the guard reads every rendered required
 *   control at click time), or a guarded button lists the control's id in
 *   `submitGuardFields` (the guard refuses a listed required field that is
 *   blank, whatever its expression says), or the submit handler refuses field
 *   by field itself (`refuseFields`, `focusFirstInvalid`, `blankFields`).
 */
import { tags } from './html-tags.mjs';
import { closeIndexOf } from './dialog-scan.mjs';
import { memberBody } from './disabled-control-scan.mjs';

const FIELD = new Set(['input', 'select', 'textarea']);
/** Shared controls whose host tag says whether they are required (QA R101-06: the date-and-time pair too). */
const PICKERS = new Set(['app-patient-picker', 'app-date-time-field']);
const SELF_REFUSAL = /\brefuseFields\(|\bfocusFirstInvalid\(|\bblankFields\(/;

const NONE = new Set();

const unquote = (v) => (v ?? '').replace(/^["']|["']$/g, '').trim();

/** A bound expression with its spacing and quote style normalised, so two spellings compare equal. */
const normalExpr = (expr) => expr.replaceAll('"', "'").replaceAll(/\s+/g, '');

/**
 * A control's id: its literal id, or — QA D1305 (round 28) — the normalised
 * expression of a bound `[id]` that builds it (`'rx-clarification-text-' +
 * prescriptionId()`). The clarification box was listed in its guard by that
 * same expression; read as "no id", it escaped the listed-undeclared rule and
 * was refused blank with no `required` and no star.
 */
function staticId(tag) {
  if (tag.name === 'app-patient-picker') return unquote(tag.attrs.get('inputId'));
  const id = unquote(tag.attrs.get('id'));
  if (id) return id;
  // The attribute's own quotes are already gone: `'x'` here is a string literal.
  const raw = (tag.attrs.get('[id]') ?? tag.attrs.get('[attr.id]') ?? '').trim();
  const bound = /^'([^']+)'$/.exec(raw);
  if (bound) return bound[1];
  return raw ? `{${normalExpr(raw)}}` : '';
}

/** Whether a control (or a picker) declares itself required. */
export function declaresRequired(tag, subForms = NONE) {
  // A field-group component (`<app-provider-evidence-form>`) holds required
  // fields of its own: wherever it is used, its host's submit must read them.
  if (subForms.has(tag.name)) return true;
  const a = tag.attrs;
  if (PICKERS.has(tag.name)) return a.has('required') || a.has('[required]');
  // HTML fieldsets have no native required attribute, and aria-required is not
  // allowed on their group role. An explicitly required group names its visible
  // constraint through aria-describedby; the submit handler still refuses it.
  if (tag.name === 'fieldset' && a.has('data-required-group') && a.get('aria-describedby'))
    return true;
  return (
    a.has('required') ||
    a.has('[required]') ||
    a.has('aria-required') ||
    a.has('[attr.aria-required]')
  );
}

function isControl(tag, subForms = NONE) {
  if (PICKERS.has(tag.name) || subForms.has(tag.name)) return true;
  if (!FIELD.has(tag.name)) return false;
  return unquote(tag.attrs.get('type')) !== 'hidden';
}

/**
 * The element the submit guard reads its fields in: the closest `<form>`,
 * `role="dialog"` / `"alertdialog"`, `<dialog>`, `.modal` or `[data-submit-scope]` — the same list as
 * `root()` in shared/forms/submit-guard.directive.ts, so what the scan calls
 * checked is what the guard reads at click time.
 */
function isScope(tag) {
  if (tag.name === 'form' || tag.name === 'dialog' || tag.attrs.has('data-submit-scope'))
    return true;
  // `appDialogA11y` and `appModalDialog` put `role="dialog"` on their host.
  if (tag.attrs.has('appDialogA11y') || tag.attrs.has('appModalDialog')) return true;
  const role = unquote(tag.attrs.get('role'));
  if (role === 'dialog' || role === 'alertdialog') return true;
  return /(?:^|\s)modal(?:\s|$)/.test(unquote(tag.attrs.get('class')));
}

/** The index of each token's parent element (-1 at the top). */
export function parents(tokens) {
  const parent = new Array(tokens.length).fill(-1);
  const stack = [];
  tokens.forEach((t, i) => {
    if (t.type === 'close') {
      const at = stack.map((k) => tokens[k].name).lastIndexOf(t.name);
      if (at >= 0) stack.length = at;
      return;
    }
    parent[i] = stack.length > 0 ? stack[stack.length - 1] : -1;
    if (t.type === 'open' && !t.selfClosing && closeIndexOf(tokens, i) !== i) stack.push(i);
  });
  return parent;
}

export function scopeOf(tokens, parent, index) {
  for (let k = parent[index]; k >= 0; k = parent[k]) {
    if (isScope(tokens[k])) return k;
  }
  return -1;
}

/** The text of a label without its tags and interpolations. */
function labelText(html, tokens, i) {
  const close = closeIndexOf(tokens, i);
  if (close === i) return '';
  return html
    .slice(tokens[i].end, tokens[close].start)
    .replace(/<[^>]*>/g, ' ')
    .replace(/\{\{[\s\S]*?\}\}/g, ' ');
}

function starredControls(html, tokens, byId) {
  const out = [];
  tokens.forEach((t, i) => {
    if (t.type !== 'open' || t.name !== 'label') return;
    if (!labelText(html, tokens, i).includes('*')) return;
    const forId = unquote(t.attrs.get('for'));
    if (forId && byId.has(forId)) {
      out.push(byId.get(forId));
      return;
    }
    const close = closeIndexOf(tokens, i);
    for (let k = i + 1; k < close; k++) {
      if (tokens[k].type === 'open' && isControl(tokens[k])) {
        out.push(k);
        return;
      }
    }
  });
  return out;
}

export function handlerName(binding) {
  return /^\s*(?:this\.)?([A-Za-z_$][\w$]*)\s*\(/.exec(binding ?? '')?.[1] ?? null;
}

/** The entries of an array literal, split at its top-level commas. */
function arrayEntries(raw) {
  const body = raw.trim().replace(/^\[/, '').replace(/\]$/, '');
  const out = [];
  let depth = 0;
  let quote = '';
  let from = 0;
  for (let i = 0; i < body.length; i++) {
    const ch = body[i];
    if (quote) {
      if (ch === quote) quote = '';
    } else if (ch === "'" || ch === '"') quote = ch;
    else if ('([{'.includes(ch)) depth++;
    else if (')]}'.includes(ch)) depth--;
    else if (ch === ',' && depth === 0) {
      out.push(body.slice(from, i));
      from = i + 1;
    }
  }
  out.push(body.slice(from));
  return out.map((e) => e.trim()).filter(Boolean);
}

/** The ids a guarded button lists: each literal, or a built id as its normalised expression. */
function listedFields(button) {
  const raw = (button.attrs.get('[submitGuardFields]') ?? '').trim();
  const ids = new Set();
  // `cond ? ['a'] : []` and other shapes: every literal they hold.
  const entries = raw.trim().startsWith('[') ? arrayEntries(raw) : [raw];
  for (const entry of entries) {
    if (/^'[^']*'\s*\+/.test(entry)) ids.add(`{${normalExpr(entry)}}`);
    else for (const m of entry.matchAll(/'([^']+)'/g)) ids.add(m[1]);
  }
  return ids;
}

function isSubmitButton(tag, inForm) {
  if (tag.name === 'input') return /^(?:submit|button)$/.test(unquote(tag.attrs.get('type')));
  if (tag.name !== 'button') return false;
  return !inForm || unquote(tag.attrs.get('type') || 'submit') === 'submit';
}

function checks(tokens, scope, componentTs) {
  // Outside any form or dialog the guard has no element to read the fields
  // in (it would fall back to the button's grandparent): only a handler
  // that refuses field by field counts there.
  const from = scope < 0 ? 0 : scope;
  const to = scope < 0 ? tokens.length : closeIndexOf(tokens, scope);
  const inForm = scope >= 0 && tokens[scope].name === 'form';
  const buttons = tokens
    .slice(from, to)
    .filter((t) => t.type === 'open' && isSubmitButton(t, inForm));
  const all = scope >= 0 && buttons.some((b) => b.attrs.has('submitGuardRequired'));
  const listed = new Set();
  for (const b of buttons) {
    if (scope >= 0 && (b.attrs.has('[appSubmitGuard]') || b.attrs.has('appSubmitGuard')))
      for (const id of listedFields(b)) listed.add(id);
  }
  const handlers = [
    inForm ? tokens[scope].attrs.get('(ngSubmit)') : null,
    inForm ? tokens[scope].attrs.get('(submit)') : null,
    ...buttons.map((b) => b.attrs.get('(click)')),
  ]
    .map(handlerName)
    .filter(Boolean);
  const selfRefusal = handlers.some((h) => SELF_REFUSAL.test(memberBody(componentTs, h)));
  return { all, listed, selfRefusal };
}

/**
 * The required controls of a template that no submit path checks.
 *
 * @returns {{ line: number, rule: 'star-undeclared' | 'unchecked', id: string }[]}
 */
export function requiredFieldFindings(html, componentTs = '', subForms = NONE) {
  const tokens = tags(html);
  const byId = new Map();
  tokens.forEach((t, i) => {
    if (t.type === 'open' && isControl(t, subForms)) {
      const id = staticId(t);
      if (id) byId.set(id, i);
    }
  });
  const out = [];
  const required = new Set();
  for (const k of starredControls(html, tokens, byId)) {
    if (declaresRequired(tokens[k])) required.add(k);
    else out.push({ line: tokens[k].line, rule: 'star-undeclared', id: staticId(tokens[k]) });
  }
  tokens.forEach((t, i) => {
    if (t.type === 'open' && isControl(t, subForms) && declaresRequired(t, subForms))
      required.add(i);
  });
  const parent = parents(tokens);
  const cache = new Map();
  for (const k of [...required].sort((a, b) => a - b)) {
    const scope = scopeOf(tokens, parent, k);
    if (!cache.has(scope)) cache.set(scope, checks(tokens, scope, componentTs));
    const c = cache.get(scope);
    const id = staticId(tokens[k]);
    if (c.all || c.selfRefusal || (id && c.listed.has(id))) continue;
    out.push({ line: tokens[k].line, rule: 'unchecked', id });
  }
  return out.sort((a, b) => a.line - b.line);
}

/**
 * Whether a template is a field group another form embeds: it declares
 * required fields, has no button of its own and no form or dialog around
 * them. Its fields are checked by the submit of every template that uses it.
 */
export function isFieldGroup(html) {
  const tokens = tags(html).filter((t) => t.type === 'open');
  if (tokens.some((t) => t.name === 'button' || isScope(t))) return false;
  return tokens.some((t) => isControl(t) && declaresRequired(t));
}

function isGuarded(tag) {
  return tag.attrs.has('[appSubmitGuard]') || tag.attrs.has('appSubmitGuard');
}

/**
 * QA D1256 / D1257 (D1089 / D1124 / D1245 NOT_FIXED in round 26): a guarded
 * submit that reads only part of its form. The guard names the fields it
 * reads — its `submitGuardFields`, plus every rendered required control when
 * it carries `submitGuardRequired`. A guarded button without
 * `submitGuardRequired` whose scope holds a required control it does not list
 * names only part of the blanks: Nouvelle consultation listed staff, date and
 * department, and its blank patient (tested by the expression) went unnamed.
 *
 * Rule: such a button lists every required control of its own scope, or
 * carries `submitGuardRequired`, or another submit of the same scope carries
 * it (then this one is a secondary action: an OTP check inside the
 * registration form). A secondary action with fields of its own sits in its
 * own `data-submit-scope`.
 *
 * @returns {{ line: number, missing: string[] }[]}
 */
export function partialGuardFindings(html, subForms = NONE) {
  const tokens = tags(html);
  const parent = parents(tokens);
  const out = [];
  const wholeForm = new Map();
  tokens.forEach((b, i) => {
    if (b.type !== 'open' || !isGuarded(b) || b.attrs.has('submitGuardRequired')) return;
    const scope = scopeOf(tokens, parent, i);
    if (scope < 0) return;
    const to = closeIndexOf(tokens, scope);
    if (!wholeForm.has(scope)) {
      wholeForm.set(
        scope,
        tokens
          .slice(scope + 1, to)
          .some(
            (t, k) =>
              t.type === 'open' &&
              t.attrs.has('submitGuardRequired') &&
              scopeOf(tokens, parent, scope + 1 + k) === scope,
          ),
      );
    }
    if (wholeForm.get(scope)) return;
    const listed = listedFields(b);
    const missing = [];
    for (let k = scope + 1; k < to; k++) {
      const t = tokens[k];
      if (t.type !== 'open' || !isControl(t, subForms) || !declaresRequired(t, subForms)) continue;
      if (scopeOf(tokens, parent, k) !== scope) continue;
      const id = staticId(t);
      if (!id || !listed.has(id)) missing.push(id || '(no id)');
    }
    if (missing.length > 0) out.push({ line: b.line, missing });
  });
  return out;
}

/** The words a label reads: its text with each `'KEY' | translate` replaced by the key's value. */
function readLabel(raw, translate) {
  return raw.replace(/<[^>]*>/g, ' ').replace(/\{\{([\s\S]*?)\}\}/g, (_, expr) =>
    // A key reads as its value; any other literal (`cond ? ' *' : ''`) as itself.
    [...expr.matchAll(/'([^']*)'/g)]
      .map((m) =>
        /^[A-Z][A-Z0-9_]*(?:\.[A-Z0-9_]+)+$/.test(m[1]) ? (translate(m[1]) ?? '') : m[1],
      )
      .join(' '),
  );
}

/**
 * QA D1272 (round 26): a required control whose label shows no star. "Code du
 * test" and "Nom du test" carried `required` — the save refused them by name —
 * but the reader saw nothing marking them before pressing it. The converse of
 * `star-undeclared`: every control that declares itself required and has a
 * visible label (`<label for>` or a wrapping `<label>`) shows the star in that
 * label, written in the template or in the label's translation.
 *
 * Round 28 (QA D1304, D1272 NOT_FIXED): the marker must be VISIBLE. A control
 * whose label is `sr-only`, or that is named only by `aria-label` (it had "no
 * label to carry" the star and was skipped), shows the reader nothing, so it
 * is a finding too: give it a visible, starred label. Only a shared
 * component's own control whose id the host binds (`[id]="inputId"`) is
 * left to the host's label.
 *
 * @param translate key → the label's words in one language (null if unknown)
 * @returns {{ line: number, id: string }[]}
 */
/**
 * A shared component's own control whose id the host passes in (`[id]="inputId"`
 * in the patient picker): the host's `<label for>` names it and carries the
 * star, so the component template itself has no label to read.
 */
function namedByHost(tag) {
  const bound = (tag.attrs.get('[id]') ?? tag.attrs.get('[attr.id]') ?? '').trim();
  return /^[A-Za-z_$][\w$]*(?:\(\))?$/.test(bound);
}

export function unstarredRequiredFindings(html, translate, subForms = NONE) {
  const tokens = tags(html);
  const labelFor = new Map();
  const wrapped = new Map();
  tokens.forEach((t, i) => {
    if (t.type !== 'open' || t.name !== 'label') return;
    const close = closeIndexOf(tokens, i);
    if (close === i) return;
    // QA D1304 (D1272 NOT_FIXED in round 28): a visually hidden label shows
    // the reader nothing, so a star in it counts for nothing either. The MAR
    // reason box ("Motif", sr-only) was required and refused blank by name
    // with no visible marker: round 26 exempted sr-only labels outright.
    const hidden = /\bsr-only\b/.test(unquote(t.attrs.get('class')));
    const text = hidden ? '' : readLabel(html.slice(t.end, tokens[close].start), translate);
    const boundFor = (t.attrs.get('[for]') ?? t.attrs.get('[attr.for]') ?? '').trim();
    const forId = unquote(t.attrs.get('for')) || (boundFor ? `{${normalExpr(boundFor)}}` : '');
    if (forId) labelFor.set(forId, text);
    for (let k = i + 1; k < close; k++) if (tokens[k].type === 'open') wrapped.set(k, text);
  });
  const out = [];
  tokens.forEach((t, i) => {
    if (t.type !== 'open' || !isControl(t, subForms) || subForms.has(t.name)) return;
    if (!declaresRequired(t)) return;
    const id = staticId(t);
    const text = (id ? labelFor.get(id) : undefined) ?? wrapped.get(i);
    if (text === undefined && namedByHost(t)) return;
    if (text?.includes('*')) return;
    out.push({ line: t.line, id });
  });
  return out;
}

/**
 * QA D1272 (round 26), the other half: a field a guard refuses blank but that
 * does not declare itself required. The handoff's "Patient" and "Sens" are
 * listed in the guard of "Enregistrer la transmission" — the guard names them
 * when blank — yet carry neither `required` nor a star, so the reader learns
 * they are required only from the refusal (and a screen reader never).
 *
 * @returns {{ line: number, id: string }[]}
 */
export function listedUndeclaredFindings(html) {
  const tokens = tags(html);
  const byId = new Map();
  for (const t of tokens) {
    if (t.type === 'open' && isControl(t)) {
      const id = staticId(t);
      if (id) byId.set(id, t);
    }
  }
  const out = [];
  const seen = new Set();
  for (const b of tokens) {
    if (b.type !== 'open' || !isGuarded(b)) continue;
    for (const id of listedFields(b)) {
      const control = byId.get(id);
      if (!control || declaresRequired(control) || seen.has(id)) continue;
      seen.add(id);
      out.push({ line: control.line, id });
    }
  }
  return out.sort((a, b) => a.line - b.line);
}
