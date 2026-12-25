import { DestroyRef, Injectable, inject, signal } from '@angular/core';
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
 * What is said of a save answered when its own handling could not run: how it ended, or `stale` when
 * the form it was sent from was opened again on the same record and typed in before the answer.
 */
export type LateNotice = SaveOutcome | 'stale';

/**
 * Ends a save, for the record still on screen (for another record nothing of it runs):
 *  - `body` is what the save always did: close its dialog, empty its form, say its result, mark the
 *    fields a refusal names. It runs whatever was done with the dialog meanwhile (dismissed, opened
 *    again on the same target), except in the two cases {@link LateAnswers.beginSave} names;
 *  - `onRecord` puts the answer in the row it concerns. It runs first, and also in those two cases,
 *    where the body does not; a save that gives none has the record read again there instead.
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

/** The target of a form that creates: `NEW_TARGET`, or a longer name that starts with it. */
export const NEW_TARGET = 'new';

/**
 * ONE form of a component (a dialog, an inline form, the message box of a detail), for the saves
 * sent from it. It answers two questions when a save ends:
 *  - what the form is open on NOW ({@link target}: the id of the row it edits, {@link NEW_TARGET}
 *    for a creation, `null` when it is closed), read from the component's own state;
 *  - whether it was opened again and typed in since ({@link opened}, called by whatever opens the
 *    form once its fields are filled).
 */
export class FormScope {
  private filled = '';
  private opens = 0;
  /**
   * True once a save of the record this form is open on succeeded while the form, opened again on
   * the values from before that save, had been typed in. Saving it would write those older values
   * back: its submit is refused, with the reason, until it is opened again ({@link LateAnswers.refuses}).
   */
  readonly stale = signal(false);

  constructor(
    readonly target: () => string | null,
    private readonly fields: () => unknown,
  ) {}

  /** The form was opened and its fields are filled: what is typed from here on is the user's. */
  opened(): void {
    this.opens++;
    this.stale.set(false);
    this.filled = JSON.stringify(this.fields() ?? null);
  }

  /** How many times the form was opened. */
  openings(): number {
    return this.opens;
  }

  /** True when the fields are no longer what the form was filled with when it opened. */
  typedIn(): boolean {
    return JSON.stringify(this.fields() ?? null) !== this.filled;
  }
}

/**
 * Review of #1802, for every maternity tab. What a late answer must never do is act on ANOTHER
 * RECORD: another patient, another row. That is the only thing suppressed here (fourth review of
 * #1809: suppressing more, once a dialog had been dismissed, left a form opened again on the same
 * row with its values from before the save and its Save enabled).
 *
 *  1. the REQUEST. A save holds its busy flag from the moment it is sent until ITS answer comes,
 *     success or failure, and nothing else releases it: not a form dismissed, not a form opened
 *     again. One save in flight per form: Escape, reopen, Save never posts the same thing twice. The
 *     one exception is {@link recordChanged}: the forms are then rebuilt for another patient, whose
 *     buttons are not held by the first one's request;
 *  2. the RECORD on screen (a patient, the stay of a card). A save answered once another record is
 *     on screen runs nothing of its own: what it may have changed is read again and it is said in
 *     one sentence with nothing of the record in it. A READ belongs to the record too: it writes
 *     nothing once another is opened, in success as in failure. A list whose selection was emptied
 *     drops its outstanding read ({@link dropRead});
 *  3. for the SAME record a save ends as it always did, whatever was done with its dialog meanwhile:
 *     see {@link beginSave} for the two cases where the dialog now open is not the save's to close.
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
    private readonly say: (notice: LateNotice) => void,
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

  /**
   * One form of the component (a field of it, one per form). `target` says what the form is open on
   * now, `fields` what its fields hold (nothing for a detail or a prompt with no field).
   */
  form(target: () => string | null, fields: () => unknown = () => null): FormScope {
    return new FormScope(target, fields);
  }

  /**
   * True, and says why, when `form` may not be sent: it is stale (see {@link FormScope.stale}). Asked
   * by the submit of every form that edits a row. The button is not disabled for it: a disabled
   * button would not say why.
   */
  refuses(form: FormScope): boolean {
    if (!form.stale()) return false;
    this.say('stale');
    return true;
  }

  /**
   * Another record is opened, or this one closed or opened again. Saves and record reads still on their
   * way are no longer for the screen: nothing of theirs runs on it, and since the forms are now another
   * patient's, their requests no longer hold the buttons.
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
   * `form` is the form the save is sent from (`null` for a save sent from no form: a button of a row
   * or of a card). `reread` reads again what the save may have changed, and is asked of every save
   * (`null` only when the save changes nothing a view shows); it checks for itself what is on screen.
   *
   * When the answer comes:
   *  - another record is on screen (or the view is gone): `reread`, and one sentence;
   *  - the same record: the save's `body` runs, as if the dialog had never been touched. A dialog
   *    dismissed stays dismissed; one opened again on the same target is closed with it. Except:
   *    a. the form is now open on ANOTHER target (another row, a creation for another patient): that
   *       dialog is not this save's. It is left alone; `onRecord` or `reread`, and one sentence;
   *    b. the save succeeded and the form that EDITS A ROW, opened again on that row, was typed in
   *       since. Closing it would discard that typing, so it stays; `onRecord` or `reread`. It holds
   *       the values from before the save: it is marked {@link FormScope.stale} and said so. A form
   *       that CREATES is never in this case: its body always runs, the form emptied and closed.
   *
   * A save that succeeds is also said to the other views of the record it was sent for.
   */
  beginSave(
    busy: BusyFlag,
    form: FormScope | null,
    reread: ((outcome: SaveOutcome) => void) | null,
  ): Settle {
    const opening = this.opening;
    const sentFrom = form?.target() ?? null;
    const sentAt = form?.openings();
    const key = this.watched?.key();
    const request = ++this.requests;
    busy.set(true);
    this.held.set(busy, request);
    return (outcome, body, onRecord) => {
      // The request has its answer: its flag is released, unless a later request holds it now, or
      // the record changed and released it already.
      if (this.held.get(busy) === request) {
        busy.set(false);
        this.held.delete(busy);
      }
      if (this.destroyed || opening !== this.opening) {
        // Another record: nothing of this save's runs on it.
        if (!this.destroyed) reread?.(outcome);
        this.say(outcome);
      } else {
        const openOn = form?.target() ?? null;
        const elsewhere = openOn !== null && openOn !== sentFrom;
        const retyped =
          !!form &&
          outcome !== 'failed' &&
          openOn !== null &&
          openOn === sentFrom &&
          // A creation always ends as it did: its form emptied and closed. Left open with what
          // was sent still in it, it posted the same entry a second time (fifth review of #1809).
          !openOn.startsWith(NEW_TARGET) &&
          form.openings() !== sentAt &&
          form.typedIn();
        if (!elsewhere && !retyped) {
          onRecord?.();
          body();
        } else {
          if (onRecord) onRecord();
          else reread?.(outcome);
          if (retyped) {
            form.stale.set(true);
            this.say('stale');
          } else {
            this.say(outcome);
          }
        }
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
    (notice) => {
      if (notice === 'stale') {
        toast.warning(translate.instant('MATERNITY.LATE_SAVE_FORM_STALE'));
      } else if (notice === 'failed') {
        toast.error(translate.instant('MATERNITY.LATE_SAVE_FAILED'));
      } else if (notice === 'action-needed') {
        toast.warning(translate.instant('MATERNITY.LATE_SAVE_ACTION_NEEDED'));
      } else {
        toast.info(translate.instant('MATERNITY.LATE_SAVE_DONE'));
      }
    },
    inject(MaternityChanges),
    watched,
  );
}
