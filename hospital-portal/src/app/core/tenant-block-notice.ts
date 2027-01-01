import { HttpErrorResponse } from '@angular/common/http';

/**
 * QA PC-2 (r123): what the server's 423 says when the caller's facility is not
 * active on the platform. Until this was read, a signed-in member of staff of a
 * suspended facility was sent to the sign-in page without a word, and a new
 * sign-in opened a dashboard whose every call was refused.
 *
 * `HOSPITAL_SUSPENDED` names the caller's own suspended facility and, when the
 * person who suspended it wrote one, the reason (the suspension window says the
 * staff are shown it). `TENANT_BLOCKED` is any other block: nothing is named.
 *
 * The server refuses every request of the account while one of its facilities
 * is suspended, the other facilities included, so the notice ends the session:
 * there is nothing the account can open.
 */
export interface TenantBlockNotice {
  code: 'HOSPITAL_SUSPENDED' | 'TENANT_BLOCKED';
  facilityName: string | null;
  reason: string | null;
}

/** The body's `error` on the lifecycle gate's 423 (HospitalScopeResponses.writeTenantBlocked). */
const TENANT_BLOCKED_ERROR = 'tenant_blocked';

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

/**
 * The notice of a tenant-lifecycle refusal, or null for any other error. The
 * sign-in's own 423 (an account locked after wrong passwords) is not one: it
 * has no `tenant_blocked` marker.
 */
export function tenantBlockOf(error: unknown): TenantBlockNotice | null {
  if (!(error instanceof HttpErrorResponse) || error.status !== 423) return null;
  const body = error.error as Record<string, unknown> | null;
  const marked =
    (!!body && typeof body === 'object' && body['error'] === TENANT_BLOCKED_ERROR) ||
    error.headers?.get('X-Block-Reason') === 'tenant-lifecycle';
  if (!marked) return null;
  const facilityName = body && typeof body === 'object' ? text(body['facilityName']) : null;
  const suspended =
    !!body && typeof body === 'object' && body['code'] === 'HOSPITAL_SUSPENDED' && !!facilityName;
  return suspended
    ? { code: 'HOSPITAL_SUSPENDED', facilityName, reason: text(body['reason']) }
    : { code: 'TENANT_BLOCKED', facilityName: null, reason: null };
}

/**
 * Kept in memory only, never in web storage: the sign-in page reads it after
 * the session ended, and a reload forgets it. It holds a facility's name and
 * an administrator's sentence, nothing of a patient.
 */
let pending: TenantBlockNotice | null = null;

export function rememberTenantBlock(notice: TenantBlockNotice): void {
  pending = notice;
}

/** The notice the sign-in page shows; it stays until the next sign-in is sent. */
export function pendingTenantBlock(): TenantBlockNotice | null {
  return pending;
}

export function clearTenantBlock(): void {
  pending = null;
}

/** The translation key and its parameters for a notice. */
export function tenantBlockMessage(notice: TenantBlockNotice): {
  key: string;
  params: Record<string, string>;
} {
  if (notice.code !== 'HOSPITAL_SUSPENDED' || !notice.facilityName) {
    return { key: 'LOGIN.TENANT_BLOCKED', params: {} };
  }
  return notice.reason
    ? {
        key: 'LOGIN.FACILITY_SUSPENDED_REASON',
        params: { facility: notice.facilityName, reason: notice.reason },
      }
    : { key: 'LOGIN.FACILITY_SUSPENDED', params: { facility: notice.facilityName } };
}
