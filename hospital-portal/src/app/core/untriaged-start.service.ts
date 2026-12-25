import { Injectable, inject } from '@angular/core';

import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { startSkipsTriage } from './encounter-start';

/**
 * QA r118 (M-4): a clinician may start the visit of a patient who is here and
 * has not been triaged (a walk-in seen straight away, a clinic with no triage
 * nurse on duty). Starting it records no triage, so they are told and asked
 * once before it starts; a triaged visit starts at once, as before.
 */
@Injectable({ providedIn: 'root' })
export class UntriagedStartService {
  private readonly confirm = inject(ConfirmService);

  /**
   * Runs `start` at once for a triaged visit; for one that would skip its
   * triage, only after the clinician confirmed it.
   */
  start(status: string | null | undefined, start: () => void): void {
    if (!startSkipsTriage(status)) {
      start();
      return;
    }
    void this.confirm
      .ask({
        titleKey: 'ENCOUNTERS.START_UNTRIAGED_TITLE',
        messageKey: 'ENCOUNTERS.START_UNTRIAGED_MESSAGE',
        confirmKey: 'ENCOUNTERS.START_UNTRIAGED_CONFIRM',
        tone: 'primary',
      })
      .then((confirmed) => {
        if (confirmed) start();
      });
  }
}
