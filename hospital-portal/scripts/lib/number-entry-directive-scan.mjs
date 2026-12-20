/**
 * QA R110-01 / R110-02 / R110-04: every `<input type="number">` of the portal
 * is bound to the one shared check, `NumberEntryDirective`
 * (src/app/shared/forms/number-entry.directive.ts, selector
 * `input[type=number]`). It keeps text the browser cannot read as a number
 * (text the browser keeps but cannot read: "1e", "37e", in Firefox also "37x";
 * `validity.badInput`, an empty value) refused, makes the field's form
 * control invalid (`numberInvalid`), and marks it with `COMMON.NUMBER_INVALID`,
 * once.
 *
 * The text stays in the field because nothing writes over it: a field bound
 * with `[value]` fills its model from the directive's `(numberInput)`, which
 * is silent while the text is unreadable, never from `(input)` or `(change)`,
 * whose handler read the empty value, emptied the model (or set a default),
 * and the binding wrote that back over the text (QA R110-01).
 * {@link echoingNumberInputs} finds a field that still does.
 *
 * A standalone component's template only runs a directive the component
 * imports: a number field is bound to the check exactly when the component
 * whose template holds it lists `NumberEntryDirective` in its `imports`.
 *
 * This reads the decorators with the TypeScript compiler's parser (as
 * inline-templates.mjs does), so a comment or a string that names the
 * directive does not count as importing it.
 */
import ts from 'typescript';

import { innerHtml, tags } from './html-tags.mjs';

export const DIRECTIVE = 'NumberEntryDirective';

const unquote = (v) => (v ?? '').replace(/^["']|["']$/g, '').trim();

/** The `<input type="number">` tags of a template: `{ line, id }` each (`id` as written, or ''). */
export function numberInputs(html) {
  return tags(html)
    .filter(
      (t) => t.type === 'open' && t.name === 'input' && unquote(t.attrs.get('type')) === 'number',
    )
    .map((t) => ({
      line: t.line,
      id: unquote(t.attrs.get('id') ?? t.attrs.get('[id]') ?? ''),
    }));
}

/**
 * The `@Component` decorators of a source: `{ templateUrl, templateLine, imports }`
 * each — the template file it names (basename, or null), the 1-based line its
 * inline template starts on (or null), and the identifiers its `imports`
 * array lists (spread arrays are read when they are a constant of the same
 * file).
 */
export function componentDecorators(source, fileName = 'component.ts') {
  const file = ts.createSourceFile(fileName, source, ts.ScriptTarget.Latest, true);
  const constants = new Map();
  const out = [];
  const visit = (node) => {
    if (ts.isVariableDeclaration(node) && ts.isIdentifier(node.name) && node.initializer) {
      constants.set(node.name.text, node.initializer);
    }
    ts.forEachChild(node, visit);
  };
  visit(file);
  const names = (expr, seen = new Set()) => {
    if (!expr) return [];
    if (ts.isAsExpression(expr) || ts.isSatisfiesExpression?.(expr))
      return names(expr.expression, seen);
    if (ts.isArrayLiteralExpression(expr)) {
      return expr.elements.flatMap((el) => {
        if (ts.isSpreadElement(el)) return names(el.expression, seen);
        if (ts.isIdentifier(el)) {
          const constant = constants.get(el.text);
          if (constant && ts.isArrayLiteralExpression(constant) && !seen.has(el.text)) {
            seen.add(el.text);
            return names(constant, seen);
          }
          return [el.text];
        }
        return [];
      });
    }
    if (ts.isIdentifier(expr)) {
      const constant = constants.get(expr.text);
      if (constant && !seen.has(expr.text)) {
        seen.add(expr.text);
        return names(constant, seen);
      }
    }
    return [];
  };
  const find = (node) => {
    if (
      ts.isDecorator(node) &&
      ts.isCallExpression(node.expression) &&
      ts.isIdentifier(node.expression.expression) &&
      node.expression.expression.text === 'Component'
    ) {
      const [meta] = node.expression.arguments;
      if (meta && ts.isObjectLiteralExpression(meta)) {
        const entry = { templateUrl: null, templateLine: null, imports: [] };
        for (const prop of meta.properties) {
          if (!ts.isPropertyAssignment(prop)) continue;
          const name = prop.name.getText(file);
          if (name === 'templateUrl' && ts.isStringLiteralLike(prop.initializer)) {
            entry.templateUrl = prop.initializer.text.split('/').pop();
          } else if (name === 'template') {
            const start = prop.initializer.getStart(file) + 1;
            entry.templateLine = file.getLineAndCharacterOfPosition(start).line + 1;
          } else if (name === 'imports') {
            entry.imports = names(prop.initializer);
          }
        }
        out.push(entry);
      }
    }
    ts.forEachChild(node, find);
  };
  find(file);
  return out;
}

/**
 * The number fields of one template that are not bound to the shared check.
 *
 * @param {{ html: string, lineOffset?: number, templateFile?: string|null }} template
 *   the template; `templateFile` is the `.html` basename (null for an inline template,
 *   whose first line is `lineOffset + 1` of the component file)
 * @param {string} componentSource the `.ts` that declares the component
 * @returns {{ line: number, id: string, reason: string }[]}
 */
export function unboundNumberInputs(
  { html, lineOffset = 0, templateFile = null },
  componentSource,
) {
  const inputs = numberInputs(html);
  if (inputs.length === 0) return [];
  const decorators = componentDecorators(componentSource);
  const owner = templateFile
    ? decorators.find((d) => d.templateUrl === templateFile)
    : decorators.find((d) => d.templateLine === lineOffset + 1);
  const reason = !owner
    ? 'no @Component declares this template'
    : owner.imports.includes(DIRECTIVE)
      ? null
      : `its component does not import ${DIRECTIVE}`;
  if (!reason) return [];
  return inputs.map((i) => ({ line: i.line + lineOffset, id: i.id, reason }));
}

/** Bindings of the field's value from the model. */
const VALUE_BINDINGS = new Set(['[value]', 'bind-value']);
/**
 * The events by which a field fills its model on each edit or commit. A key
 * handler (`(keydown.enter)` that saves) is not one: it writes no model the
 * binding would echo.
 */
const MODEL_EVENTS = new Set(['(input)', 'on-input', '(change)', 'on-change']);

/**
 * The `[value]`-bound number fields of a template that fill their model from
 * `(input)` or `(change)` instead of the shared check's `(numberInput)`:
 * `{ line, id, event }` each. Their handler reads the empty value of text that
 * is not a number, and the binding writes what it made of it back over the
 * text (QA R110-01).
 */
export function echoingNumberInputs(html) {
  return tags(html)
    .filter(
      (t) =>
        t.type === 'open' &&
        t.name === 'input' &&
        unquote(t.attrs.get('type')) === 'number' &&
        [...t.attrs.keys()].some((k) => VALUE_BINDINGS.has(k)),
    )
    .flatMap((t) => {
      const event = [...t.attrs.keys()].find((k) => MODEL_EVENTS.has(k));
      return event
        ? [{ line: t.line, id: unquote(t.attrs.get('id') ?? t.attrs.get('[id]') ?? ''), event }]
        : [];
    });
}

/**
 * Review of #1728 (Rex Medium): a `(numberInput)` field keeps its model at the
 * last reading while its text is not a number ("7" then "7e" keeps 7), so a
 * value derived from that model and shown with the field (the glucose
 * equivalents its `aria-describedby` names) would read the stale number. The
 * derived part must sit under the field's own `#ref="numberEntry"` check:
 * `@if (!ref.unreadable()) { … }`. An `ngModel` field needs none: its model
 * goes null on unreadable text, and what is derived from it goes with it.
 *
 * Returns `{ line, id, describedBy, reason }` for each `(numberInput)` field
 * whose described element shows something computed (`{{ }}` or `@if`)
 * outside that check.
 */
export function staleDerivedHints(html) {
  const all = tags(html);
  const byId = new Map();
  all.forEach((t, i) => {
    if (t.type !== 'open') return;
    const id = unquote(t.attrs.get('id') ?? '');
    if (id) byId.set(id, i);
  });
  const out = [];
  for (const t of all) {
    if (t.type !== 'open' || t.name !== 'input' || !t.attrs.has('(numberInput)')) continue;
    const id = unquote(t.attrs.get('id') ?? t.attrs.get('[id]') ?? '');
    const ref = [...t.attrs.entries()]
      .find(([k, v]) => k.startsWith('#') && unquote(v) === 'numberEntry')?.[0]
      ?.slice(1);
    for (const describedBy of unquote(t.attrs.get('aria-describedby') ?? '').split(/\s+/)) {
      const at = byId.get(describedBy);
      if (at === undefined) continue;
      const inner = innerHtml(html, all, at) ?? '';
      if (!/\{\{|@if\s*\(/.test(inner)) continue;
      const guarded = ref && new RegExp(`@if\\s*\\(\\s*!\\s*${ref}\\.unreadable\\(\\)`).test(inner);
      if (!guarded) {
        out.push({
          line: t.line,
          id,
          describedBy,
          reason: ref
            ? `#${describedBy} shows a derived value outside @if (!${ref}.unreadable())`
            : `#${describedBy} shows a derived value; the field has no #ref="numberEntry" to hide it by`,
        });
      }
    }
  }
  return out;
}
