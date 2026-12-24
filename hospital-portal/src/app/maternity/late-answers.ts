import { DestroyRef, Injectable, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';

/**
 * How a save ended:
 *  - `saved`: it is done;
 *  - `action-needed`: it is done and its answer asks for something now (an urgent alert, a result to act on);
 *  - `failed`: it was not saved.
 */
export type SaveOutcome = 'saved' | 'action-needed' | 'failed';

/** What a save holds while it is on its way: a busy signal, or anything set the same way. */
export interface BusyFlag {
  set(busy: boolean): void;
}

/**
 * Ends a save. Two things follow a save, and they do not depend on the same thing:
 *  - `body` is for the FORM the save was sent from (close it, empty it, mark its fields, say its
 *    result): it runs only while that form is still the one open;
 *  - `onRecord` is for the RECORD the save changed (put the answer in the row it concerns): it runs
 *    whenever that record is still the one on screen, the form dismissed or not. A save that gives
 *    none has the record read again instead (the `reread` of {@link LateAnswers.beginSave}).
 */
export type Settle = (outcome: SaveOutcome, body: () => void, onRecord?: () => void) => void;

/** True while the read it was given for is still the one whose answer is wanted. */
export type StillCurrent = () => boolean;

/** A save that succeeded, said to every view of the maternity screens. */
interface SavedChange {
  /** What it changed: the record the save was sent for. */
  readonly key: string;
  readonly source: LateAnswers;
  /** The view that sent it was still there when it ended, and saw to its own screen. */
  readonly seenBySource: boolean;
}

/**
 * Review of #1809: the saves that succeeded, by the record they changed. A view may be closed and
 * opened again while its save is on its way (a card of the labour screen left and come back to): the
 * view that sent the save is gone and refreshes nothing, and the one opened since read the record as
 * it was BEFORE the save, so an admission already made was still offered. Every successful save is
 * said here, and whichever view shows that record now reads it again.
 */
@Injectable({ providedIn: 'root' })
export class MaternityChanges {
  private readonly listeners = new Set<(change: SavedChange) => void>();

  publish(change: SavedChange): void {
    for (const listener of [...this.listeners]) listener(change);
  }

  /** Listens until the function returned is called. */
  listen(listener: (change: SavedChange) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }
}

/** The record a view shows, for the saves that change it. */
export interface WatchedRecord {
  /** Names the record now on screen (the same name in every view of it), or nothing when none is. */
  readonly key: () => string | null | undefined;
  /** Reads that record again. */
  readonly reread: () => void;
}

/**
 * Review of #1802, for every maternity tab: an answer that comes late never touches what the clinician
 * sees or types now. A save or a read sent for one record (a patient, an order, a plan) may be answered
 * after another was opened, after the same one was opened again, or after the tab was left. Then:
 *  - a save runs nothing of its callback: no form is closed or emptied, no field is marked with the other
 *    record's refusal, no alert or name of it is shown. One sentence says how it ended, with nothing of
 *    the record in it, as a warning when its answer asks for something now;
 *  - a read writes nothing, in success as in failure.
 *
 * Every `.subscribe(` of a maternity tab goes through {@link beginSave}, {@link beginRead} or
 * {@link beginSharedRead}; scripts/maternity-late-answers.test.mjs holds the source to it.
 */
export class LateAnswers {
  private destroyed = false;
  /** Counts the records opened: a save or a read belongs to the opening it was sent in. */
  private opening = 0;
  /** Counts the forms opened and closed: a save belongs to the form it was sent from. */
  private draft = 0;
  /** The latest read asked for, by kind. */
  private readonly asked = new Map<string, number>();
  /** The busy flags held by saves of the record now open. */
  private readonly held = new Set<BusyFlag>();

  constructor(
    destroyRef: DestroyRef,
    private readonly say: (outcome: SaveOutcome) => void,
    private readonly changes?: MaternityChanges,
    private readonly watched?: WatchedRecord,
  ) {
    // A save of this record that ended in a view that is gone, or in another view: read it again.
    const stop = changes?.listen((change) => {
      if (this.destroyed || !watched) return;
      if (change.source === this && change.seenBySource) return;
      if (change.key === watched.key()) watched.reread();
    });
    destroyRef.onDestroy(() => {
      this.destroyed = true;
      stop?.();
    });
  }

  /**
   * Another record is opened, or this one closed or opened again. Saves and record reads still on their
   * way are no longer for the screen, and they no longer hold the buttons.
   */
  recordChanged(): void {
    this.opening++;
    this.draftChanged();
  }

  /**
   * A form (a dialog) is opened or closed, on the same record. A save still on its way was sent from the
   * form that was there before: it closes, empties and marks nothing of the one opened since, and no
   * longer holds its buttons. The reads of the record stay wanted.
   */
  draftChanged(): void {
    this.draft++;
    for (const busy of this.held) busy.set(false);
    this.held.clear();
  }

  /**
   * Starts a save and holds `busy` for it. Both callbacks of the save go through the function returned.
   *
   * `reread` reads again what the save may have changed, and is asked of every save (`null` only when
   * the save changes nothing a view shows). It runs when the save's own callbacks did not see to the
   * screen: the form was dismissed (its `body` does not run) and the save gave no `onRecord`, or
   * another record was opened in the same view. It checks for itself what is on screen by then.
   *
   * A save that succeeds is also said to the other views of the record it was sent for.
   */
  beginSave(busy: BusyFlag, reread: (() => void) | null): Settle {
    const opening = this.opening;
    const draft = this.draft;
    const key = this.watched?.key();
    busy.set(true);
    this.held.add(busy);
    return (outcome, body, onRecord) => {
      const sameRecord = !this.destroyed && opening === this.opening;
      if (sameRecord && draft === this.draft) {
        // A flag taken over by a save of a later form is not this save's to release; here it is.
        busy.set(false);
        this.held.delete(busy);
        onRecord?.();
        body();
      } else {
        // The form is no longer the one the save was sent from: nothing of a form is touched. The
        // record still on screen is brought up to date all the same.
        if (sameRecord && onRecord) onRecord();
        else if (!this.destroyed) reread?.();
        this.say(outcome);
      }
      if (outcome !== 'failed' && key) {
        this.changes?.publish({ key, source: this, seenBySource: !this.destroyed });
      }
    };
  }

  /**
   * Starts a read of the record now open. Its answer is wanted only while that record is still the one
   * open and no later read of the same `kind` was asked for: a read from the FIRST opening of a record
   * opened again (A → B → A) is dropped, which asking « is A on screen? » let through.
   */
  beginRead(kind: string): StillCurrent {
    const opening = this.opening;
    const asked = this.ask(kind);
    return () => !this.destroyed && opening === this.opening && asked === this.asked.get(kind);
  }

  /**
   * Starts a read that belongs to no single record (a list, a count, a directory). Its answer is wanted
   * while the tab is there and no later read of the same `kind` was asked for: the list asked for under
   * one filter never replaces the list of the filter chosen after it.
   */
  beginSharedRead(kind: string): StillCurrent {
    const asked = this.ask(kind);
    return () => !this.destroyed && asked === this.asked.get(kind);
  }

  private ask(kind: string): number {
    const asked = (this.asked.get(kind) ?? 0) + 1;
    this.asked.set(kind, asked);
    return asked;
  }
}

/** True when what a save answered asks something of the clinician now: an urgent alert. */
export function hasUrgentAlert(
  alerts: readonly { severity?: string | null }[] | null | undefined,
): boolean {
  return (alerts ?? []).some((alert) => alert.severity === 'URGENT');
}

/**
 * The late answers of one tab (call it in a field initialiser). A save answered late is said in one
 * sentence that names no patient and no clinical detail.
 */
export function injectLateAnswers(watched?: WatchedRecord): LateAnswers {
  const toast = inject(ToastService);
  const translate = inject(TranslateService);
  return new LateAnswers(
    inject(DestroyRef),
    (outcome) => {
      if (outcome === 'failed') {
        toast.error(translate.instant('MATERNITY.LATE_SAVE_FAILED'));
      } else if (outcome === 'action-needed') {
        toast.warning(translate.instant('MATERNITY.LATE_SAVE_ACTION_NEEDED'));
      } else {
        toast.info(translate.instant('MATERNITY.LATE_SAVE_DONE'));
      }
    },
    inject(MaternityChanges),
    watched,
  );
}
