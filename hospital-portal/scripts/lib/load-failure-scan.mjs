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
 * Every read that fills the list is held to it: one finding per read. A handler that only puts the
 * server's answer back after a write says so in a comment on its statement,
 * `// load-failure-ok: <reason>`, and is not reported. `@if (rows().length > 0) { … } @else { … }`
 * and `@let none = rows().length === 0;` are empty branches too, and a flag named only in an HTML
 * comment is read by nobody.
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

// `rows().length > 0`, `rows().length` — the list has rows; its `@else` is the empty branch.
const FILLED_TESTS = [
  /(?<![.\w)\]])(\w+)(?:\(\))?\.length\s*(?:>\s*0|>=\s*1|!==?\s*0)/g,
  /(?<![.\w)\]!])(?<!!\s)(\w+)(?:\(\))?\.length\b(?!\s*[=<>!])/g,
];

/** A template without its HTML comments: a name in a comment is read by nobody. */
export function withoutComments(template) {
  return template.replace(/<!--[\s\S]*?-->/g, (comment) => comment.replace(/[^\n]/g, ' '));
}

/** Where the `{ … }` block opening at or after `from` ends (the index after its `}`). */
function blockEnd(text, from) {
  const open = text.indexOf('{', from);
  if (open < 0) return -1;
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === '{') depth++;
    else if (text[i] === '}' && --depth === 0) return i + 1;
  }
  return -1;
}

/** The names of the lists whose emptiness the template turns into a branch. */
export function emptyTestedLists(rawTemplate) {
  const template = withoutComments(rawTemplate);
  const names = new Set();
  const conditions = [];
  const collect = (condition, patterns) => {
    for (const pattern of patterns) {
      for (const m of condition.matchAll(pattern)) names.add(m[1]);
    }
  };
  for (const m of template.matchAll(/@(?:else\s+)?if\s*\(/g)) {
    const open = m.index + m[0].length - 1;
    const condition = balanced(template, open);
    conditions.push(condition);
    // `@if (rows().length > 0) { … } @else { empty }`: the `@else` is the empty branch.
    const end = blockEnd(template, open + condition.length + 2);
    if (end > 0 && /^\s*@else\b/.test(template.slice(end, end + 40))) {
      collect(condition, FILLED_TESTS);
    }
  }
  for (const m of template.matchAll(/\*ngIf\s*=\s*"([^"]*)"/g)) {
    conditions.push(m[1]);
    if (/;\s*else\b/.test(m[1])) collect(m[1].split(';')[0], FILLED_TESTS);
  }
  // `@let none = rows().length === 0;`: the test is made once and the branch reads the name.
  for (const m of template.matchAll(/@let\s+\w+\s*=([^;]*);/g)) conditions.push(m[1]);
  for (const condition of conditions) collect(condition, EMPTY_TESTS);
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
export function scanLoadFailure(source, rawTemplate) {
  const template = withoutComments(rawTemplate);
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

    // A handler that puts the server's answer back after a write is no read of the list: its
    // failure is a refused write, said where the write is. It says so itself, with its reason, in
    // a comment on its statement: `// load-failure-ok: <why this is not a read>`.
    const excused = (node) => {
      let statement = node;
      while (statement.parent && !ts.isStatement(statement)) statement = statement.parent;
      return /load-failure-ok:[ \t]*\S/.test(
        source.slice(statement.getFullStart(), statement.getEnd()),
      );
    };
    const note = (node, names, flagged) => {
      if (flagged || excused(node)) return;
      const line = file.getLineAndCharacterOfPosition(node.getStart()).line + 1;
      for (const name of names) {
        findings.push({
          line,
          rule: 'load-failure-not-empty',
          anchor: name,
          message:
            `the template shows an empty state for \`${wanted.get(name)}\`, and this read fills ` +
            `\`${name}\` without answering a failure with a flag the template reads (loadFailed, …)`,
        });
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
  }

  eachClass(file);
  return findings;
}
