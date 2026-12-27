import { InjectionToken } from '@angular/core';

/**
 * Owner decision 2026-12-26: « Schedule purge » is hidden for now, for a hospital and for an
 * organisation. A scheduled purge deletes nothing yet (no job erases a facility's data), so
 * the button is not offered: it would promise a deletion that does not happen. The server
 * refuses the request as well (`hms.purge-scheduling.enabled`, off by default) and answers
 * `canSchedulePurge: false`.
 *
 * <p>This is the one portal switch: set it to `true` (together with the server's) once a purge
 * really deletes. Everything else of the lifecycle stays: Suspend, Archive, Restore, the
 * states and their labels, and « Cancel purge » for a facility whose purge is already scheduled.
 */
export const PURGE_SCHEDULING_UI_AVAILABLE = false;

/** {@link PURGE_SCHEDULING_UI_AVAILABLE} as the app reads it (a spec provides its own value). */
export const PURGE_SCHEDULING_UI = new InjectionToken<boolean>('PURGE_SCHEDULING_UI', {
  providedIn: 'root',
  factory: () => PURGE_SCHEDULING_UI_AVAILABLE,
});
