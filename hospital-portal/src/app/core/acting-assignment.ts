import { Assignment } from '../services/profile.service';

function bareRole(code: string | null | undefined): string {
  return (code ?? '').replace(/^ROLE_/i, '').toUpperCase();
}

/**
 * The caller's own assignment a write at `hospitalId` is made under.
 *
 * Review of #1837 (QA r118, Y-1): pages kept « the first active row » of
 * `GET /me/assignments`. For somebody working at two hospitals that is
 * whichever hospital the list starts with, so a write at the other hospital
 * named an assignment of the wrong one and the server refused it.
 *
 * The answer is an active assignment at that hospital, in the session's role
 * when several are held there; failing that a global one (no hospital, as a
 * super-admin holds). Never an assignment at another hospital. With no
 * hospital in scope: the role's, else the first active one.
 */
export function actingAssignment(
  assignments: Assignment[] | null | undefined,
  hospitalId: string | null,
  role: string | null,
): Assignment | null {
  const active = (assignments ?? []).filter((a) => a.active && !!a.id);
  const wanted = bareRole(role);
  const inRole = (list: Assignment[]): Assignment | null =>
    (wanted ? list.find((a) => bareRole(a.roleCode) === wanted) : undefined) ?? list[0] ?? null;
  if (!hospitalId) return inRole(active);
  return (
    inRole(active.filter((a) => a.hospitalId === hospitalId)) ??
    inRole(active.filter((a) => !a.hospitalId))
  );
}
