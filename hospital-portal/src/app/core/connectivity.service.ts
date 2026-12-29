import { DestroyRef, Injectable, Injector, inject, signal } from '@angular/core';
import { DOCUMENT } from '@angular/common';
import { HttpClient, HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Observable, catchError, map, of } from 'rxjs';

import { environment } from '../../environments/environment';
import { BACKGROUND_REQUEST } from '../services/ws-transport';
import { API_REACHABILITY_PROBE } from './api-request-timeout';

/**
 * - `online`: the last request reached the server (or nothing failed yet);
 * - `offline`: the device says it has no network;
 * - `unreachable`: the device says it is online, but a request never reached
 *   the server (a phone with signal and no data, a dropped Wi-Fi).
 */
export type ConnectivityState = 'online' | 'offline' | 'unreachable';

/**
 * QA D2352 (r63): when the connection dropped, a page failed with nothing on
 * screen, or a read quietly showed "nothing to show". The state here is fed
 * by the browser's online/offline events and by every request's outcome
 * (connectivityInterceptor), and the banner in AppComponent says it in the
 * reader's language with a retry.
 */
@Injectable({ providedIn: 'root' })
export class ConnectivityService {
  private readonly win = inject(DOCUMENT).defaultView;
  readonly state = signal<ConnectivityState>(
    this.win?.navigator.onLine === false ? 'offline' : 'online',
  );
  /** Set when the connection comes back, cleared by the banner after it has said so. */
  readonly restored = signal(false);
  /**
   * QA OFF-05: a window that says the state of the connection itself is open (the sets waiting on
   * this device). The banner stands aside: on a phone it lay over that window's own buttons.
   */
  readonly saidElsewhere = signal(false);
  /** Counts the answers received from the server, whatever their status. */
  private answers = 0;
  /** Looked up when a question is asked: the HTTP client is built on this service's interceptor. */
  private readonly injector = inject(Injector);

  constructor() {
    const win = this.win;
    if (!win) return;
    const offline = (): void => this.state.set('offline');
    const online = (): void => this.markOnline();
    win.addEventListener('offline', offline);
    win.addEventListener('online', online);
    inject(DestroyRef).onDestroy(() => {
      win.removeEventListener('offline', offline);
      win.removeEventListener('online', online);
    });
  }

  /** A request never reached the server (HTTP status 0). */
  noteNetworkFailure(): void {
    this.state.set(this.win?.navigator.onLine === false ? 'offline' : 'unreachable');
  }

  /** A request got an answer from the server, whatever its status. */
  noteResponse(): void {
    this.answers++;
    this.markOnline();
  }

  /** Taken when a request starts: handed back to {@link noteTimeout} if it runs out of time. */
  answersSoFar(): number {
    return this.answers;
  }

  /**
   * QA OFF-02: a request ran out of time (a Wi-Fi that is connected with nothing behind it does
   * not fail a request, it lets it hang). When no request at all was answered while this one
   * waited, the server cannot be reached: said as such, and true is returned. When another request
   * was answered meanwhile the server is there and this one request was slow: nothing changes.
   */
  noteTimeout(answersAtStart: number): boolean {
    if (this.answers !== answersAtStart) return false;
    this.noteNetworkFailure();
    return true;
  }

  /**
   * Asks the server one small thing. True when it answered, whatever the status (the answer
   * itself marks the connection as back, through the interceptor); false when nothing came.
   */
  probe(): Observable<boolean> {
    return this.injector
      .get(HttpClient)
      .get<void>(`${environment.apiBase}/auth/csrf-token`, {
        context: new HttpContext().set(API_REACHABILITY_PROBE, true).set(BACKGROUND_REQUEST, true),
      })
      .pipe(
        map(() => true),
        catchError((error: unknown) =>
          of(
            error instanceof HttpErrorResponse &&
              error.status !== 0 &&
              (error.error as { code?: string } | null)?.code !== 'REQUEST_TIMEOUT',
          ),
        ),
      );
  }

  private markOnline(): void {
    if (this.state() === 'online') return;
    this.state.set('online');
    this.restored.set(true);
  }
}
