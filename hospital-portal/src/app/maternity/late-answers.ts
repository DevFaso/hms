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
 *    An `onRecord` therefore does ALL the record needs, a read of it included: the body may not run.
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
  /**
   * True when the view also shows something a save of ANOTHER record changes (a list every record of
   * its kind belongs to), given the name of the record saved.
   */
  readonly concerns?: (key: string) => boolean;
  /** Reads again what the view shows. */
  readonly reread: () => void;
}

/**
 * The draft of ONE form (a dialog, an inline form, the message box of a detail). It changes each time
 * the form is opened, closed, or turned to another patient or record: a save sent from the form as it
 * was before is then no longer this form's, and its `body` does not run. Each form of a component has
 * its own, so that opening one form never detaches the save of another.
 */
export class DraftScope {
  private generation = 0;

  /** The form was opened, closed, or turned to another patient or record. */
  changed(): void {
    this.generation++;
  }

  /** True while the form is still the draft it was when this was asked for. */
  still(): StillCurrent {
    const generation = this.generation;
    return () => generation === this.generation;
  }
}

/**
 * Review of #1802, for every maternity tab: an answer that comes late never touches what the clinician
 * sees or types now. Three things are kept apart (review of #1809), each with its own lifetime:
 *
 *  1. the REQUEST. A save holds its busy flag from the moment it is sent until ITS answer comes,
 *     success or failure, and nothing else releases it: not a form dismissed, not a form opened
 *     again. One save in flight per form: its submit stays disabled across a close and a reopen, so
 *     Escape, reopen, Save never posts the same thing twice. The one exception is {@link recordChanged}:
 *     the forms are then rebuilt for another patient, whose buttons are not held by the first one's
 *     request;
 *  2. the RECORD on screen (a patient, the stay of a card). It decides whether what a save changed is
 *     put on screen (`onRecord`, or the record read again) or only said in one sentence, and it is what
 *     a READ belongs to: a read sent for one record writes nothing once another is opened, in success
 *     as in failure. A list whose selection was emptied drops its outstanding read ({@link dropRead});
 *  3. the DRAFT of each form ({@link DraftScope}). It decides whether the form's own handling runs
 *     (`body`: close it, empty it, mark its fields, say its result).
 *
 * A save answered when its form is no longer the one it was sent from is said in one sentence with
 * nothing of the record in it, as a warning when its answer asks for something now.
 *
 * Every `.subscribe(` of the maternity folder goes through {@link beginSave}, {@link beginRead} or
 * {@link beginSharedRead}; scripts/maternity-late-answers.test.mjs holds the source to it.
 */
export class LateAnswers {
  private destroyed = false;
  /** Counts the records opened: a save or a read belongs to the opening it was sent in. */
  private opening = 0;
  /** The latest read asked for, by kind. */
  private readonly asked = new Map<string, number>();
  /** The busy flags held, each by the request that took it last. */
  private readonly held = new Map<BusyFlag, number>();
  private requests = 0;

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
      if (change.key === watched.key() || watched.concerns?.(change.key)) watched.reread();
    });
    destroyRef.onDestroy(() => {
      this.destroyed = true;
      stop?.();
    });
  }

  /** The draft of one form of the component (a field of it, one per form). */
  draft(): DraftScope {
    return new DraftScope();
  }

  /**
   * Another record is opened, or this one closed or opened again. Saves and record reads still on their
   * way are no longer for the screen: no form handling of theirs runs, whatever the form, and since the
   * forms are now another patient's, their requests no longer hold the buttons.
   */
  recordChanged(): void {
    this.opening++;
    for (const busy of this.held.keys()) busy.set(false);
    this.held.clear();
  }

  /**
   * Starts a save and holds `busy` for it until its answer comes. Both callbacks of the save go through
   * the function returned.
   *
   * `draft` is the form the save is sent from (`null` for a save sent from no form: a button of a row
   * or of a card). `reread` reads again what the save may have changed, and is asked of every save
   * (`null` only when the save changes nothing a view shows). It runs when the save's own callbacks did
   * not see to the screen: the form is no longer the one it was sent from (its `body` does not run)
   * and the save gave no `onRecord`, or another record was opened in the same view. It checks for
   * itself what is on screen by then.
   *
   * A save that succeeds is also said to the other views of the record it was sent for.
   */
  beginSave(
    busy: BusyFlag,
    draft: DraftScope | null,
    reread: ((outcome: SaveOutcome) => void) | null,
  ): Settle {
    const opening = this.opening;
    const sameDraft = draft?.still() ?? (() => true);
    const key = this.watched?.key();
    const request = ++this.requests;
    busy.set(true);
    this.held.set(busy, request);
    return (outcome, body, onRecord) => {
      // 1. The request has its answer: its flag is released, unless a later request holds it now, or
      // the record changed and released it already.
      if (this.held.get(busy) === request) {
        busy.set(false);
        this.held.delete(busy);
      }
      // 2. The record: what the save changed is shown while that record is still on screen.
      const sameRecord = !this.destroyed && opening === this.opening;
      // 3. The draft: the form's own handling, only for the form as it was sent.
      if (sameRecord && sameDraft()) {
        onRecord?.();
        body();
      } else {
        if (sameRecord && onRecord) onRecord();
        else if (!this.destroyed) reread?.(outcome);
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

  /**
   * Review of #1809: what the reads of `kind` were asked for is no longer chosen (the patient of a
   * list was cleared, a selection emptied) and nothing is read in its place. A read still on its way
   * is dropped: its answer would fill the list emptied since with the earlier selection's rows.
   */
  dropRead(kind: string): void {
    this.ask(kind);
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
