/**
 * QA D6310 (r94): whether the suspension a tenant's lifecycle record carries is the CURRENT one. The server keeps
 * `suspendedAt` and `suspensionReason` after a restore, so an organisation shown « ACTIF » also read « Suspendu le
 * 28 nov. 2026 » and its reason, with nothing saying the suspension had been lifted. A suspension is current only
 * while the state is SUSPENDED; otherwise those fields are history and are labelled as such. The organisation and
 * the hospital lifecycle panels both read this.
 */
export function suspensionIsCurrent(state: string | null | undefined): boolean {
  return state === 'SUSPENDED';
}
