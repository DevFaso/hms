/**
 * QA r121 S-1: which failed read really means "this record is not here".
 *
 * Only the server's own 404 says so. A dropped connection (status 0), a timeout, a 5xx or a refusal
 * says nothing about the record: a screen that answers them with "not found", "not registered" or
 * "create it" sends staff to register a patient who is already registered. Every load handler that
 * presents an absence asks this first, and shows a "could not load, try again" state otherwise
 * (guard: scripts/check-load-error-absence.mjs).
 */
export function isRecordAbsent(error: unknown): boolean {
  return (error as { status?: unknown } | null)?.status === 404;
}
