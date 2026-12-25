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
  idFor(hospitalId: string | null | undefined): Observable<string | null> {
    return this.profile
      .getAssignments()
      .pipe(map((assignments) => pickActingAssignment(assignments, hospitalId)?.id ?? null));
  }

  /**
   * A form's own reader, for the life of its component. Call from a field initializer (it stops
   * with the component). `hospitalId` is asked at each read; `onLoaded` runs when an id arrives,
   * so a form already open takes it.
   */
  reader(
    hospitalId: () => string | null | undefined,
    onLoaded?: (id: string) => void,
  ): ActingAssignmentReader {
    const reader = new ActingAssignmentReader(this, hospitalId, onLoaded);
    inject(DestroyRef).onDestroy(() => reader.stop());
    return reader;
  }
}

/** One component's view of its acting assignment: the id once known, and a read that can be asked again. */
export class ActingAssignmentReader {
  private current = '';
  private pending: Subscription | null = null;

  constructor(
    private readonly service: ActingAssignmentService,
    private readonly hospitalId: () => string | null | undefined,
    private readonly onLoaded?: (id: string) => void,
  ) {}

  /** The id, or '' while it is not known. */
  id(): string {
    return this.current;
  }

  /** Starts a read unless one is already under way. */
  read(): void {
    if (this.pending) return;
    const read = this.service.idFor(this.hospitalId()).subscribe({
      next: (id) => {
        this.pending = null;
        this.current = id ?? '';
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
   * The id for a write that is about to be sent. When it is not known yet it is read again now,
   * unless a read is already under way (the form stays as typed), and '' is returned unless the
   * answer was immediate: the caller says so and the user submits again.
   */
  require(): string {
    if (!this.current) this.read();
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
