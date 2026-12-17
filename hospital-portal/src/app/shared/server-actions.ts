/**
 * QA R107-07: a row action button is shown only when the server lists the
 * action for that row. « Renvoyer l'activation » and the other assignment
 * buttons used to be shown from the row's own flags (active, verified, own
 * row) and answered 404 on rows the caller may read but not change; the
 * server now computes `availableActions` by the rules its endpoints refuse
 * with (UserRoleHospitalAssignmentServiceImpl#availableActions).
 *
 * `npm run guards` (check-server-action-flags) fails when an admin row
 * action is rendered without this check.
 */

/** The row actions the server may list (AssignmentAction on the server). */
export type ServerRowAction =
  | 'EDIT'
  | 'REGENERATE_CODE'
  | 'RESEND_ACTIVATION'
  | 'REVEAL_CODE'
  | 'DEACTIVATE'
  | 'REACTIVATE'
  | 'DELETE';

export interface ServerActionRow {
  /** Absent when the server computed none for this caller: then no action is offered. */
  availableActions?: readonly ServerRowAction[] | null;
}

/** Whether the server lists `action` for this row; false when it said nothing. */
export function serverAllows(
  row: ServerActionRow | null | undefined,
  action: ServerRowAction,
): boolean {
  return !!row?.availableActions?.includes(action);
}
