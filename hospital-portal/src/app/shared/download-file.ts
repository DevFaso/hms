import { HttpResponse } from '@angular/common/http';

/**
 * QA D1009: invoice PDFs were saved as "invoice-<uuid>.pdf" and every receipt
 * of an invoice under the same name, so the second one overwrote the first.
 * The server already names each document (invoice number, receipt number);
 * the browser keeps that name, and falls back to one the caller builds from a
 * readable reference — never from a database id.
 */

/** The file name in a Content-Disposition header, RFC 5987 form first; null when there is none. */
export function filenameFromDisposition(header: string | null | undefined): string | null {
  if (!header) return null;
  const extended = /filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(header);
  if (extended) {
    try {
      return cleanFilename(decodeURIComponent(extended[1].trim()));
    } catch {
      // A malformed escape falls through to the plain form.
    }
  }
  const plain = /filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;]+)/.exec(header);
  const name = plain ? (plain[1] ?? plain[2]) : null;
  return name ? cleanFilename(name.trim()) : null;
}

/** A file name safe on every OS: no path, no reserved characters. */
export function cleanFilename(name: string): string {
  const base = name.split(/[\\/]/).pop() ?? name;
  return base.replace(/[<>:"|?*]+/g, '_').trim();
}

/**
 * Saves a blob under the given name through a temporary link.
 *
 * Every file the portal saves goes through here (scripts/lib/blob-download.test.mjs).
 * Firefox and Safari start reading the file only after `click()` returns: a
 * URL revoked in the same task can leave an empty or failed download there,
 * while Chrome had already read it. The URL is released on the next task, and
 * the link is in the document while it is clicked (older Firefox ignores a
 * click on a detached link).
 */
export function saveBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = cleanFilename(filename);
  a.hidden = true;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 0);
}

/** How long a document opened in a new tab keeps its URL: the viewer reads it after it opens. */
const OPENED_URL_LIFETIME_MS = 60_000;

/**
 * Opens a blob (a PDF to read or print) in a new tab. A browser may refuse a
 * tab opened once the document has arrived from the server rather than
 * straight from the click (Safari's pop-up blocker does). Nothing is saved
 * then: a patient's document is written to disk only when the reader asks
 * (shared/blocked-pdf/blocked-pdf.service.ts offers the save, and is the
 * one caller: scripts/lib/blob-download.test.mjs). Returns whether a tab
 * opened.
 */
export function openBlob(blob: Blob): boolean {
  const url = URL.createObjectURL(blob);
  const tab = window.open(url, '_blank');
  if (!tab) {
    URL.revokeObjectURL(url);
    return false;
  }
  // `noopener` would hide whether the tab opened; the link is cut here instead.
  tab.opener = null;
  setTimeout(() => URL.revokeObjectURL(url), OPENED_URL_LIFETIME_MS);
  return true;
}

/** Saves a downloaded document under the server's name, else the readable fallback. */
export function saveResponse(response: HttpResponse<Blob>, fallback: string): void {
  const name = filenameFromDisposition(response.headers.get('Content-Disposition')) || fallback;
  saveBlob(response.body ?? new Blob(), name);
}
