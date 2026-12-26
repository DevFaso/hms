import { Pipe, PipeTransform } from '@angular/core';

/** A piece of running text: an identifier (kept in one piece) or the words around it. */
export interface TextSegment {
  text: string;
  id: boolean;
}

/**
 * A readable identifier inside running text: capitals, a hyphen, then hyphen-joined parts with a digit
 * (« LAB-000038 », « TKG-2026-000006 », « CR-20261223-2HJ4K »). A capitalised word joined by a hyphen
 * without a digit (« NFS-CRP ») is a word, not an identifier.
 */
const IDENTIFIER = /\b[A-Z]{2,6}(?:-[0-9A-Z]+)+\b/g;

/**
 * QA R116 RT2-L2: at 390 px the notification panel broke « LAB-000038 » at its hyphen, « LAB- » ending one
 * line and « 000038 » starting the next. The text is cut into segments; the template puts each identifier
 * in a `.id-nowrap` span, so the words around it wrap and the identifier never does. The text itself is
 * left exactly as written (no character is replaced, so a copied number still finds its order).
 */
export function unbrokenIdSegments(text: string | null | undefined): TextSegment[] {
  const source = text ?? '';
  const segments: TextSegment[] = [];
  let at = 0;
  for (const match of source.matchAll(IDENTIFIER)) {
    if (!/\d/.test(match[0])) continue;
    const start = match.index ?? 0;
    if (start > at) segments.push({ text: source.slice(at, start), id: false });
    segments.push({ text: match[0], id: true });
    at = start + match[0].length;
  }
  if (at < source.length) segments.push({ text: source.slice(at), id: false });
  return segments;
}

@Pipe({ name: 'unbrokenIds', standalone: true })
export class UnbrokenIdsPipe implements PipeTransform {
  transform(text: string | null | undefined): TextSegment[] {
    return unbrokenIdSegments(text);
  }
}
