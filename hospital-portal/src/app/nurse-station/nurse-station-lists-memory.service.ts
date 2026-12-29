import { Injectable, inject } from '@angular/core';

import { SessionEndService } from '../core/session-end.service';
import type { NurseVitalTask, NurseWorkboardPatient } from '../services/nurse-task.service';

/** The two lists a set of vital signs is recorded from, as the server last answered them. */
export interface NurseStationLists {
  hospitalId: string | null;
  mode: string;
  vitals: NurseVitalTask[] | null;
  vitalsAnsweredAt: Date | null;
  workboard: NurseWorkboardPatient[] | null;
  boardAnsweredAt: Date | null;
}

/**
 * QA OFF-03: with no connection, leaving the nurse station and coming back lost the vitals-due
 * list and the patient board, and with them the only way to record a set until the connection
 * returned. The last answers are kept here, in the memory of the page only (never in the
 * browser's storage), for the session that read them: they go at the end of the session, and a
 * reload starts with none.
 */
@Injectable({ providedIn: 'root' })
export class NurseStationListsMemory {
  private lists: NurseStationLists | null = null;

  constructor() {
    inject(SessionEndService).identityEnded$.subscribe(() => (this.lists = null));
  }

  /** The lists kept for this hospital, if any. */
  of(hospitalId: string | null): NurseStationLists | null {
    return this.lists?.hospitalId === hospitalId ? this.lists : null;
  }

  /** One of the two lists was answered for `mode`: lists of another filter or hospital go. */
  remember(
    hospitalId: string | null,
    mode: string,
    answered: Partial<Omit<NurseStationLists, 'hospitalId' | 'mode'>>,
  ): void {
    const same = this.lists?.hospitalId === hospitalId && this.lists.mode === mode;
    const base: NurseStationLists =
      same && this.lists
        ? this.lists
        : {
            hospitalId,
            mode,
            vitals: null,
            vitalsAnsweredAt: null,
            workboard: null,
            boardAnsweredAt: null,
          };
    this.lists = { ...base, ...answered };
  }
}
