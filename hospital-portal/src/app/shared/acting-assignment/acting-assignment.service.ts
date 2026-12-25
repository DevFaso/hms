import { DestroyRef, Injectable, inject } from '@angular/core';
import { Observable, Subscription, map } from 'rxjs';

import { Assignment, ProfileService } from '../../services/profile.service';

/**
 * R118 M-1: the role assignment a clinical write is sent with (a lab order, a lab result, a
 * discharge summary). Each form read `GET /me/assignments` once when its page opened and kept
 * whatever came back: one failed read, or a form opened before the answer arrived, left the form
 * with no assignment until the page was reloaded (« L'ID de l'affectation est obligatoire », and
 * the typed form was lost with the reload).
 *
 * Every form asks here instead (scripts/lib/acting-assignment.test.mjs). A failure is never
 * remembered: a submit that finds no assignment reads again at once, and an answer that arrives
 * late is handed to the form already open. No automatic retry (the portal's retry policy,
 * scripts/lib/api-request-deadline.test.mjs): the read is asked again by the user's next submit.
 * The assignment is the caller's active one AT the hospital the form writes at, so a clinician
 * who works at two hospitals never sends the other hospital's.
 */
@Injectable({ providedIn: 'root' })
export class ActingAssignmentService {
  private readonly profile = inject(ProfileService);

  /**
   * The id of the assignment to write with at `hospitalId`, or null when the caller holds none.
   * One read per subscription: subscribe again to read again.
   */
  idFor(hospitalId: string | null | undefined, atHospitalOnly = false): Observable<string | null> {
    const pick = atHospitalOnly ? pickAssignmentAtHospital : pickActingAssignment;
    return this.profile
      .getAssignments()
      .pipe(map((assignments) => pick(assignments, hospitalId)?.id ?? null));
  }

  /**
   * A form's own reader, for the life of its component. Call from a field initializer (it stops
   * with the component). `hospitalId` is asked at each read; `onLoaded` runs when an id arrives,
   * so a form already open takes it. `atHospitalOnly` is for a write whose assignment decides the
   * hospital of what is saved (the lab test catalogue): only an assignment AT the hospital counts,
   * never a platform role's hospital-less one.
   */
  reader(
    hospitalId: () => string | null | undefined,
    onLoaded?: (id: string) => void,
    atHospitalOnly = false,
  ): ActingAssignmentReader {
    const reader = new ActingAssignmentReader(this, hospitalId, onLoaded, atHospitalOnly);
    inject(DestroyRef).onDestroy(() => reader.stop());
    return reader;
  }
}

/**
 * One component's view of its acting assignment: the id once known, and a read that can be asked
 * again. The id belongs to the hospital it was read for: once the acting hospital changes (a
 * super-admin's hospital chip, a clinician who switches hospital) it is no longer given out, and
 * the assignment of the new hospital is read.
 */
export class ActingAssignmentReader {
  private current = '';
  /** The hospital `current` was read for. */
  private currentFor: string | null = null;
  /** A read has answered for `currentFor` (with an id, or with none: the caller holds no assignment). */
  private answered = false;
  private pending: Subscription | null = null;
  /** The hospital the read under way was asked for. */
  private pendingFor: string | null = null;

  constructor(
    private readonly service: ActingAssignmentService,
    private readonly hospitalId: () => string | null | undefined,
    private readonly onLoaded?: (id: string) => void,
    private readonly atHospitalOnly = false,
  ) {}

  /** A read has answered for the acting hospital: an empty id then means « holds none ». */
  known(): boolean {
    return this.answered && this.currentFor === this.acting();
  }

  /**
   * The id for the acting hospital, or '' while it is not known. An id read for another hospital
   * is not known: it is dropped and the acting hospital's is read (a form that opens now gets it
   * through `onLoaded`).
   */
  id(): string {
    if (this.answered && this.currentFor !== this.acting()) {
      this.answered = false;
      this.current = '';
      this.read();
    }
    return this.current;
  }

  private acting(): string | null {
    return this.hospitalId() ?? null;
  }

  /** Starts a read for the acting hospital unless one for that hospital is already under way. */
  read(): void {
    const hospital = this.acting();
    if (this.pending && this.pendingFor === hospital) return;
    // A read asked for another hospital answers a question nobody asks any more.
    this.stop();
    this.pendingFor = hospital;
    const read = this.service.idFor(hospital, this.atHospitalOnly).subscribe({
      next: (id) => {
        this.pending = null;
        this.current = id ?? '';
        this.currentFor = hospital;
        this.answered = true;
        if (id) this.onLoaded?.(id);
      },
      error: () => {
        // Not remembered: the next submit asks again.
        this.pending = null;
      },
    });
    // A read that answered at once has already cleared itself.
    this.pending = read.closed ? null : read;
  }

  /**
   * The id for a write that is about to be sent at the acting hospital. When no read has
   * answered for that hospital (a failure, a read still under way, a hospital just changed) it is
   * read now, unless that read is already under way (the form stays as typed), and '' is returned
   * unless the answer was immediate: the caller says so and the user submits again. A read that
   * answered « no assignment » is not asked again.
   */
  require(): string {
    const id = this.id();
    if (!id && !this.answered) this.read();
    return this.current;
  }

  stop(): void {
    this.pending?.unsubscribe();
    this.pending = null;
  }
}

/**
 * The active assignment at the hospital; failing that an active one tied to no hospital (a
 * platform role); failing that, as before, the first active one (the hospital is not always
 * known when the page opens). Never an inactive assignment.
 */
export function pickActingAssignment(
  assignments: readonly Assignment[] | null | undefined,
  hospitalId: string | null | undefined,
): Assignment | null {
  const active = (assignments ?? []).filter((a) => a.active);
  if (hospitalId) {
    const here = active.find((a) => a.hospitalId === hospitalId);
    if (here) return here;
    const anywhere = active.find((a) => !a.hospitalId);
    if (anywhere) return anywhere;
  }
  return active[0] ?? null;
}

/**
 * The active assignment held AT the hospital and no other: for a write whose assignment decides
 * where the record is saved. A hospital-less platform assignment is not one (the server refuses
 * it for such a write). With no hospital, as `pickActingAssignment`.
 */
export function pickAssignmentAtHospital(
  assignments: readonly Assignment[] | null | undefined,
  hospitalId: string | null | undefined,
): Assignment | null {
  if (!hospitalId) return pickActingAssignment(assignments, hospitalId);
  return (assignments ?? []).find((a) => a.active && a.hospitalId === hospitalId) ?? null;
}
