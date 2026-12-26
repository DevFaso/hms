import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { backgroundRequestOptions } from '../services/ws-transport';
import { AuthService } from '../auth/auth.service';

/**
 * QA D6007 (r94): the register of unresolved urgent alerts admits every doctor's role at the
 * controller, but its service keeps, among the doctors, the médecin-chef of the acting hospital
 * only. That person is named by the hospital's escalation ladder, not by a role, so the portal
 * cannot tell from the token: it asks the server (GET /urgent-alerts/incidents/access) before the
 * menu offers the entry to a doctor. A hospital administrator always reads it and is never asked.
 */
@Injectable({ providedIn: 'root' })
export class UrgentRegisterAccessService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);

  /** The register opens for the caller at the acting hospital. False until the server says so. */
  readonly canRead = signal(false);
  /**
   * The account and hospital the last answer is for; undefined: never asked, or the last read
   * failed. The account is part of the key: another sign-in at the same hospital asks again.
   */
  private askedFor: string | undefined = undefined;

  constructor() {
    // A sign-out forgets the answer: the next account is never offered the previous one's entry.
    const subscription = this.auth.identityEnded$?.subscribe(() => this.reset());
    inject(DestroyRef).onDestroy(() => subscription?.unsubscribe());
  }

  /** Asks once per account and acting hospital; a change of either asks again. */
  load(hospitalId: string | null): void {
    const key = `${this.auth.getSubject?.() ?? ''}|${hospitalId ?? ''}`;
    if (key === this.askedFor) return;
    this.askedFor = key;
    this.canRead.set(false);
    this.http
      .get<{ canRead?: boolean }>('/urgent-alerts/incidents/access', backgroundRequestOptions())
      .subscribe({
        next: (res) => {
          if (this.askedFor === key) this.canRead.set(res?.canRead === true);
        },
        // A failed read hides the entry and is not kept: the next scope change asks again.
        error: () => {
          if (this.askedFor === key) this.askedFor = undefined;
        },
      });
  }

  /** Sign-out: nothing of this account's answer is kept. */
  reset(): void {
    this.askedFor = undefined;
    this.canRead.set(false);
  }
}
