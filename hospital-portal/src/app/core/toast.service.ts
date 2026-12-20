import { DestroyRef, Injectable, inject, signal } from '@angular/core';

import { SessionEndService } from './session-end.service';

export interface ToastMessage {
  id: number;
  type: 'success' | 'error' | 'info' | 'warning';
  message: string;
}

@Injectable({ providedIn: 'root' })
export class ToastService {
  private counter = 0;
  readonly toasts = signal<ToastMessage[]>([]);

  constructor() {
    // Review of #1729: a toast can name a patient (« Fusion confirmée : … »). The
    // list outlives the shell, so a sign-out clears it: the next session's shell
    // never shows the previous one's messages.
    const subscription = inject(SessionEndService).identityEnded$.subscribe(() =>
      this.toasts.set([]),
    );
    inject(DestroyRef).onDestroy(() => subscription.unsubscribe());
  }

  push(type: ToastMessage['type'], message: string, durationMs = 5000): void {
    // QA D995: the error interceptor reports a write's business refusal and the
    // page may report the same reason; the same toast already on screen is not
    // stacked a second time.
    if (this.toasts().some((t) => t.type === type && t.message === message)) return;
    const id = ++this.counter;
    this.toasts.update((list) => [...list, { id, type, message }]);
    setTimeout(() => this.dismiss(id), durationMs);
  }

  dismiss(id: number): void {
    this.toasts.update((list) => list.filter((t) => t.id !== id));
  }

  success(msg: string): void {
    this.push('success', msg);
  }

  error(msg: string): void {
    this.push('error', msg);
  }

  info(msg: string): void {
    this.push('info', msg);
  }

  warning(msg: string): void {
    // Slightly longer than the default: a delivery warning arrives right
    // after a success toast and must outlive it to be read.
    this.push('warning', msg, 8000);
  }
}
