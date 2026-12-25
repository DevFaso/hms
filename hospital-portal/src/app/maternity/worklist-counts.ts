import { DestroyRef, inject, signal } from '@angular/core';
import { defer, Observable, Subscription } from 'rxjs';
import { LateAnswers } from './late-answers';

/** Independent counts: failures are unknown, never an empty worklist. */
export function worklistCounts<K extends string>() {
  const values = signal<Partial<Record<K, number | null>>>({});
  let pending = new Subscription();
  const owner = inject(DestroyRef);
  // Counts are reads, and only reads: the latest set asked for is the one shown (see LateAnswers).
  const late = new LateAnswers(owner, () => undefined);
  owner.onDestroy(() => pending.unsubscribe());
  return {
    values: values.asReadonly(),
    load(requests: Partial<Record<K, () => Observable<number>>>): void {
      if (owner.destroyed) return;
      const current = late.beginSharedRead('counts');
      pending.unsubscribe();
      pending = new Subscription();
      values.set({});
      for (const key of Object.keys(requests) as K[]) {
        const request = requests[key];
        if (!request) continue;
        pending.add(
          defer(request).subscribe({
            next: (count) => {
              if (!current()) return;
              const valid = count !== null && Number.isInteger(count) && count >= 0;
              values.update((previous) => ({ ...previous, [key]: valid ? count : null }));
            },
            error: () => {
              if (!current()) return;
              values.update((previous) => ({ ...previous, [key]: null }));
            },
          }),
        );
      }
    },
  };
}
