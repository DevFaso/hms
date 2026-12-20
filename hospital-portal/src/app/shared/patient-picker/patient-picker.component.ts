import { PersonNamePipe } from '../../shared/pipes/person-name.pipe';
import {
  Component,
  EventEmitter,
  Input,
  OnDestroy,
  OnInit,
  Output,
  inject,
  signal,
  ChangeDetectionStrategy,
  booleanAttribute,
} from '@angular/core';

import { TranslateModule } from '@ngx-translate/core';
import { EMPTY, forkJoin, of, Subject, Subscription } from 'rxjs';
import { catchError, debounceTime, map, switchMap } from 'rxjs/operators';
import {
  PatientService,
  PatientResponse,
  searchPatientsByTerm,
} from '../../services/patient.service';
import { patientSubline } from './patient-subline';
import { isMaternalCandidate } from './maternal-candidate';
import { rankPeopleByName } from '../person-search';
import { birthDateQuery, isCompactDate } from '../patient-query';
import { ListEscapeDirective } from '../a11y/list-escape.directive';
import { PatientSearchNoticeComponent } from '../patient-search-notice/patient-search-notice.component';
import { normalizedNationalUniqueId } from '../../patients/national-unique-id';

/** How many patients a search asks for, and how many the list shows (QA D1239). */
const SEARCH_SIZE = 20;
const SHOWN = 8;

/**
 * Debounced patient typeahead with the shared chip/dropdown idiom.
 * Owns the search stream (including error recovery) so feature pages only
 * handle the selection: `(selectedChange)` emits the picked patient or null
 * when the chip is cleared.
 */
@Component({
  selector: 'app-patient-picker',
  standalone: true,
  imports: [PersonNamePipe, TranslateModule, ListEscapeDirective, PatientSearchNoticeComponent],
  templateUrl: './patient-picker.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './patient-picker.component.scss',
})
export class PatientPickerComponent implements OnInit, OnDestroy {
  private readonly patientService = inject(PatientService);

  /** id for the input element so an external <label for> keeps working. */
  @Input({ transform: booleanAttribute }) bloodGroupOnly = false;
  @Input() inputId = 'patient-picker-input';
  @Input({ transform: booleanAttribute }) showMrnHint = false;
  /**
   * QA D1245: the form needs a patient. The search input then carries
   * `required` (a submit guard with `submitGuardRequired`, or listing the
   * input's id, refuses the send and names the field); while the input is
   * shown no patient is picked, so whatever it holds is only a query
   * (`data-submit-blank`).
   */
  @Input({ transform: booleanAttribute }) required = false;
  /**
   * Hospital scope for name search. Exact identifiers (phone/email/MRN) also
   * query the cross-hospital lookup regardless of this input.
   */
  @Input() hospitalId: string | null = null;
  /** QA r81 D4116: a maternity picker never offers a newborn or a man as the mother. */
  @Input({ transform: booleanAttribute }) maternalOnly = false;
  @Input() set selected(value: PatientResponse | null) {
    this.searchRevision++;
    this.searchLoading.set(false);
    this.selectedPatient.set(value);
    if (!value) {
      this.query.set('');
      this.suggestions.set([]);
      this.dropdownOpen.set(false);
      this.noMatch.set(false);
    }
  }
  @Output() selectedChange = new EventEmitter<PatientResponse | null>();

  readonly selectedPatient = signal<PatientResponse | null>(null);
  readonly query = signal('');
  readonly nationalUniqueIdMode = signal(false);
  readonly suggestions = signal<PatientResponse[]>([]);
  readonly dropdownOpen = signal(false);
  readonly searchLoading = signal(false);
  /** The last finished search found nothing (QA D68): say so, not an empty box. */
  readonly noMatch = signal(false);
  private searchRevision = 0;
  private readonly search$ = new Subject<{ q: string; revision: number; iuMode: boolean }>();
  private searchSub?: Subscription;

  ngOnInit(): void {
    this.searchSub = this.search$
      .pipe(
        debounceTime(220),
        // catchError INSIDE switchMap: a failed lookup must not kill the stream.
        // Two sources merged: /patients/search matches names within the hospital
        // scope, /patients/lookup matches exact identifiers (phone/email/MRN)
        // across hospitals — the previous /patients?search call was silently
        // unfiltered because the backend never implemented that param.
        switchMap(({ q, revision, iuMode }) => {
          const term = q.trim();
          if (term.length < 2) {
            this.searchLoading.set(false);
            return EMPTY;
          }
          this.searchLoading.set(true);
          this.noMatch.set(false);
          if (this.bloodGroupOnly) {
            return this.patientService.bloodGroupCandidates(term).pipe(
              catchError(() => of([] as PatientResponse[])),
              map((scoped) => ({ scoped, exact: [] as PatientResponse[], q, revision, iuMode })),
            );
          }
          if (iuMode) {
            const canonical = normalizedNationalUniqueId(term);
            const exact =
              canonical?.length === 12
                ? this.patientService
                    .searchNationalUniqueId(canonical)
                    .pipe(catchError(() => of([] as PatientResponse[])))
                : of([] as PatientResponse[]);
            return forkJoin([of([] as PatientResponse[]), exact]).pipe(
              map(([scoped, exact]) => ({ scoped, exact, q, revision, iuMode })),
            );
          }
          // QA D1274: a birth date or an e-mail is searched by that field too.
          const scoped = searchPatientsByTerm(this.patientService, term, {
            hospitalId: this.hospitalId ?? undefined,
            // QA D1239: more than the list shows, so the ranking below
            // has the patient whose name starts with the query to offer.
            size: SEARCH_SIZE,
            // QA D80: an admitted patient whose record is inactive must still
            // be found by the task, handoff and discharge pickers.
            includeInactive: true,
          }).pipe(catchError(() => of([] as PatientResponse[])));
          // Cross-hospital lookup fires only for EXACT identifiers (phone/email/
          // MRN) — free-text name fragments must never leave the hospital scope.
          const exact = this.looksLikeIdentifier(term)
            ? this.patientService
                .lookup({ identifier: term, hospitalId: this.hospitalId ?? undefined })
                .pipe(catchError(() => of([] as PatientResponse[])))
            : of([] as PatientResponse[]);
          return forkJoin([scoped, exact]).pipe(
            map(([scoped, exact]) => ({ scoped, exact, q, revision, iuMode })),
          );
        }),
      )
      .subscribe(({ scoped, exact, q, revision, iuMode }) => {
        if (
          revision !== this.searchRevision ||
          q !== this.query() ||
          iuMode !== this.nationalUniqueIdMode()
        )
          return;
        const merged: PatientResponse[] = [];
        for (const p of [...(exact ?? []), ...(scoped ?? [])]) {
          const kept = merged.findIndex((m) => m.id === p.id);
          if (kept < 0) {
            merged.push(p);
          } else if (!merged[kept].mrn?.trim() && p.mrn?.trim()) {
            // QA D903: the hospital-scoped search knows this hospital's MRN even
            // when the exact-identifier hit came back without one.
            merged[kept] = { ...merged[kept], mrn: p.mrn };
          }
        }
        // QA D1239: "Awa" filled the eight places with Sawadogos; a name that
        // starts with the query now comes before one that only contains it.
        const offered = this.maternalOnly ? merged.filter((p) => isMaternalCandidate(p)) : merged;
        const items = rankPeopleByName(offered, this.query()).slice(0, SHOWN);
        this.suggestions.set(items);
        this.dropdownOpen.set(items.length > 0);
        // Nothing typed is not "no match".
        this.noMatch.set(items.length === 0 && this.query().trim().length > 0);
        this.searchLoading.set(false);
      });
  }

  ngOnDestroy(): void {
    this.searchRevision++;
    this.searchSub?.unsubscribe();
  }

  /**
   * Phone-like (6+ digits/symbols), email-like, MRN-prefixed input, or a bare
   * MRN as the server issues it — a hospital prefix then digits, e.g. CHU0421
   * (D129: the maternity picker could not find a patient by MRN).
   */
  private looksLikeIdentifier(q: string): boolean {
    const trimmed = q.trim();
    // QA D1274: "2020-03-15" is a birth date, never a phone number (eight digits may be both).
    if (birthDateQuery(trimmed) !== null && !isCompactDate(trimmed)) return false;
    return (
      trimmed.includes('@') ||
      /^mrn-/i.test(trimmed) ||
      /^[A-Za-z]{2,8}-?\d{3,}$/.test(trimmed) ||
      /^\+?[\d\s().-]{6,}$/.test(trimmed)
    );
  }

  onQueryChange(q: string): void {
    const revision = ++this.searchRevision;
    this.query.set(q);
    this.suggestions.set([]);
    this.dropdownOpen.set(false);
    this.noMatch.set(false);
    this.searchLoading.set(q.trim().length >= 2);
    this.search$.next({ q, revision, iuMode: this.nationalUniqueIdMode() });
  }

  setNationalUniqueIdMode(enabled: boolean): void {
    this.nationalUniqueIdMode.set(enabled);
    this.query.set('');
    this.suggestions.set([]);
    this.dropdownOpen.set(false);
    this.noMatch.set(false);
    this.searchRevision++;
    this.searchLoading.set(false);
    this.search$.next({ q: '', revision: this.searchRevision, iuMode: enabled });
  }

  select(p: PatientResponse): void {
    this.searchRevision++;
    this.searchLoading.set(false);
    this.selectedPatient.set(p);
    this.dropdownOpen.set(false);
    this.query.set('');
    this.selectedChange.emit(p);
  }

  clear(): void {
    this.searchRevision++;
    this.searchLoading.set(false);
    this.noMatch.set(false);
    this.selectedPatient.set(null);
    this.query.set('');
    this.suggestions.set([]);
    this.dropdownOpen.set(false);
    this.selectedChange.emit(null);
  }

  /**
   * QA D903: the line under the name identifies the patient AT THIS HOSPITAL —
   * the MRN the server resolved for the request's hospital scope. Contact
   * details are only the fallback for a record that carries no MRN (e.g. a
   * preselected patient rebuilt from a row that had none).
   */
  subline(p: PatientResponse): string {
    return patientSubline(p);
  }

  initials(p: PatientResponse): string {
    return ((p.firstName?.[0] ?? '') + (p.lastName?.[0] ?? '')).toUpperCase() || '?';
  }
}
