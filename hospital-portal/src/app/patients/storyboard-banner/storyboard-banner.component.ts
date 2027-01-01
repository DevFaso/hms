import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import {
  ChangeDetectionStrategy,
  Component,
  OnChanges,
  OnDestroy,
  SimpleChanges,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslatePipe } from '@ngx-translate/core';
import { Subject, Subscription, takeUntil } from 'rxjs';

import {
  AllergySeverity,
  PatientStoryboard,
  StoryboardService,
} from '../../services/storyboard.service';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';
import { RestrictedRowsComponent } from '../restricted-rows/restricted-rows.component';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { PatientChartChanges } from '../../interceptors/patient-chart-change.interceptor';
import { KeyLabelPipe } from '../../shared/pipes/key-label.pipe';
import { DashPipe } from '../../shared/pipes/dash.pipe';
import { BloodGroupStatusComponent } from '../../shared/blood-group-status/blood-group-status.component';
import { isChartRestricted } from '../chart-restricted';
import { IsolationLiftComponent } from '../isolation-lift/isolation-lift.component';
import { hasBloodSafetyFlag } from '../../shared/blood-group-status/blood-group-status';

type LoadState = 'loading' | 'ready' | 'empty' | 'error' | 'restricted';

const SEVERE_SEVERITIES: ReadonlySet<AllergySeverity> = new Set(['SEVERE', 'LIFE_THREATENING']);

/**
 * Persistent Epic-style Storyboard banner shown above every chart route.
 * Surfaces the four high-impact safety items — allergies, active problems,
 * the active encounter, and code status — fetched from the aggregating
 * {@code /api/patients/:id/storyboard} endpoint.
 *
 * <p>Designed to be small enough to fit on a low-RAM Android phone over
 * a slow connection: a single network call, capped chip lists, no
 * blocking on errors, and stale responses are cancelled when the
 * patient changes so the banner never shows the wrong patient.
 */
@Component({
  selector: 'app-storyboard-banner',
  standalone: true,
  imports: [
    DateTimePipe,
    BloodGroupStatusComponent,
    DashPipe,
    KeyLabelPipe,
    ServerTimePipe,
    CommonModule,
    TranslatePipe,
    EnumLabelPipe,
    RestrictedRowsComponent,
    IsolationLiftComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './storyboard-banner.component.html',
  styleUrl: './storyboard-banner.component.scss',
})
export class StoryboardBannerComponent implements OnChanges, OnDestroy {
  readonly patientId = input<string | null | undefined>(null);
  readonly hospitalId = input<string | null | undefined>(null);
  /**
   * E9 #64 — bumped by the host when a break-the-glass session is declared
   * or ends. Any change re-reads the storyboard: what it withholds depends
   * on the session.
   */
  readonly refreshToken = input<number>(0);

  /** E9 #64 — "Ouvrir avec motif" on a restricted line; the host opens the declaration. */
  readonly openRestricted = output<void>();

  protected readonly state = signal<LoadState>('loading');
  protected readonly summary = signal<PatientStoryboard | null>(null);

  protected readonly hasAllergies = computed(() => (this.summary()?.allergies?.length ?? 0) > 0);
  /**
   * QA R116-P5-04: other hospitals' records (allergies included) are withheld from this read, so an empty list
   * here is not « none »: the banner says the list may be incomplete and never « Aucune allergie ».
   */
  protected readonly incomplete = computed(
    () => !!this.summary()?.allergiesWithheld || !!this.summary()?.recordsWithheld,
  );
  protected readonly hasProblems = computed(() => (this.summary()?.problems?.length ?? 0) > 0);
  protected readonly hasEncounter = computed(() => !!this.summary()?.activeEncounter);
  /**
   * Directives still in force. A REVOKED or EXPIRED directive rendered
   * identically to an ACTIVE one turns the code-status banner into a
   * clinical-safety hazard — a revoked DNR must not read as a standing DNR.
   */
  protected readonly activeDirectives = computed(() =>
    (this.summary()?.codeStatus?.directives ?? []).filter(
      (d) => d.status !== 'REVOKED' && d.status !== 'EXPIRED',
    ),
  );

  protected readonly hasCodeStatus = computed(() => {
    const cs = this.summary()?.codeStatus;
    if (!cs) return false;
    return !!(cs.status || this.activeDirectives().length > 0);
  });

  private readonly storyboardService = inject(StoryboardService);
  private readonly chartChanges = inject(PatientChartChanges);
  private readonly destroyed$ = new Subject<void>();
  private inFlight?: Subscription;
  /** QA D957: re-read when this patient's chart is written, wherever on the page. */
  private changesSub?: Subscription;

  ngOnChanges(changes: SimpleChanges): void {
    const id = this.patientId();
    if (changes['patientId']) {
      this.changesSub?.unsubscribe();
      this.changesSub = id
        ? this.chartChanges
            .of(id)
            .pipe(takeUntil(this.destroyed$))
            .subscribe(() => this.load(id, this.hospitalId() ?? undefined, true))
        : undefined;
    }
    if (!id) {
      this.cancelInFlight();
      this.summary.set(null);
      this.state.set('empty');
      return;
    }
    this.load(id, this.hospitalId() ?? undefined);
  }

  ngOnDestroy(): void {
    this.cancelInFlight();
    this.destroyed$.next();
    this.destroyed$.complete();
  }

  /** QA r126 A-04: a precaution was lifted from the banner; what is in force is read again. */
  protected reload(): void {
    const id = this.patientId();
    if (id) this.load(id, this.hospitalId() ?? undefined, true);
  }

  protected isHighSeverity(severity?: AllergySeverity | null): boolean {
    return !!severity && SEVERE_SEVERITIES.has(severity);
  }

  protected severityClass(severity?: AllergySeverity | null): string {
    if (!severity) return 'storyboard__chip--neutral';
    switch (severity) {
      case 'LIFE_THREATENING':
      case 'SEVERE':
        return 'storyboard__chip--danger';
      case 'MODERATE':
        return 'storyboard__chip--warning';
      case 'MILD':
        return 'storyboard__chip--info';
      default:
        return 'storyboard__chip--neutral';
    }
  }

  protected codeStatusPillClass(status?: string | null): string {
    if (!status) return 'storyboard__pill--neutral';
    const upper = status.toUpperCase();
    if (upper.includes('FULL')) return 'storyboard__pill--info';
    if (upper.includes('DNR') || upper.includes('DNI') || upper.includes('COMFORT')) {
      return 'storyboard__pill--danger';
    }
    return 'storyboard__pill--warning';
  }

  /**
   * Cancel the previous request before issuing a new one. Without this, a stale
   * response from a prior `patientId` could land *after* a newer one and overwrite
   * the banner state for the wrong patient — a clinical-safety hazard.
   */
  /** `quiet`: a refresh after a chart write keeps the banner on screen while it reloads. */
  private load(patientId: string, hospitalId?: string, quiet = false): void {
    this.cancelInFlight();
    if (!quiet) this.state.set('loading');
    this.inFlight = this.storyboardService
      .getStoryboard(patientId, hospitalId)
      .pipe(takeUntil(this.destroyed$))
      .subscribe({
        next: (s) => {
          this.summary.set(s ?? null);
          // QA D4950: a severe reaction, an antibody or an RhD exposure on record (at any hospital) is never
          // « nothing on record »: the banner shows the blood line with it.
          const empty =
            !s ||
            (!hasBloodSafetyFlag(s.patient?.bloodGroup) &&
              (s.allergies?.length ?? 0) === 0 &&
              (s.problems?.length ?? 0) === 0 &&
              (s.restrictedRows?.length ?? 0) === 0 &&
              !s.activeEncounter &&
              !s.lastEncounter &&
              !(s.codeStatus?.status || (s.codeStatus?.directives?.length ?? 0) > 0));
          this.state.set(empty ? 'empty' : 'ready');
        },
        error: (err: unknown) => {
          this.summary.set(null);
          // QA D3864: a restricted chart is not a load failure; reloading cannot open it.
          this.state.set(isChartRestricted(err) ? 'restricted' : 'error');
        },
      });
  }

  private cancelInFlight(): void {
    this.inFlight?.unsubscribe();
    this.inFlight = undefined;
  }
}
