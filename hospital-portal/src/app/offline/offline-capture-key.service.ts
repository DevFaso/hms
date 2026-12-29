import { HttpClient, HttpContext } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';

import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionEndService } from '../core/session-end.service';
import { BACKGROUND_REQUEST } from '../services/ws-transport';
import { captureOwner, importCaptureKey, offlineCryptoAvailable } from './offline-crypto';

/** The roles that record vital signs at the nurse station (the server's own list). */
export const OFFLINE_CAPTURE_ROLES: readonly string[] = [
  'ROLE_NURSE',
  'ROLE_MIDWIFE',
  'ROLE_DOCTOR',
];

/** What the signed-in account needs to read and write its own waiting sets. */
export interface CaptureSession {
  /** The account's opaque name on this device. */
  owner: string;
  /** The account's key: in memory only, not extractable. */
  key: CryptoKey;
}

/**
 * Offline phase 1: the signed-in account's key for what this device keeps while it waits.
 *
 * The server holds the key and hands it to the account's own session; here it lives in memory and
 * goes at the end of the session (a sign-out, a session the server ended, a support session). What
 * the device stored stays unreadable until the same account signs in again and is handed its key.
 */
@Injectable({ providedIn: 'root' })
export class OfflineCaptureKeyService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly roleContext = inject(RoleContextService);

  /** The key is in memory: the waiting sets of this account can be read and written. */
  readonly ready = signal(false);

  private session: CaptureSession | null = null;
  private loading: Promise<CaptureSession | null> | null = null;
  /** Raised when the person on screen changes: an answer still on its way is then nobody's. */
  private generation = 0;

  constructor() {
    inject(SessionEndService).identityEnded$.subscribe(() => this.forget());
  }

  /** The key in memory, or null. */
  current(): CaptureSession | null {
    return this.session;
  }

  /** Whether the account on screen records vital signs, in a browser that can protect them. */
  eligible(): boolean {
    return (
      offlineCryptoAvailable() &&
      !!this.auth.getUserProfile()?.id &&
      this.roleContext.activeRoles.some((role) => OFFLINE_CAPTURE_ROLES.includes(role))
    );
  }

  /**
   * Asks the server for the key when the account is eligible and the key is not in memory yet.
   * Resolves null when it cannot be had (not eligible, no connection, refused): offline capture
   * is then not offered, and nothing is stored.
   */
  ensure(): Promise<CaptureSession | null> {
    if (this.session) return Promise.resolve(this.session);
    if (!this.eligible()) return Promise.resolve(null);
    this.loading ??= this.load().finally(() => (this.loading = null));
    return this.loading;
  }

  private async load(): Promise<CaptureSession | null> {
    const generation = this.generation;
    const userId = this.auth.getUserProfile()?.id;
    if (!userId) return null;
    try {
      const answer = await firstValueFrom(
        this.http.get<{ key?: string }>('/me/offline-capture-key', {
          context: new HttpContext().set(BACKGROUND_REQUEST, true),
        }),
      );
      if (!answer?.key) return null;
      const [key, owner] = await Promise.all([importCaptureKey(answer.key), captureOwner(userId)]);
      // The person on screen changed while the server answered: the key is not theirs.
      if (generation !== this.generation) return null;
      this.session = { owner, key };
      this.ready.set(true);
      return this.session;
    } catch {
      return null;
    }
  }

  private forget(): void {
    this.generation++;
    this.session = null;
    this.ready.set(false);
  }
}
