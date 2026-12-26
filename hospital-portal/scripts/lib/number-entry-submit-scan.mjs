/**
 * A number field whose text the browser cannot read (`validity.badInput`:
 * "37,5" in a Firefox or Safari field, "1e" in Chrome) reports an empty
 * value, exactly like a field left empty. A save that reads `value` (or the
 * model an `(input)` handler filled from it) then sends the reading as
 * missing, without a word: the nurse-station vitals Save dropped an
 * unreadable temperature beside a valid heart rate (shared/forms/number-entry.ts).
 *
 * Rule, over every template: every action that SENDS a number field is
 * refused while the field holds unreadable text. An action sends the field
 * when it is a write action (below) of the smallest element around the field
 * that holds one: the row of an inline line editor sends its own quantity,
 * the dialog sends its fields. It is checked when
 *
 * - it carries `appSubmitGuard` and sits in the same form, dialog or
 *   `[data-submit-scope]` as the field (the guard refuses every unreadable
 *   number field of its root, even when its reason is falsy:
 *   shared/forms/submit-guard.directive.ts), or
 * - its handler (or a method the handler calls) refuses unreadable numbers
 *   itself (`withUnreadableNumbers`, `unreadableNumberRefusals`,
 *   `refuseUnreadableNumbers` — the check `injectUnreadableNumberCheck`
 *   gives a component is called by that name —, `invalidNumberInputs`,
 *   `holdsUnreadableNumber` in shared/forms/number-entry.ts). A handler
 *   that refuses field by field with its own reasons may not carry a guard
 *   (QA D1342, round29-front-office.test.mjs), and a guarded save must be
 *   driven empty by a spec (the form-behaviour gate): most saves refuse in
 *   the handler.
 *
 * A write action is a submit of a form (its `(ngSubmit)`), or a button whose
 * handler (or a method it calls) subscribes, awaits a request, or emits a
 * value to its host. A field outside every form, dialog and scope is read by
 * no guard (the guard's root is its form, dialog or scope): it sits in a
 * `data-submit-scope` with the action that sends it, or the action refuses
 * by itself.
 */
import { tags } from './html-tags.mjs';
import { closeIndexOf } from './dialog-scan.mjs';
import { memberBody } from './disabled-control-scan.mjs';
import { handlerName, parents, scopeOf } from './required-field-scan.mjs';

const unquote = (v) => (v ?? '').replace(/^["']|["']$/g, '').trim();

/** A handler that refuses an unreadable number field by itself. */
export const SELF_CHECK =
  /\b(?:refuseUnreadableNumbers|invalidNumberInputs|holdsUnreadableNumber|unreadableNumberRefusals|withUnreadableNumbers)\(/;

/** The end (exclusive) of the bracketed text opening at `open` ('(' or '{'), or -1. */
function closing(text, open) {
  const pair = { '(': ')', '{': '}' }[text[open]];
  let depth = 0;
  let quote = '';
  for (let i = open; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      if (ch === '\\') i++;
      else if (ch === quote) quote = '';
    } else if (ch === "'" || ch === '"' || ch === '`') quote = ch;
    else if (ch === text[open]) depth++;
    else if (ch === pair && --depth === 0) return i + 1;
  }
  return -1;
}

/** The conditions of the `if` statements of `body` whose branch returns: `if (cond) return;` or `{ … return … }`. */
function returningConditions(body) {
  const out = [];
  for (const m of body.matchAll(/\bif\s*\(/g)) {
    const open = m.index + m[0].length - 1;
    const end = closing(body, open);
    if (end < 0) continue;
    const rest = body.slice(end).trimStart();
    const start = body.indexOf('{', end);
    const stop = rest.startsWith('{') ? closing(body, start) : -1;
    const branch = rest.startsWith('{')
      ? body.slice(start, Math.max(stop, start))
      : rest.split(';')[0];
    if (/\breturn\b/.test(branch)) out.push(body.slice(open + 1, end - 1));
  }
  return out;
}

/**
 * Whether a handler body refuses an unreadable number: the check's result
 * decides a branch that returns — `if (this.refuseUnreadableNumbers()) return;`,
 * or the refusals it built (`const refusals = withUnreadableNumbers(…)`,
 * directly or through a method that returns them) tested by an `if` that
 * returns. Calling the check and sending regardless is no refusal (PR #1714
 * review: a fixture that ignored the result passed).
 */
/**
 * Whether `cond` tests `ref` (the check's call, or the refusals it built) for a
 * refusal: `ref`, `ref.length`, `ref.length > 0`. A negated test returns when
 * nothing is refused and goes on to send exactly the unreadable input
 * (`if (!this.refuseUnreadableNumbers()) return;`, `if (!refusals.length)`,
 * `refusals.length === 0`), so it is no refusal (PR #1728 review).
 */
function testsForRefusal(cond, ref) {
  const re = new RegExp(ref.source, 'g');
  for (const m of cond.matchAll(re)) {
    const before = cond
      .slice(0, m.index)
      .replace(/(?:[\w$]+\s*\??\.\s*)*$/, '')
      .trimEnd();
    if (/(?:^|[^!])!$/.test(before) && !/!!$/.test(before)) continue;
    let after = cond.slice(m.index + m[0].length);
    if (m[0].endsWith('(')) {
      const end = closing(cond, m.index + m[0].length - 1);
      after = end < 0 ? '' : cond.slice(end);
    }
    if (
      /^\s*(?:\.length)?\s*(?:===?\s*(?:0|false|null|undefined)\b|<\s*1\b|<=\s*0\b)/.test(after)
    ) {
      continue;
    }
    return true;
  }
  return false;
}

function blocksOnCheck(componentTs, body) {
  const conditions = returningConditions(body);
  if (conditions.some((c) => testsForRefusal(c, SELF_CHECK))) return true;
  // A helper counts only if every value it returns holds the refusal itself: `return withUnreadableNumbers(…)`,
  // never `return withUnreadableNumbers(…).length === 0` or `return !this.refuseUnreadableNumbers()` (PR #1728
  // review: a helper answering "valid" passed through a variable).
  const returnsCheck = (name) => {
    const returns = [...memberBody(componentTs, name).matchAll(/\breturn\s+([^;]*)/g)].map(
      (r) => r[1],
    );
    return (
      returns.length > 0 &&
      returns.every((expr) => SELF_CHECK.test(expr) && testsForRefusal(expr, SELF_CHECK))
    );
  };
  for (const m of body.matchAll(/\b(?:const|let)\s+([A-Za-z_$][\w$]*)\s*=\s*([^;]*)/g)) {
    const [, name, value] = m;
    const callee = /^\s*this\.([A-Za-z_$][\w$]*)\s*\(/.exec(value)?.[1];
    // The initializer must hold the refusal itself, not its negation: `const valid = !this.refuseUnreadableNumbers()`
    // tested by `if (valid) return;` returns on a refusal-free form and sends the unreadable one (PR #1728 review).
    const holdsRefusal = SELF_CHECK.test(value)
      ? testsForRefusal(value, SELF_CHECK)
      : Boolean(
          callee &&
          returnsCheck(callee) &&
          // The helper holds the refusal; the initializer must keep it, not compare it away
          // (`this.refusals().length === 0`, `!this.refusals()`; PR #1728 review).
          testsForRefusal(value, new RegExp(`\\bthis\\.${callee}\\s*\\(`)),
        );
    if (!holdsRefusal) continue;
    if (conditions.some((c) => testsForRefusal(c, new RegExp(`\\b${name}\\b`)))) return true;
  }
  return false;
}

/** A handler body that sends something: a request, or a value to its host. */
const SENDS = /\.subscribe\(|\bfirstValueFrom\(|\blastValueFrom\(|\.emit\(\s*[^)\s]/;

/**
 * Handlers that never send the field beside them, whatever they write: a
 * reset to the default, a toggle, a print, a removal, a reload.
 */
const NOT_SENDING =
  /^(?:reset|toggle|print|clear|edit|open|remove|delete|cancel|refresh|reload|load|download|export|dismiss|undo|discard)/;

/** The bodies a handler runs: its own, and those of the component methods it calls. */
/** The source with `async` dropped from member headers: memberBody reads `name(…) {`. */
function withoutAsync(componentTs) {
  return componentTs.replace(
    /^( {2}(?:(?:public|private|protected|override)\s+)*)async\s+/gm,
    '$1',
  );
}

function bodies(componentTs, name) {
  const ts = withoutAsync(componentTs);
  const own = memberBody(ts, name);
  const out = [own];
  for (const m of own.matchAll(/\bthis\.([A-Za-z_$][\w$]*)\s*\(/g)) {
    if (m[1] !== name) out.push(memberBody(ts, m[1]));
  }
  return out;
}

function guarded(tag) {
  return tag.attrs.has('[appSubmitGuard]') || tag.attrs.has('appSubmitGuard');
}

function isNumberInput(tag) {
  return tag.type === 'open' && tag.name === 'input' && unquote(tag.attrs.get('type')) === 'number';
}

/** The innermost `<form>` around token `i` (-1 when none). */
function formOf(tokens, parent, i) {
  for (let k = parent[i]; k >= 0; k = parent[k]) if (tokens[k].name === 'form') return k;
  return -1;
}

/** Whether `inner` is token `outer` itself or lies inside it. */
function within(tokens, outer, inner) {
  return inner >= outer && inner <= closeIndexOf(tokens, outer);
}

/**
 * The write actions of a template: `{ index, handlers, host, secondary }` for
 * each button (or submit input) that sends something, and each shared
 * component (`<app-confirm-dialog (confirmed)="…">`) whose output handler
 * does — its own button sends the fields projected into it.
 */
function writeActions(tokens, parent, componentTs) {
  const out = [];
  const sends = (handlers) =>
    handlers.some((h) => !NOT_SENDING.test(h) && bodies(componentTs, h).some((b) => SENDS.test(b)));
  tokens.forEach((t, i) => {
    if (t.type !== 'open') return;
    if (t.name.includes('-')) {
      const handlers = [...t.attrs.entries()]
        .filter(([name]) => /^\([\w.]+\)$/.test(name))
        .map(([, value]) => handlerName(unquote(value)))
        .filter(Boolean);
      if (sends(handlers)) out.push({ index: i, handlers, host: t.name, secondary: false });
      return;
    }
    const isButton = t.name === 'button';
    const isSubmitInput = t.name === 'input' && unquote(t.attrs.get('type')) === 'submit';
    if (!isButton && !isSubmitInput) return;
    const form = formOf(tokens, parent, i);
    const type = unquote(t.attrs.get('type')) || (isButton ? 'submit' : '');
    const click = handlerName(unquote(t.attrs.get('(click)')));
    const submits = form >= 0 && type === 'submit';
    const ngSubmit = submits
      ? handlerName(
          unquote(tokens[form].attrs.get('(ngSubmit)') ?? tokens[form].attrs.get('(submit)')),
        )
      : null;
    const handlers = [click, ngSubmit].filter(Boolean);
    if (!submits && !sends(handlers)) return;
    // A non-submit button of a form that has a submit of its own (and no
    // `data-submit-scope` of its own inside the form): its guard reads only
    // the fields it lists (submit-guard.directive.ts isSecondaryAction).
    const secondary =
      !submits &&
      form >= 0 &&
      scopeOf(tokens, parent, i) === form &&
      tokens
        .slice(form, closeIndexOf(tokens, form))
        .some(
          (b) =>
            b.type === 'open' &&
            b.name === 'button' &&
            (unquote(b.attrs.get('type')) || 'submit') === 'submit',
        );
    out.push({ index: i, handlers, host: null, secondary });
  });
  return out;
}

/** The smallest element around token `i` (itself included when `self`) holding one of `targets`. */
function smallestAround(tokens, parent, i, targets, self) {
  for (let k = self ? i : parent[i]; k >= 0; k = parent[k]) {
    const hit = targets.filter((x) => x !== i && within(tokens, k, x));
    if (hit.length > 0) return hit;
  }
  return targets.filter((x) => x !== i);
}

/** The literal ids a guarded button lists in `[submitGuardFields]`. */
function listedIds(tag) {
  return new Set(
    [...(tag.attrs.get('[submitGuardFields]') ?? '').matchAll(/'([^']+)'/g)].map((m) => m[1]),
  );
}

/**
 * The number fields of a template that an action sends without refusing
 * unreadable text.
 *
 * A field and an action go together when the action is in the smallest
 * element around the field that holds an action, and the field is in the
 * smallest element around the action that holds a number field: the Save of
 * a lot row sends that row's quantity, not the item's own quantity higher up
 * in the same form.
 *
 * @param {string} html the template
 * @param {string} [componentTs] the component's source (handlers are read there)
 * @param {Set<string>} [guardedHosts] shared components (by selector) whose
 *   confirm button carries the submit guard over the fields projected into them
 * @returns {{ line: number, id: string, actionLine: number }[]}
 */
export function uncheckedNumberFindings(html, componentTs = '', guardedHosts = new Set()) {
  const tokens = tags(html);
  const parent = parents(tokens);
  const writes = writeActions(tokens, parent, componentTs);
  if (writes.length === 0) return [];
  const byIndex = new Map(writes.map((w) => [w.index, w]));
  const numbers = [];
  tokens.forEach((t, i) => {
    if (isNumberInput(t)) numbers.push(i);
  });
  const out = [];
  for (const i of numbers) {
    const t = tokens[i];
    const id = unquote(t.attrs.get('id'));
    const scope = scopeOf(tokens, parent, i);
    for (const a of smallestAround(tokens, parent, i, [...byIndex.keys()], false)) {
      const w = byIndex.get(a);
      // A shared component's projected fields are sent by its own button.
      if (w.host && !within(tokens, a, i)) {
        // A component beside the field (a picker): not the field's action.
        continue;
      }
      if (!smallestAround(tokens, parent, a, numbers, !!w.host).includes(i)) continue;
      const action = tokens[a];
      if (w.host && guardedHosts.has(w.host)) continue;
      const reads =
        guarded(action) &&
        scope >= 0 &&
        scopeOf(tokens, parent, a) === scope &&
        (!w.secondary || action.attrs.has('submitGuardRequired') || listedIds(action).has(id));
      if (reads) continue;
      const ts = withoutAsync(componentTs);
      if (w.handlers.some((h) => bodies(componentTs, h).some((b) => blocksOnCheck(ts, b))))
        continue;
      out.push({ line: t.line, id, actionLine: action.line, handler: w.handlers.join('/') });
    }
  }
  return out;
}

/**
 * #1728 review (owner's guard): the submit guard reads every number field of
 * its root except one inside a `.modal`, dialog or `[data-submit-scope]`
 * nested in that root (submit-guard.directive.ts `reads()`): such a container
 * has its own Save, which reads it. A number field in a nested container with
 * NO Save of its own (no `appSubmitGuard`, no submit button of a form inside
 * it, not a form with its own submit) would be skipped by the enclosing Save
 * and sent as empty ("1e" read as nothing).
 *
 * Review of #1729 (gpt-6.2-astra): a submit control inside the container is its
 * Save only when the form it submits is the container or lies inside it. A bare
 * `<input type="submit">` in a `.modal` nested in the outer form submits that
 * outer form: the enclosing Save, which skips the field.
 *
 * Returns `{ line, id, actionLine }` for each such field and enclosing guard,
 * unless the guard lists the field in `[submitGuardFields]` (a listed field is
 * always read).
 */
export function nestedNumbersWithoutSave(html) {
  const tokens = tags(html);
  const parent = parents(tokens);
  const out = [];
  const isSubmit = (b, k) => {
    if (b.type !== 'open') return false;
    if (b.name === 'input') return unquote(b.attrs.get('type')) === 'submit';
    if (b.name !== 'button') return false;
    const type = unquote(b.attrs.get('type'));
    return type === 'submit' || (!type && formOf(tokens, parent, k) >= 0);
  };
  // Review of #1743 (gpt-6.2-astra): a Save in the container is the field's only when it reads
  // the field: a guard whose own scope holds the field, or a submit whose form holds it. A sibling
  // form with its own submit inside the same modal saves something else.
  const hasOwnSave = (scope, field) => {
    const end = closeIndexOf(tokens, scope);
    if (
      tokens[scope].name === 'form' &&
      (tokens[scope].attrs.has('(ngSubmit)') || tokens[scope].attrs.has('(submit)'))
    )
      return true;
    for (let k = scope + 1; k < end; k++) {
      const b = tokens[k];
      if (b.type !== 'open') continue;
      if (guarded(b)) {
        const guardRoot = scopeOf(tokens, parent, k);
        if (guardRoot >= 0 && within(tokens, guardRoot, field)) return true;
        continue;
      }
      if (isSubmit(b, k)) {
        // The form this control submits: the field's Save only if that form is the container's
        // and holds the field.
        const form = formOf(tokens, parent, k);
        if (form >= 0 && within(tokens, scope, form) && within(tokens, form, field)) return true;
      }
    }
    return false;
  };
  tokens.forEach((a, ai) => {
    if (a.type !== 'open' || !guarded(a)) return;
    const root = scopeOf(tokens, parent, ai);
    if (root < 0) return;
    const listed = listedIds(a);
    const end = closeIndexOf(tokens, root);
    for (let i = root + 1; i < end; i++) {
      if (!isNumberInput(tokens[i])) continue;
      const own = scopeOf(tokens, parent, i);
      if (own === root || own < 0 || !within(tokens, root, own)) continue;
      const id = unquote(tokens[i].attrs.get('id') ?? tokens[i].attrs.get('[id]'));
      if (listed.has(id)) continue;
      if (hasOwnSave(own, i)) continue;
      out.push({ line: tokens[i].line, id, actionLine: a.line });
    }
  });
  return out;
}
