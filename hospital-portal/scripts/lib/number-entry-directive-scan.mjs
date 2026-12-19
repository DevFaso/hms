/**
 * QA R110-01 / R110-02 / R110-04: every `<input type="number">` of the portal
 * is bound to the one shared check, `NumberEntryDirective`
 * (src/app/shared/forms/number-entry.directive.ts, selector
 * `input[type=number]`). It keeps text the browser cannot read as a number
 * ("37x", "1e": `validity.badInput`, an empty value) in the field instead of
 * letting the page write the empty value or a default over it, makes the
 * field's form control invalid (`numberInvalid`), and marks it with
 * `COMMON.NUMBER_INVALID`, once.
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

import { tags } from './html-tags.mjs';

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
