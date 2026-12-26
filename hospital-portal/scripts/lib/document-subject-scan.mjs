/**
 * Review of #1729: the pages that open a document (a PDF in a tab, a label to
 * print, an image, a file to save). A document belongs to the patient, order
 * or specimen on screen when it was asked for; when the page switches subject
 * without changing its path (a ?patientId= change, a specimen dialog opened
 * for another order), the page tells DocumentContextService.subjectChanged(),
 * which cancels the document reads still on their way and lets the blocked-PDF
 * offer go. See document-subject.test.mjs.
 */
import { blankCommentsAndStrings } from './session-end-reset.mjs';

/** 1-based line of `index` in `text`. */
function lineAt(text, index) {
  return text.slice(0, index).split('\n').length;
}

/**
 * Every service method that reads a document: a method of an `@Injectable`
 * class whose body sends `responseType: 'blob'`. `{ service, method, file }`.
 * The method is the class member (two-space indent, Prettier's layout) above
 * the request.
 */
export function blobReaders(sources) {
  const out = [];
  for (const { file, text } of sources) {
    if (!/@Injectable\s*\(/.test(text)) continue;
    const cls = /@Injectable\s*\([^)]*\)\s*export\s+class\s+(\w+)/.exec(text);
    if (!cls) continue;
    for (const m of text.matchAll(/\bresponseType\s*:\s*'blob'/g)) {
      const before = text.slice(0, m.index);
      const headers = [
        ...before.matchAll(
          /^ {2}(?:(?:public|protected|async|override)\s+)*([A-Za-z_$][\w$]*)\s*(?:<[^>\n]*>)?\s*\(/gm,
        ),
      ];
      const header = headers.at(-1);
      if (!header || /^(?:if|for|while|switch|return|constructor)$/.test(header[1])) continue;
      out.push({ service: cls[1], method: header[1], file });
    }
  }
  return out;
}

function esc(name) {
  return name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** The names a file holds `service` under: `x = inject(Service)` or a constructor `private x: Service`. */
export function injectedFields(code, service) {
  const names = new Set();
  for (const m of code.matchAll(new RegExp(`([\\w$]+)\\s*=\\s*inject\\(\\s*${service}\\b`, 'g')))
    names.add(m[1]);
  for (const m of code.matchAll(
    new RegExp(
      `(?:private|protected|public|readonly)\\s+(?:readonly\\s+)?([\\w$]+)\\s*:\\s*${service}\\b`,
      'g',
    ),
  ))
    names.add(m[1]);
  return [...names];
}

/**
 * The places in a component that open a document: `.openForPrint(`, the
 * blocked-PDF service's `.open(`, its own `responseType: 'blob'` read, or a
 * call to a blob reader of a service the file injects. `[{ line, what }]`;
 * empty for anything that is not an `@Component`.
 */
export function documentOpenings(text, readers) {
  if (!/@Component\s*\(/.test(text)) return [];
  const code = blankCommentsAndStrings(text);
  const hits = [];
  for (const m of code.matchAll(/\.openForPrint\s*\(/g)) {
    hits.push({ line: lineAt(code, m.index), what: 'openForPrint' });
  }
  const pdfField =
    /(?:private|protected|public|readonly|\s)+([\w$]+)\s*=\s*inject\(\s*BlockedPdfService\b/.exec(
      code,
    );
  if (pdfField) {
    const re = new RegExp(`\\b${esc(pdfField[1])}\\s*\\??\\.\\s*open\\s*\\(`, 'g');
    for (const m of code.matchAll(re)) {
      hits.push({ line: lineAt(code, m.index), what: 'BlockedPdfService.open' });
    }
  }
  for (const m of text.matchAll(/\bresponseType\s*:\s*'blob'/g)) {
    hits.push({ line: lineAt(text, m.index), what: 'blob read' });
  }
  for (const { service, method } of readers) {
    if (!code.includes(service)) continue;
    for (const field of injectedFields(code, service)) {
      const re = new RegExp(`\\b${esc(field)}\\s*\\??\\.\\s*${esc(method)}\\s*\\(`, 'g');
      for (const m of code.matchAll(re)) {
        hits.push({ line: lineAt(code, m.index), what: `${service}.${method}` });
      }
    }
  }
  return hits.sort((a, b) => a.line - b.line);
}

/** Whether the component tells the document context that its subject changed (code, not a comment). */
export function signalsSubjectChange(text) {
  return /\.subjectChanged\s*\(\s*\)/.test(blankCommentsAndStrings(text));
}

/**
 * The handlers that switch the page's pharmacy, store or hospital
 * (`on…Pharmacy…Change(`, `on…Hospital…Change(`, `on…Store…Change(`), with
 * whether their own body calls `subjectChanged()`. `[{ method, line, signals }]`.
 * A switch of the scope a page works in is a switch of its subject: the
 * previous pharmacy's or hospital's document must not open under the next.
 */
export function scopeSwitches(text) {
  const code = blankCommentsAndStrings(text);
  const out = [];
  const header =
    /^ {2}(?:(?:public|protected|async)\s+)*(on[A-Za-z]*(?:Pharmacy|Hospital|Store)[A-Za-z]*Change)\s*\(/gm;
  for (const m of code.matchAll(header)) {
    const rest = code.slice(m.index);
    const end = /\n {2}\}/.exec(rest);
    const body = end ? rest.slice(0, end.index) : rest;
    out.push({
      method: m[1],
      line: lineAt(code, m.index),
      signals: /\.subjectChanged\s*\(\s*\)/.test(body),
    });
  }
  return out;
}

/** A busy, loading or in-flight flag set back: `x.set(false|null)` or `x = false|null`. */
const BUSY_RESET =
  /\b\w*(?:[Ll]oading|[Ee]xporting|[Dd]ownloading|[Pp]rinting|[Bb]usy|[Pp]ending|[Ss]ending|[Ss]aving|[Oo]pening|[Ff]etching|InFlight)\w*\s*(?:\.set\(\s*(?:false|null)\s*\)|=\s*(?:false|null)\b)/;

/** The statement in `code` that holds `index`, from the start of its line to its `;` (or its enclosing call's end). */
function statementFrom(code, index) {
  const start = code.lastIndexOf('\n', index) + 1;
  let depth = 0;
  for (let i = start; i < code.length; i++) {
    const c = code[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') {
      depth--;
      if (depth < 0) return code.slice(start, i);
    } else if (c === ';' && depth === 0) return code.slice(start, i);
  }
  return code.slice(start);
}

/**
 * Review of #1729 (Rex, at 74792238c): the document interceptor cancels a read
 * when the subject changes by completing it WITHOUT a value. A subscriber that
 * sets its busy flag back only in `next`/`error` then stays busy (exports
 * disabled until the page is recreated). The reads of a component whose
 * statement sets a busy flag back and has neither `finalize(` nor a `complete`
 * handler. `[{ line, what }]`.
 */
export function stuckOnCancel(text, readers) {
  const code = blankCommentsAndStrings(text);
  const lines = code.split('\n');
  const out = [];
  for (const opening of documentOpenings(text, readers)) {
    if (opening.what === 'openForPrint' || opening.what === 'BlockedPdfService.open') continue;
    const index = lines.slice(0, opening.line - 1).join('\n').length + (opening.line > 1 ? 1 : 0);
    const statement = statementFrom(code, index);
    if (!/\.subscribe\s*\(/.test(statement)) continue;
    if (!BUSY_RESET.test(statement)) continue;
    if (/\bfinalize\s*\(|\bcomplete\s*[:(]/.test(statement)) continue;
    out.push(opening);
  }
  return out;
}

/**
 * Review of #1729 (gpt-6.2-astra): the prescriptions page set the patient its
 * rows were read for back to null (the hospital's list) without telling the
 * document context, so that patient's ordonnance stayed offered over the list.
 *
 * The assignments to a field that records the page's document subject (named
 * `…SubjectId`, or `rowsPatientId`) with no `subjectChanged()` call within
 * three lines either side: `[{ line, field }]`. Every transition, to another
 * subject and back to none, goes past the call.
 */
export function unsignalledSubjectAssignments(text) {
  const code = blankCommentsAndStrings(text);
  const lines = code.split('\n');
  const out = [];
  lines.forEach((line, i) => {
    const m = /\bthis\.(\w*SubjectId|rowsPatientId)\s*=(?!=)/.exec(line);
    if (!m) return;
    const field = m[1];
    // Review of #1743 (gpt-6.2-astra): a field with a setter is written only in that setter, whose
    // every transition (null included) is tested; nearness to a call is not enough.
    const setter = SUBJECT_SETTERS[field];
    if (setter) {
      const method = enclosingMethod(lines, i);
      if (method !== setter) out.push({ line: i + 1, field, why: `outside ${setter}` });
      return;
    }
    const window = lines.slice(Math.max(0, i - 3), i + 4);
    const call = window.find((l) => /\.subjectChanged\s*\(\s*\)/.test(l));
    if (!call) {
      out.push({ line: i + 1, field, why: 'no subjectChanged()' });
      return;
    }
    // Review of #1743: a call under a condition counts only when the condition compares the field
    // itself (« if (this.x !== next) … »): « if (id) … » never signals the way back to none.
    const condition = /\bif\s*\(([^)]*)\)\s*[^;]*\.subjectChanged/.exec(call)?.[1];
    if (condition !== undefined && !new RegExp(`\\bthis\\.${field}\\b`).test(condition)) {
      out.push({
        line: i + 1,
        field,
        why: 'subjectChanged() under a condition that skips a transition',
      });
    }
  });
  return out;
}

/** Subject fields written only through their setter. */
const SUBJECT_SETTERS = { rowsPatientId: 'setRowsPatient' };

/** The name of the method (two-space indented) whose body holds line `i`. */
function enclosingMethod(lines, i) {
  for (let k = i; k >= 0; k--) {
    const h =
      /^ {2}(?:(?:private|protected|public|async|static|readonly)\s+)*([A-Za-z_$][\w$]*)\s*\(/.exec(
        lines[k],
      );
    if (h) return h[1];
  }
  return null;
}
