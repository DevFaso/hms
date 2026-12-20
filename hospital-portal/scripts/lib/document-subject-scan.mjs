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
