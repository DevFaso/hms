/**
 * Scanner behind lib/acting-capability-gates.test.mjs (QA r96, the K-W12 class).
 *
 * The server answers, per hospital, which groups of writes are open to the caller
 * (`ActingCapabilitiesService.canWrite('<group>')`). A page offers a write of a group only inside a
 * condition that asks that answer, and its handler returns early without it. This file reads a
 * template and its component as text and says, for one control, whether both hold.
 *
 * "Asks the answer" is `canWrite('<group>')` itself, or a member of the component whose definition
 * asks it (directly or through another such member): `canEmpanel()`, `canPlan()`, `bookLinks()`.
 * A member that is the NEGATION of the answer (`readsOnly = () => !canWrite(…)`) gates when it is
 * itself negated in the template.
 */

/** Blanks out `<!-- … -->` (same length, so offsets and lines stay true). */
export function withoutComments(html) {
  return html.replace(/<!--[\s\S]*?-->/g, (m) => m.replace(/[^\n]/g, ' '));
}

const BLOCK_KEYWORD =
  /@(else\s+if|if|else|for|switch|case|default|empty|defer|placeholder|loading|error)\b/y;

/**
 * Every `@…` control-flow block of a template: its keyword, its condition text, and the offsets of
 * its body. Other braces (interpolations, object literals in a binding) are matched and ignored.
 *
 * @returns {{ kind: string, condition: string, start: number, end: number }[]}
 */
export function controlFlowBlocks(html) {
  const text = withoutComments(html);
  const blocks = [];
  const stack = [];
  let i = 0;
  while (i < text.length) {
    const ch = text[i];
    if (ch === '@') {
      BLOCK_KEYWORD.lastIndex = i;
      const keyword = BLOCK_KEYWORD.exec(text);
      if (keyword) {
        let j = i + keyword[0].length;
        while (/\s/.test(text[j] ?? '')) j++;
        let condition = '';
        if (text[j] === '(') {
          const close = matchingParen(text, j);
          if (close < 0) break;
          condition = text.slice(j + 1, close);
          j = close + 1;
          while (/\s/.test(text[j] ?? '')) j++;
        }
        if (text[j] === '{') {
          stack.push({ kind: keyword[1].replace(/\s+/g, ' '), condition, start: j + 1 });
          i = j + 1;
          continue;
        }
      }
    }
    if (ch === '{') {
      stack.push(null);
    } else if (ch === '}') {
      const open = stack.pop();
      if (open) blocks.push({ ...open, end: i });
    }
    i++;
  }
  return blocks;
}

function matchingParen(text, open) {
  let depth = 0;
  let quote = null;
  for (let i = open; i < text.length; i++) {
    const ch = text[i];
    if (quote) {
      if (ch === quote) quote = null;
      continue;
    }
    if (ch === "'" || ch === '`') quote = ch;
    else if (ch === '(') depth++;
    else if (ch === ')' && --depth === 0) return i;
  }
  return -1;
}

/**
 * The class members of a component, by name: the text of each definition. A member starts on a line
 * indented by two spaces (the house formatting) and runs to the next such line.
 *
 * @returns {Map<string, string>}
 */
export function classMembers(source) {
  const members = new Map();
  const lines = source.split(/\r?\n/);
  const START =
    /^ {2}(?:(?:public|protected|private|readonly|static|async|override|get|set)\s+)*([A-Za-z_$][\w$]*)\s*(?:[=(:<?]|$)/;
  let name = null;
  let body = [];
  const flush = () => {
    if (name) members.set(name, (members.get(name) ?? '') + body.join('\n') + '\n');
  };
  for (const line of lines) {
    const start = START.exec(line);
    if (start) {
      flush();
      name = start[1];
      body = [line];
    } else if (name) {
      body.push(line);
    }
  }
  flush();
  return members;
}

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function directGate(capabilities) {
  return new RegExp(`canWrite\\(\\s*'(?:${capabilities.map(escapeRe).join('|')})'\\s*\\)`);
}

/**
 * The members of a component that ask the server's answer for one of `capabilities`, each with its
 * polarity: `positive` (true when the write is open) or `negative` (true when it is not).
 *
 * @returns {Map<string, 'positive' | 'negative'>}
 */
export function gatedMembers(source, capabilities) {
  const members = classMembers(source);
  const direct = directGate(capabilities);
  const negatedOnly = new RegExp(`!\\s*(?:this\\.)?(?:\\w+\\.)?${direct.source}`);
  const gated = new Map();
  for (const [name, body] of members) {
    if (!direct.test(body)) continue;
    // A predicate, not an action: a handler that returns early is no condition to gate on.
    if (/\)\s*:\s*(?:void|Promise<void>)\s*\{/.test(body.split('\n', 3).join('\n'))) continue;
    const positive = body.replace(new RegExp(negatedOnly.source, 'g'), '');
    // A definition that IS the negation (`=> !canWrite(…)`) is negative; one that tests it in an
    // `if (!canWrite(…)) return …` and goes on is positive.
    const negative = !direct.test(positive) && !/\bif\s*\(/.test(body);
    gated.set(name, negative ? 'negative' : 'positive');
  }
  // Through another gated member: `canChangeRestriction` → `canManage…`, `canMark…` → `mayMoveVisitOn`.
  let grew = true;
  while (grew) {
    grew = false;
    for (const [name, body] of members) {
      if (gated.has(name)) continue;
      for (const [other, polarity] of gated) {
        if (polarity === 'positive' && new RegExp(`this\\.${escapeRe(other)}\\b`).test(body)) {
          gated.set(name, 'positive');
          grew = true;
          break;
        }
      }
    }
  }
  return gated;
}

/** Whether a template condition asks the server's answer (and is true only when the write is open). */
export function conditionGates(condition, source, capabilities) {
  const direct = new RegExp(`(!\\s*)?(?:\\w+\\.)?${directGate(capabilities).source}`, 'g');
  for (const m of condition.matchAll(direct)) if (!m[1]) return true;
  for (const [name, polarity] of gatedMembers(source, capabilities)) {
    const ref = new RegExp(`(!\\s*)?(?<![\\w.$])${escapeRe(name)}\\b`, 'g');
    for (const m of condition.matchAll(ref)) {
      if ((polarity === 'positive') === !m[1]) return true;
    }
  }
  return false;
}

/**
 * The occurrences of `needle` (a handler call such as `openTransfer(`, or a link such as
 * `"/patients/new"`) in a template that sit in NO block whose condition gates. An `@else` branch is
 * never gated by the condition it is the alternative to.
 *
 * @returns {{ line: number, snippet: string }[]}
 */
export function ungatedOccurrences(html, source, needle, capabilities) {
  const text = withoutComments(html);
  const blocks = controlFlowBlocks(html).filter(
    (b) =>
      (b.kind === 'if' || b.kind === 'else if') &&
      conditionGates(b.condition, source, capabilities),
  );
  const pattern = /^[\w$.]+\($/.test(needle)
    ? new RegExp(`(?<![\\w$.])${escapeRe(needle)}`, 'g')
    : new RegExp(escapeRe(needle), 'g');
  const out = [];
  for (const m of text.matchAll(pattern)) {
    if (blocks.some((b) => m.index >= b.start && m.index < b.end)) continue;
    const line = text.slice(0, m.index).split('\n').length;
    out.push({ line, snippet: text.split('\n')[line - 1].trim() });
  }
  return out;
}

/**
 * Whether the component method `name` returns early without the server's answer: an
 * `if (…) return` whose condition asks it (`canWrite('<group>')` or a gated member).
 */
export function methodReturnsEarly(source, name, capabilities) {
  const body = classMembers(source).get(name);
  if (!body) return false;
  const gated = [...gatedMembers(source, capabilities).keys()].filter((m) => m !== name);
  const direct = directGate(capabilities);
  const IF = /\bif\s*\(/g;
  for (const m of body.matchAll(IF)) {
    const open = m.index + m[0].length - 1;
    const close = matchingParen(body, open);
    if (close < 0) continue;
    const condition = body.slice(open + 1, close);
    const after = body.slice(close + 1).trimStart();
    if (!/^(?:\{\s*)?return\b/.test(after)) continue;
    if (direct.test(condition)) return true;
    if (gated.some((g) => new RegExp(`this\\.${escapeRe(g)}\\b`).test(condition))) return true;
  }
  return false;
}

/** The component methods that return early without the server's answer for any group. */
export function earlyReturningMethods(source) {
  const direct = new RegExp(`canWrite\\(\\s*'\\w+'\\s*\\)`);
  const out = [];
  for (const [name, body] of classMembers(source)) {
    for (const m of body.matchAll(/\bif\s*\(/g)) {
      const open = m.index + m[0].length - 1;
      const close = matchingParen(body, open);
      if (close < 0) continue;
      const after = body.slice(close + 1).trimStart();
      if (/^(?:\{\s*)?return\s*;/.test(after) && direct.test(body.slice(open + 1, close))) {
        out.push(name);
        break;
      }
    }
  }
  return out;
}

/** Every group a component's own source names in a `canWrite('<group>')`. */
export function capabilitiesNamed(source) {
  return [...new Set([...source.matchAll(/canWrite\(\s*'(\w+)'\s*\)/g)].map((m) => m[1]))];
}
