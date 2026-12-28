import {
  Component,
  ElementRef,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { forkJoin, of } from 'rxjs';
import {
  LabService,
  LabQcSummary,
  LabQcEvent,
  LabQcTarget,
  LabTestDefinition,
  LabValidationSummary,
  QcEventLevel,
} from '../../services/lab.service';
import { RoleContextService } from '../../core/role-context.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ToastService } from '../../core/toast.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { serverInstant } from '../../shared/date-utils';
import { MeasurePipe } from '../../shared/pipes/measure.pipe';
import { LocaleNumberPipe } from '../../shared/pipes/lab-value.pipe';
import { buildLeveyJenningsGroups } from '../shared/levey-jennings';
import { LeveyJenningsChartComponent } from '../shared/levey-jennings-chart.component';

/** r63 D2304: the request fields a QC refusal can name, by the control that shows them. */
const RUN_FIELD_IDS: Readonly<Record<string, string>> = {
  testDefinitionId: 'qc-test',
  qcLevel: 'qc-level',
  measuredValue: 'qc-measured',
  expectedValue: 'qc-expected',
  lotNumber: 'qc-lot',
};
const TARGET_FIELD_IDS: Readonly<Record<string, string>> = {
  targetMean: 'qc-target-mean',
  targetSd: 'qc-target-sd',
};

@Component({
  selector: 'app-lab-qc-dashboard',
  standalone: true,
  imports: [
    SubmitGuardDirective,
    MeasurePipe,
    ServerTimePipe,
    DateTimePipe,
    CommonModule,
    TranslatePipe,
    LocaleNumberPipe,
    LeveyJenningsChartComponent,
  ],
  templateUrl: './lab-qc-dashboard.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-qc-dashboard.scss',
})
export class LabQcDashboardComponent implements OnInit {
  private readonly labService = inject(LabService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  protected scopeName(): string | null {
    const id = this.roleContext.effectiveHospitalIdForRequest?.();
    if (!id) return null;
    return (
      this.roleContext.workHospitals?.find((h) => h.id === id)?.name ??
      (this.roleContext.activeHospitalId === id ? this.roleContext.activeHospitalName?.() : null)
    );
  }
  /** r96: a control run is recorded, and a target set, by a role held at the hospital (the server decides). */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** r63 D2304: who may read validation studies (their endpoint's roles); the bench does not. */
  private static readonly VALIDATION_ROLES = [
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_QUALITY_MANAGER',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ];
  /** r63 D2304: POST /lab-qc-events. */
  private static readonly RECORD_ROLES = [
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_QUALITY_MANAGER',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ];
  readonly levels: QcEventLevel[] = ['LOW_CONTROL', 'HIGH_CONTROL'];

  // ── r63 D2304: recording a QC run ─────────────────────────
  showRecordForm = signal(false);
  tests = signal<LabTestDefinition[]>([]);
  qcTestId = signal('');
  qcLevel = signal<QcEventLevel>('LOW_CONTROL');
  qcAnalyzer = signal('');
  qcLot = signal('');
  qcMeasured = signal('');
  qcExpected = signal('');
  qcAccepted = signal<boolean | null>(null);
  qcNotes = signal('');
  savingRun = signal(false);
  recordError = signal<string | null>(null);

  // ── r63 D2304: the director's targets for the selected test ──
  targets = signal<LabQcTarget[]>([]);
  targetMean = signal('');
  targetSd = signal('');
  targetLot = signal('');
  savingTarget = signal(false);

  /** The target for the selected test and level, if the director set one. */
  readonly currentTarget = computed(
    () => this.targets().find((t) => t.qcLevel === this.qcLevel()) ?? null,
  );

  /**
   * QA r117: the lot typed is not the lot the target was set for. A warning only: the run is still recorded,
   * and the server keeps the same flag on it.
   */
  lotMismatch = computed<{ lot: string; target: string } | null>(() => {
    const lot = this.qcLot().trim();
    const target = this.currentTarget()?.lotNumber?.trim() ?? '';
    return lot && target && lot.toLowerCase() !== target.toLowerCase() ? { lot, target } : null;
  });

  /** QA r117: no target for the chosen test and level: whatever is typed cannot be judged. */
  notEvaluable = computed(() => !!this.qcTestId() && !this.currentTarget());

  /** Where the value being typed sits against the target, in SDs; null without a target. */
  readonly liveZ = computed(() => {
    const target = this.currentTarget();
    const measured = this.parseNumber(this.qcMeasured());
    if (!target || measured == null || !(target.targetSd > 0)) {
      return null;
    }
    return (measured - target.targetMean) / target.targetSd;
  });

  /** WITHIN_2SD, OUTSIDE_2SD or OUTSIDE_3SD, the server's own reading (LabQcStatistics). */
  readonly liveFlag = computed(() => {
    const z = this.liveZ();
    if (z == null) return null;
    const distance = Math.abs(z);
    if (distance > 3) return 'OUTSIDE_3SD';
    if (distance > 2) return 'OUTSIDE_2SD';
    return 'WITHIN_2SD';
  });

  /** The Westgard rule as laboratories write it: 1_3S is 1-3s, R_4S is R-4s. */
  westgardName(rule: string): string {
    return rule.replace('_', '-').replace(/S$/, 's');
  }

  /** The latest runs of the expanded test, newest first. */
  readonly recentRuns = computed(() =>
    [...this.qcEvents()]
      .sort((a, b) => serverInstant(b.recordedAt).getTime() - serverInstant(a.recordedAt).getTime())
      .slice(0, 10),
  );

  loading = signal(true);
  qcSummary = signal<LabQcSummary[]>([]);
  validationSummary = signal<LabValidationSummary[]>([]);

  // ── Drill-down state ──────────────────────────────────────
  expandedDefinitionId = signal<string | null>(null);
  loadingChart = signal(false);
  qcEvents = signal<LabQcEvent[]>([]);
  readonly qcChartGroups = computed(() => buildLeveyJenningsGroups(this.qcEvents()));

  // ── Computed aggregates ───────────────────────────────────
  totalQcEvents = computed(() => this.qcSummary().reduce((s, r) => s + r.totalEvents, 0));
  totalQcFailures = computed(() => this.qcSummary().reduce((s, r) => s + r.failedEvents, 0));

  /**
   * QA r117: the failure rate of a test is over the controls that could be JUDGED. A run recorded with no
   * target is neither passed nor failed, so it is not in the denominator: one rejection among nine such runs
   * is 100 % of what was judged, not 10 %. Null when nothing was judged: there is no rate to show, and
   * certainly not a green 0 %.
   */
  qcFailureRate(row: LabQcSummary): number | null {
    const judged = row.totalEvents - (row.notEvaluableEvents ?? 0);
    return judged > 0 ? (row.failedEvents / judged) * 100 : null;
  }
  totalValidationStudies = computed(() =>
    this.validationSummary().reduce((s, r) => s + r.totalStudies, 0),
  );
  overallPassRate = computed(() => {
    const total = this.totalValidationStudies();
    const passed = this.validationSummary().reduce((s, r) => s + r.passedStudies, 0);
    return total > 0 ? (passed / total) * 100 : 0;
  });

  ngOnInit(): void {
    // r63 D2304: the technician reaches this page for QC; validation studies
    // are read only by the roles their endpoint admits.
    forkJoin({
      qc: this.labService.getQcSummary(),
      validation: this.canSeeValidation()
        ? this.labService.getValidationSummary()
        : of([] as LabValidationSummary[]),
    }).subscribe({
      next: ({ qc, validation }) => {
        this.qcSummary.set(qc);
        this.validationSummary.set(validation);
        this.loading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('LAB_QC.TOAST.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  canSeeValidation(): boolean {
    return this.roleContext.hasAnyActiveRole(LabQcDashboardComponent.VALIDATION_ROLES);
  }

  /** r63 D2304: recording a run needs a role the endpoint admits and a hospital to record it at. */
  canRecord(): boolean {
    return (
      this.capabilities.canWrite('labQualityWrite') &&
      this.roleContext.hasAnyActiveRole(LabQcDashboardComponent.RECORD_ROLES) &&
      !!this.roleContext.effectiveHospitalIdForRequest()
    );
  }

  /** r63 D2304: only the laboratory director sets (and thereby approves) a target. */
  canSetTargets(): boolean {
    return this.roleContext.hasAnyActiveRoleExactly(['ROLE_LAB_DIRECTOR']);
  }

  inputValue(event: Event): string {
    return (
      (event.target as HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement | null)?.value ??
      ''
    );
  }

  openRecordForm(testDefinitionId?: string): void {
    if (!this.capabilities.canWrite('labQualityWrite')) return;
    this.recordError.set(null);
    this.showRecordForm.set(true);
    if (this.tests().length === 0) {
      this.labService.listTestDefinitions().subscribe({
        next: (list) => {
          const quantitative = list.filter(
            (t) => t.isActive && !t.culture && !t.expectedResult?.trim(),
          );
          this.tests.set(quantitative);
          this.selectTest(
            quantitative.some((t) => t.id === testDefinitionId) ? testDefinitionId! : '',
          );
        },
        error: () => this.toast.error(this.translate.instant('LAB_QC.RECORD.TESTS_LOAD_FAILED')),
      });
    } else {
      this.selectTest(this.tests().some((t) => t.id === testDefinitionId) ? testDefinitionId! : '');
    }
  }

  closeRecordForm(): void {
    if (this.savingRun()) return;
    this.showRecordForm.set(false);
  }

  selectTest(testDefinitionId: string): void {
    this.qcTestId.set(testDefinitionId);
    this.targets.set([]);
    if (!testDefinitionId) return;
    this.labService.getQcTargets(testDefinitionId).subscribe({
      next: (targets) => {
        this.targets.set(targets);
        this.syncTargetInputs();
      },
      error: () => this.targets.set([]),
    });
  }

  selectLevel(level: string): void {
    this.qcLevel.set(level === 'HIGH_CONTROL' ? 'HIGH_CONTROL' : 'LOW_CONTROL');
    this.syncTargetInputs();
  }

  private syncTargetInputs(): void {
    const target = this.currentTarget();
    this.targetMean.set(target ? String(target.targetMean) : '');
    this.targetSd.set(target ? String(target.targetSd) : '');
    this.targetLot.set(target?.lotNumber ?? '');
  }

  private parseNumber(raw: string): number | null {
    const text = (raw ?? '').trim().replace(',', '.');
    if (!/^-?\d+(\.\d+)?$/.test(text)) return null;
    const value = Number(text);
    return Number.isFinite(value) ? value : null;
  }

  /** What the form still needs before a run can be recorded. */
  recordIncomplete(): boolean {
    const needsExpected = !this.currentTarget();
    return (
      !this.qcTestId() ||
      this.parseNumber(this.qcMeasured()) == null ||
      (needsExpected && this.parseNumber(this.qcExpected()) == null) ||
      this.qcAccepted() === null
    );
  }

  /**
   * QA D1124: the record button is never disabled for a blank field; the
   * submit guard names the blank required fields, or says the decision is missing.
   */
  recordGuard(): boolean | string {
    if (
      this.recordIncomplete() &&
      this.qcAccepted() === null &&
      this.qcTestId() &&
      this.parseNumber(this.qcMeasured()) != null
    ) {
      return this.translate.instant('LAB_QC.RECORD.DECISION_REQUIRED');
    }
    return this.recordIncomplete();
  }

  recordRun(): void {
    if (!this.capabilities.canWrite('labQualityWrite')) return;
    const hospitalId = this.roleContext.effectiveHospitalIdForRequest();
    const measured = this.parseNumber(this.qcMeasured());
    if (!hospitalId || measured == null || this.recordIncomplete() || this.savingRun()) return;
    // The expected value is the director's target mean when the field is left blank.
    const expected =
      this.parseNumber(this.qcExpected()) ?? this.currentTarget()?.targetMean ?? null;
    this.savingRun.set(true);
    this.recordError.set(null);
    this.labService
      .recordQcEvent({
        hospitalId,
        testDefinitionId: this.qcTestId(),
        qcLevel: this.qcLevel(),
        measuredValue: measured,
        ...(expected != null ? { expectedValue: expected } : {}),
        ...(this.qcAnalyzer().trim() ? { analyzerId: this.qcAnalyzer().trim() } : {}),
        ...(this.qcLot().trim() ? { lotNumber: this.qcLot().trim() } : {}),
        ...(this.qcNotes().trim() ? { notes: this.qcNotes().trim() } : {}),
        accepted: this.qcAccepted() === true,
      })
      .subscribe({
        next: (saved) => {
          this.savingRun.set(false);
          if (saved?.evaluable === false) {
            // QA r117: said as what it is: not an accepted control.
            this.toast.warning(this.translate.instant('LAB_QC.RECORD.SAVED_NOT_EVALUABLE'));
          } else {
            this.toast.success(
              this.translate.instant(
                this.qcAccepted() ? 'LAB_QC.RECORD.SAVED_ACCEPTED' : 'LAB_QC.RECORD.SAVED_REJECTED',
              ),
            );
          }
          // The next control is usually the other level of the same test.
          this.qcMeasured.set('');
          this.qcExpected.set('');
          this.qcAccepted.set(null);
          this.qcNotes.set('');
          this.reloadAfterRecord();
        },
        error: (err: unknown) => {
          this.savingRun.set(false);
          this.markRefusedFields(err, RUN_FIELD_IDS);
          this.recordError.set(
            refusalReason(err) ?? this.translate.instant('LAB_QC.RECORD.SAVE_FAILED'),
          );
        },
      });
  }

  saveTarget(): void {
    const mean = this.parseNumber(this.targetMean());
    const sd = this.parseNumber(this.targetSd());
    if (!this.qcTestId() || mean == null || sd == null || sd <= 0 || this.savingTarget()) return;
    this.savingTarget.set(true);
    this.labService
      .saveQcTarget({
        testDefinitionId: this.qcTestId(),
        qcLevel: this.qcLevel(),
        targetMean: mean,
        targetSd: sd,
        ...(this.targetLot().trim() ? { lotNumber: this.targetLot().trim() } : {}),
      })
      .subscribe({
        next: (saved) => {
          this.savingTarget.set(false);
          this.targets.set([...this.targets().filter((t) => t.qcLevel !== saved.qcLevel), saved]);
          this.toast.success(this.translate.instant('LAB_QC.TARGET.SAVED'));
        },
        error: (err: unknown) => {
          this.savingTarget.set(false);
          this.markRefusedFields(err, TARGET_FIELD_IDS);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('LAB_QC.TARGET.SAVE_FAILED'),
          );
        },
      });
  }

  /** A 400 that names fields marks each one under its control (QA D1245 class). */
  private markRefusedFields(err: unknown, idByField: Readonly<Record<string, string>>): void {
    const refused = refusedFieldReasons(err, idByField);
    if (refused.length > 0) {
      refuseFields(
        this.host.nativeElement,
        refused.map(([id, message]) => ({ id, message })),
        [...new Set(Object.values(idByField))],
      );
    }
  }

  targetIncomplete(): boolean {
    const sd = this.parseNumber(this.targetSd());
    return this.parseNumber(this.targetMean()) == null || sd == null || sd <= 0;
  }

  private reloadAfterRecord(): void {
    this.labService.getQcSummary().subscribe({
      next: (qc) => this.qcSummary.set(qc),
      error: () => this.toast.error(this.translate.instant('LAB_QC.TOAST.LOAD_FAILED')),
    });
    const expanded = this.expandedDefinitionId();
    if (expanded) {
      this.labService.getQcEventsByDefinition(expanded).subscribe({
        next: (events) => this.qcEvents.set(events),
        error: () => this.toast.error(this.translate.instant('LAB_QC.TOAST.CHART_LOAD_FAILED')),
      });
    }
  }

  // ── Drill-down: toggle chart for a test definition ────────
  toggleChart(definitionId: string): void {
    if (this.expandedDefinitionId() === definitionId) {
      this.expandedDefinitionId.set(null);
      this.qcEvents.set([]);
      return;
    }
    this.expandedDefinitionId.set(definitionId);
    this.loadingChart.set(true);
    this.labService.getQcEventsByDefinition(definitionId).subscribe({
      next: (events) => {
        this.qcEvents.set(events);
        this.loadingChart.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('LAB_QC.TOAST.CHART_LOAD_FAILED'));
        this.loadingChart.set(false);
      },
    });
  }
}
