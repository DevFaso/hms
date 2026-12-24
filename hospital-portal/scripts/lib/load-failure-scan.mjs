/**
 * QA r117: a list whose read failed must not say « nothing here ».
 *
 * The dispensing queue showed « Aucune ordonnance en attente de dispensation » while the server
 * was not answering and thirteen orders were waiting: the error path only stopped the loading bar,
 * so the template fell through to its empty state. The scan finds that shape:
 *
 *  1. the template tests a list for emptiness in a control-flow condition
 *     (`@if (rows().length === 0)`, `!rows().length`, `*ngIf="rows.length === 0"`, or an `@empty`
 *     block of `@for (… of rows(); …)`);
 *  2. the component fills that list (or the list a `computed`/getter derives it from) in the
 *     `next` of a `subscribe`, or in the `try` of a `try/catch`;
 *  3. the matching error path — the `error` handler or the `catch`, followed one call deep into
 *     the component's own methods and local functions — raises no failure flag that the template
 *     reads. A failure flag is a member whose name says so (`loadFailed`, `queueLoadError`,
 *     `unavailable`, …) set to something other than `false`, or a state told so
 *     (`state.set('error')`).
 *
 * One finding per list: a list with one read that raises a flag has its failure state, and its
 * other fills are the saves and refreshes that put the server's answer back on screen.
 *
 * It reads the component with the TypeScript parser, so a comment or a string cannot satisfy it.
 * What it cannot see: a list filled by a store or a service, and a read whose failure is turned
 * into an empty answer inside a service. Those are not reported.
 */
import ts from 'typescript';

const FAILURE_NAME = /fail|error|unavailable|unreachable/i;

/** The text between the parenthesis at `open` and its match. */
function balanced(text, open) {
  let depth = 0;
  let quote = '';
  for (let i = open; i < text.length; i++) {
    const c = text[i];
    if (quote) {
      if (c === '\\') i++;
      else if (c === quote) quote = '';
    } else if (c === "'" || c === '"' || c === '`') quote = c;
    else if (c === '(') depth++;
    else if (c === ')' && --depth === 0) return text.slice(open + 1, i);
  }
  return text.slice(open + 1);
}

const EMPTY_TESTS = [
  /(?<![.\w)\]])(\w+)(?:\(\))?\.length\s*===?\s*0/g,
  /(?<![.\w)\]])(\w+)(?:\(\))?\.length\s*<\s*1\b/g,
  /!\s*(\w+)(?:\(\))?\.length\b(?!\s*[=<>])/g,
];

/** The names of the lists whose emptiness the template turns into a branch. */
export function emptyTestedLists(template) {
  const names = new Set();
  const conditions = [];
  for (const m of template.matchAll(/@(?:else\s+)?if\s*\(/g)) {
    conditions.push(balanced(template, m.index + m[0].length - 1));
  }
  for (const m of template.matchAll(/\*ngIf\s*=\s*"([^"]*)"/g)) conditions.push(m[1]);
  for (const condition of conditions) {
    for (const pattern of EMPTY_TESTS) {
      for (const m of condition.matchAll(pattern)) names.add(m[1]);
    }
  }
  // `@for (row of rows(); track row.id) { … } @empty { … }`: the nearest `@for` above an `@empty`.
  for (const m of template.matchAll(/@empty\b/g)) {
    const loops = [
      ...template
        .slice(0, m.index)
        .matchAll(/@for\s*\(\s*[\w,\s[\]{}]+?\s+of\s+(\w+)(?:\(\))?\s*;/g),
    ];
    const last = loops.at(-1);
    if (last) names.add(last[1]);
  }
  return names;
}

function memberName(member) {
  return member.name && (ts.isIdentifier(member.name) || ts.isStringLiteral(member.name))
    ? member.name.text
    : undefined;
}

/** `this.name` property accesses under `node`, with the node that holds each. */
function thisAccesses(node, visit) {
  const walk = (n) => {
    if (ts.isPropertyAccessExpression(n) && n.expression.kind === ts.SyntaxKind.ThisKeyword) {
      visit(n);
    }
    ts.forEachChild(n, walk);
  };
  walk(node);
}

/**
 * @param {string} source the component's TypeScript
 * @param {string} template its template (the same text for an inline template)
 * @returns {{ line: number, rule: string, anchor: string, message: string }[]}
 */
export function scanLoadFailure(source, template) {
  const lists = emptyTestedLists(template);
  if (lists.size === 0) return [];
  const file = ts.createSourceFile('component.ts', source, ts.ScriptTarget.Latest, true);
  const findings = [];

  const eachClass = (node) => {
    if (ts.isClassDeclaration(node)) scanClass(node);
    ts.forEachChild(node, eachClass);
  };

  function scanClass(cls) {
    const members = new Map();
    for (const member of cls.members) {
      const name = memberName(member);
      if (name) members.set(name, member);
    }

    // A list the template reads may be derived: `filtered = computed(() => this.rows()…)` or a getter.
    const sourcesOf = (name, seen = new Set()) => {
      if (seen.has(name)) return seen;
      seen.add(name);
      const member = members.get(name);
      if (!member) return seen;
      let derived;
      if (ts.isGetAccessorDeclaration(member)) derived = member.body;
      else if (
        ts.isPropertyDeclaration(member) &&
        member.initializer &&
        ts.isCallExpression(member.initializer) &&
        ts.isIdentifier(member.initializer.expression) &&
        member.initializer.expression.text === 'computed'
      ) {
        derived = member.initializer;
      }
      if (derived) thisAccesses(derived, (access) => sourcesOf(access.name.text, seen));
      return seen;
    };
    // Only a member that holds a list counts as the origin of a derived one: a `computed` also
    // reads filters and flags, and filling those is no load.
    const holdsList = (name) => {
      const member = members.get(name);
      if (!member || !ts.isPropertyDeclaration(member)) return false;
      const text = member.getText(file);
      return /\[\]\s*>?\s*\(|\[\]\s*[;=)]|=\s*\[|signal\(\s*\[/.test(text);
    };
    const wanted = new Map();
    for (const list of lists) {
      if (!members.has(list)) continue;
      for (const origin of sourcesOf(list)) {
        if ((origin === list || holdsList(origin)) && !wanted.has(origin)) wanted.set(origin, list);
      }
    }
    if (wanted.size === 0) return;

    // Whether `node` is `x.subscribe(…)`: its handlers are judged on their own, never as part of
    // the code that happens to start the request.
    const isSubscribe = (node) =>
      ts.isCallExpression(node) &&
      ts.isPropertyAccessExpression(node.expression) &&
      node.expression.name.text === 'subscribe';

    // `const failed = () => { … }` handed over as `error: failed`, or called from a handler.
    const localFunctions = new Map();
    const collect = (n) => {
      if (
        ts.isVariableDeclaration(n) &&
        ts.isIdentifier(n.name) &&
        n.initializer &&
        (ts.isArrowFunction(n.initializer) || ts.isFunctionExpression(n.initializer))
      ) {
        localFunctions.set(n.name.text, n.initializer);
      }
      ts.forEachChild(n, collect);
    };
    collect(cls);

    /** Clearing a flag (`false`, `null`, `''`, `undefined`) is not raising it. */
    const clears = (value) =>
      !value ||
      value.kind === ts.SyntaxKind.FalseKeyword ||
      value.kind === ts.SyntaxKind.NullKeyword ||
      (ts.isIdentifier(value) && value.text === 'undefined') ||
      (ts.isStringLiteral(value) && value.text === '');

    /**
     * The members `node` assigns, one call deep into the component's own methods and local
     * functions. With `raised`, only an assignment of something other than a cleared value.
     */
    const assignedBy = (node, accepts, raised = false) => {
      const out = new Set();
      const visit = (n, deep) => {
        if (n !== node && isSubscribe(n)) {
          visit(n.expression, deep);
          return;
        }
        if (
          deep &&
          ts.isIdentifier(n) &&
          localFunctions.has(n.text) &&
          !(ts.isVariableDeclaration(n.parent) && n.parent.name === n) &&
          !(ts.isPropertyAccessExpression(n.parent) && n.parent.name === n)
        ) {
          visit(localFunctions.get(n.text), false);
        }
        if (ts.isPropertyAccessExpression(n) && n.expression.kind === ts.SyntaxKind.ThisKeyword) {
          const name = n.name.text;
          const parent = n.parent;
          const isSet =
            ts.isPropertyAccessExpression(parent) &&
            parent.expression === n &&
            parent.name.text === 'set' &&
            ts.isCallExpression(parent.parent) &&
            parent.parent.expression === parent;
          const isWrite =
            ts.isBinaryExpression(parent) &&
            parent.left === n &&
            parent.operatorToken.kind === ts.SyntaxKind.EqualsToken;
          const value = isSet ? parent.parent.arguments[0] : isWrite ? parent.right : undefined;
          if ((isSet || isWrite) && accepts(name, value) && !(raised && clears(value)))
            out.add(name);
          const method = members.get(name);
          if (
            deep &&
            ts.isCallExpression(parent) &&
            parent.expression === n &&
            method &&
            ts.isMethodDeclaration(method) &&
            method.body
          ) {
            visit(method.body, false);
          }
        }
        ts.forEachChild(n, (child) => visit(child, deep));
      };
      visit(node, true);
      return out;
    };
    // `loadFailed.set(true)`, or a state machine told so: `state.set('error')`.
    const isFailureFlag = (name, value) =>
      FAILURE_NAME.test(name) ||
      (!!value && ts.isStringLiteralLike(value) && FAILURE_NAME.test(value.text));
    const flagsFailure = (node) =>
      !!node &&
      [...assignedBy(node, isFailureFlag, true)].some((name) =>
        new RegExp(`\\b${name}\\b`).test(template),
      );

    // list -> { line of its first fill, whether any fill answers a failure with a flag }
    const fills = new Map();
    const note = (node, names, flagged) => {
      const line = file.getLineAndCharacterOfPosition(node.getStart()).line + 1;
      for (const name of names) {
        const seen = fills.get(name);
        if (seen) seen.flagged ||= flagged;
        else fills.set(name, { line, flagged });
      }
    };

    const walk = (node) => {
      if (isSubscribe(node)) {
        const [first, second] = node.arguments;
        let next;
        let error;
        if (first && ts.isObjectLiteralExpression(first)) {
          for (const property of first.properties) {
            const name = memberName(property);
            if (name === 'next') next = property;
            if (name === 'error') error = property;
          }
        } else {
          next = first;
          error = second;
        }
        if (next) {
          const names = assignedBy(next, (name) => wanted.has(name));
          // A read that maps its failure into the answer (`catchError(() => of({ failed: true }))`)
          // raises the flag from `next`.
          if (names.size > 0) {
            note(node.expression.name, names, flagsFailure(error) || flagsFailure(next));
          }
        }
      }
      if (ts.isTryStatement(node)) {
        const names = assignedBy(node.tryBlock, (name) => wanted.has(name));
        if (names.size > 0) note(node, names, flagsFailure(node.catchClause));
      }
      ts.forEachChild(node, walk);
    };
    for (const member of cls.members) walk(member);

    // One fill that answers a failure with a flag means the list has its failure state; the other
    // fills are the saves and refreshes that put the server's answer back on screen.
    for (const [name, { line, flagged }] of fills) {
      if (flagged) continue;
      findings.push({
        line,
        rule: 'load-failure-not-empty',
        anchor: name,
        message:
          `the template shows an empty state for \`${wanted.get(name)}\`, and no read that fills ` +
          `\`${name}\` answers a failure with a flag the template reads (loadFailed, …)`,
      });
    }
  }

  eachClass(file);
  return findings;
}
