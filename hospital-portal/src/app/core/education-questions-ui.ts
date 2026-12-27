import { InjectionToken } from '@angular/core';

/**
 * Owner decision 2026-12-26: a patient's « Ask a question » on the education page (with its
 * « This is urgent » box) is hidden for now. A saved question reaches nobody: no notification
 * and no in-basket item, urgent or not. Telling a patient « your question was sent to your care
 * team » would be false, and dangerous for an urgent one. The server refuses a new question as
 * well (`hms.patient-education.questions-enabled`, off by default), because the installed
 * mobile apps keep posting.
 *
 * <p>This is the one portal switch: set it to `true` (together with the server's) once a
 * question really reaches staff. The questions a patient already saved stay readable.
 */
export const EDUCATION_QUESTIONS_UI_AVAILABLE = false;

/** {@link EDUCATION_QUESTIONS_UI_AVAILABLE} as the app reads it (a spec provides its own value). */
export const EDUCATION_QUESTIONS_UI = new InjectionToken<boolean>('EDUCATION_QUESTIONS_UI', {
  providedIn: 'root',
  factory: () => EDUCATION_QUESTIONS_UI_AVAILABLE,
});
