/**
 * Review of #1729: the root services (`providedIn: 'root'`) that keep state.
 * A root service outlives every page and the sign-out; what it holds is shown
 * to whoever signs in next at the same browser. See session-end-reset.test.mjs.
 */

/** Blanks comments and string/template literal contents, keeping offsets and line breaks. */
export function blankCommentsAndStrings(src) {
  let out = '';
  for (let i = 0; i < src.length;) {
    const c = src[i];
    const n = src[i + 1];
    if (c === '/' && n === '/') {
      while (i < src.length && src[i] !== '\n') ((out += ' '), i++);
    } else if (c === '/' && n === '*') {
      const end = src.indexOf('*/', i + 2);
      const stop = end < 0 ? src.length : end + 2;
      for (; i < stop; i++) out += src[i] === '\n' ? '\n' : ' ';
    } else if (c === "'" || c === '"' || c === '`') {
      out += c;
      i++;
      while (i < src.length && src[i] !== c) {
        if (src[i] === '\\') ((out += '  '), (i += 2));
        else ((out += src[i] === '\n' ? '\n' : ' '), i++);
      }
      out += c;
      i++;
    } else ((out += c), i++);
  }
  return out;
}

/** The class-level members (depth 1, outside parentheses) of the class that opens at `open`. */
function members(code, open) {
  let depth = 1;
  let paren = 0;
  let buf = '';
  let i = open + 1;
  for (; i < code.length && depth > 0; i++) {
    const c = code[i];
    if (c === '(') {
      if (paren === 0 && depth === 1) buf += '()';
      paren++;
      continue;
    }
    if (c === ')') {
      paren--;
      continue;
    }
    if (paren > 0) continue;
    if (c === '{') {
      depth++;
      continue;
    }
    if (c === '}') {
      depth--;
      if (depth === 1) buf += ';';
      continue;
    }
    if (depth === 1) buf += c;
  }
  return {
    body: code.slice(open, i),
    decls: buf
      .split(';')
      .map((s) => s.replace(/\s+/g, ' ').trim())
      .filter(Boolean),
  };
}

const FIELD =
  /^(?:(?:private|protected|public|readonly|static|override)\s+)*#?([\w$]+)[?!]?\s*(?::\s*([^=]*?))?\s*(?:=\s*(.+))?$/;
const STATE_INIT =
  /^(?:signal|toSignal)\s*(?:<|\(\))|^new\s+(?:BehaviorSubject|ReplaySubject|Map|Set)\b/;

/** One state field: a signal, a BehaviorSubject/ReplaySubject, a Map/Set, or a reassignable `… | null`. */
export function stateField(decl) {
  if (
    /^(?:(?:private|protected|public|static|async|get|set|override)\s+)*#?[\w$]+\s*\(\)/.test(decl)
  )
    return null;
  if (/^constructor\b/.test(decl)) return null;
  if (/^(?:(?:private|protected|public|readonly)\s+)*static\b/.test(decl)) return null;
  const m = FIELD.exec(decl);
  if (!m) return null;
  const [, name, type = '', init = ''] = m;
  if (/^inject\s*[<(]/.test(init)) return null;
  if (STATE_INIT.test(init)) return name;
  const readonly = /\breadonly\b/.test(decl);
  if (!readonly && /\|\s*null\b/.test(type) && !/=>/.test(type)) return name;
  if (!readonly && !init && /^[^:=]*\?\s*:/.test(decl) && !/=>/.test(type)) return name;
  return null;
}

/** Every root service class in `src` that keeps state: `{ name, line, fields, body }`. */
export function statefulRootServices(src) {
  const code = blankCommentsAndStrings(src);
  const out = [];
  const re =
    /@Injectable\(\s*\{[^}]*providedIn:\s*'root'[^}]*\}\s*\)\s*export\s+(?:abstract\s+)?class\s+(\w+)[^{]*\{/g;
  // providedIn is a string literal: match on the original text, read members from the blanked one.
  for (const m of src.matchAll(re)) {
    const open = m.index + m[0].length - 1;
    const { body, decls } = members(code, open);
    const fields = decls.map(stateField).filter(Boolean);
    if (fields.length) {
      out.push({ name: m[1], line: src.slice(0, m.index).split('\n').length, fields, body });
    }
  }
  return out;
}

/**
 * Whether the class body lets its data go when the person on screen changes:
 * it subscribes to `identityEnded$` (the session ended, or a support session
 * switched identity; review of #1729). `sessionEnded$` alone misses the
 * switch, and does not count.
 */
export function subscribesToSessionEnd(body) {
  return /\bidentityEnded\$\s*\??\.\s*(?:pipe\([^]*?\)\s*\.)?subscribe\s*\(/.test(body);
}

/** Whether the class body raises the identity change itself (the support-session service). */
export function raisesIdentityChange(body) {
  return /\.changeIdentity\s*\(\s*\)/.test(body);
}
