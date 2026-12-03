/**
 * Review of #1417 (r82 F2): the server refuses a reason it judges too short on the reason's own request field
 * (`clinical.override.reasonMin`: « Indiquez un motif contenant au moins 10 caractères hors espaces. »). A dialog
 * that sent the reason keeps itself open on that refusal, with the typed reason, and shows the message under the
 * reason (`<app-reason-dialog [error]>`), instead of closing on a toast and losing what was typed.
 *
 * @returns the server's message when `err` is a 400 refusal on `field`, else `null`
 */
export function reasonFieldRefusal(err: unknown, field: string): string | null {
  const status = (err as { status?: unknown } | null)?.status;
  if (status !== 400) return null;
  const body = (err as { error?: unknown }).error as
    | { field?: unknown; fieldErrors?: Record<string, unknown> | null; message?: unknown }
    | null
    | undefined;
  if (!body || typeof body !== 'object') return null;
  const onField = body.fieldErrors?.[field];
  if (typeof onField === 'string' && onField.trim()) return onField.trim();
  if (body.field === field && typeof body.message === 'string' && body.message.trim()) {
    return body.message.trim();
  }
  return null;
}
