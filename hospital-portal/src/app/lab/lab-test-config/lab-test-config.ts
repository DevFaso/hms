import { PluralPipe } from '../../shared/i18n/plural';
import { HospitalOfPipe } from '../../shared/hospital-names/hospital-of.pipe';
import { EnumLabelService } from '../../core/enum-label.service';
import { currentLocale } from '../../shared/i18n/app-locale';
import {
  Component,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { LocaleNumberPipe } from '../../shared/pipes/lab-value.pipe';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  LabService,
  LabTestDefinition,
  LabTestDefinitionRequest,
  LabTestReferenceRange,
  LabReflexRule,
  LabReflexRuleRequest,
} from '../../services/lab.service';
import { ToastService } from '../../core/toast.service';
import { ActingAssignmentService } from '../../shared/acting-assignment/acting-assignment.service';
import { RoleContextService } from '../../core/role-context.service';
import { LAB_APPROVAL_QUEUE_ROLES } from '../../core/lab-navigation-access';
import { EnumLabelPipe } from '../../shared/pipes/enum-label.pipe';

import { SubmitGuardDirective } from '../../shared/forms/submit-guard.directive';
import { ModalDialogDirective } from '../../shared/a11y/modal-dialog.directive';
import { refusalReason, refusedFieldReasons } from '../../shared/refusal-reason';
import { refuseFields } from '../../shared/forms/invalid-fields';
import {
  injectUnreadableNumberCheck,
  withUnreadableNumbers,
} from '../../shared/forms/number-entry';
import { joinReasons } from '../../shared/required-fields';
import { SensitivitySelectComponent } from '../../shared/sensitivity/sensitivity-select';
import { LabSensitivityRecommendationsComponent } from '../lab-sensitivity-recommendations/lab-sensitivity-recommendations.component';
import {
  SensitivityCategory,
  sensitivityLabelKey,
} from '../../shared/sensitivity/sensitivity-category';
import { SERVICE_RULE_ROLES } from '../../core/action-permissions';
import { saveBlob } from '../../shared/download-file';
import { NumberEntryDirective } from '../../shared/forms/number-entry.directive';

/** Every reflex-rule field submitReflexRule() may refuse. */
const REFLEX_FIELD_IDS = ['reflexTrigger', 'reflexTest', 'reflexValue'];

/**
 * QA D1338 (D1301 / D1256 class, round 29): the definition dialog's control
 * for each request property a refusal names under `fieldErrors` (a duplicate
 * code is `testCode`), so the field is marked with the server's reason
 * instead of a toast alone. `name` is the key the server used for the test
 * name before round 29 (the DTO field behind `testName`).
 */
const DEF_FIELD_IDS: Readonly<Record<string, string>> = {
  testCode: 'defTestCode',
  testName: 'defTestName',
  name: 'defTestName',
  category: 'defCategory',
  unit: 'defUnit',
  sampleType: 'defSampleType',
  turnaroundTime: 'defTurnaround',
  loincCode: 'defLoincCode',
  loincDisplay: 'defLoincDisplay',
  description: 'defDescription',
  preparationInstructions: 'defPrepInstructions',
  expectedResult: 'defExpectedResult',
  qualitativeChoices: 'defQualitativeChoices',
  pointOfCare: 'defPointOfCare',
};
const DEF_CONTROL_IDS = [...new Set(Object.values(DEF_FIELD_IDS))];
@Component({
  selector: 'app-lab-test-config',
  standalone: true,
  imports: [
    NumberEntryDirective,
    PluralPipe,
    HospitalOfPipe,
    LabSensitivityRecommendationsComponent,
    SensitivitySelectComponent,
    SubmitGuardDirective,
    ModalDialogDirective,
    CommonModule,
    RouterLink,
    LocaleNumberPipe,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
  ],
  templateUrl: './lab-test-config.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './lab-test-config.scss',
})
export class LabTestConfigComponent implements OnInit {
  /** Navigation follows the approval queue's active-role gate, not definition visibility. */
  canOpenApprovalQueue(): boolean {
    return this.roleContext.hasAnyActiveRole([...LAB_APPROVAL_QUEUE_ROLES]);
  }
  componentRangeCount(def: LabTestDefinition): number {
    return (def.components ?? []).reduce(
      (total, component) => total + (component.referenceRanges?.length ?? 0),
      0,
    );
  }
  /** Refuses a number field holding text the browser cannot read (shared/forms/number-entry.ts). */
  private readonly refuseUnreadableNumbers = injectUnreadableNumberCheck();
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly labService = inject(LabService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly enumLabels = inject(EnumLabelService);
  /**
   * R118 M-1: the assignment a definition is saved with, read again after a failure and handed
   * to a form that was opened before it arrived. It is what ties a definition to a hospital for
   * a platform administrator: without it the server saves the definition for every hospital.
   */
  private readonly assignment = inject(ActingAssignmentService).reader(
    () => this.roleContext.effectiveHospitalIdForRequest(),
    (id) => {
      if (this.defForm && !this.defForm.assignmentId) this.defForm.assignmentId = id;
    },
    true,
  );

  /**
   * R118 M-1 (review of #1838): the assignment is taken when the definition is SENT, not when
   * the form was opened. A platform administrator working in one hospital whose assignment
   * could not be read is refused the creation: sent without it, the definition would be global.
   * The read is asked again and the form stays as typed.
   */
  private assignmentForSubmit(): boolean {
    const platformAdmin = this.roleContext.isSuperAdmin();
    if (platformAdmin && !this.roleContext.effectiveHospitalIdForRequest()) {
      // Every-hospital view: a definition for every hospital names no assignment (the server
      // refuses a hospital-less one).
      this.defForm.assignmentId = undefined;
      return true;
    }
    const id = this.assignment.require();
    this.defForm.assignmentId = id || undefined;
    if (id || this.editingDefCrud() || !platformAdmin) return true;
    this.toast.error(
      this.translate.instant(
        this.assignment.known()
          ? 'R118.NO_ASSIGNMENT_AT_HOSPITAL'
          : 'R118.ASSIGNMENT_NEEDED_FOR_HOSPITAL',
      ),
    );
    return false;
  }
  private readonly roleContext = inject(RoleContextService);
  protected scopeName(): string | null {
    const id = this.roleContext.effectiveHospitalIdForRequest?.();
    if (!id) return null;
    return (
      this.roleContext.workHospitals?.find((h) => h.id === id)?.name ??
      (this.roleContext.activeHospitalId === id ? this.roleContext.activeHospitalName?.() : null)
    );
  }

  /** GET /lab-reflex-rules backend role list. */
  readonly canViewReflexRules = this.roleContext.hasAnyActiveRole([
    'ROLE_LAB_TECHNICIAN',
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_QUALITY_MANAGER',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ]);
  /** POST/PUT /lab-reflex-rules backend role list. */
  readonly canEditReflexRules = this.roleContext.hasAnyActiveRole([
    'ROLE_LAB_SCIENTIST',
    'ROLE_LAB_MANAGER',
    'ROLE_LAB_DIRECTOR',
    'ROLE_QUALITY_MANAGER',
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ]);

  /**
   * A reflex rule is maintained where its trigger test is defined: a rule on a
   * shared test (no hospital) by a super-admin only, a rule on a hospital's test
   * by the lab roles acting at that hospital, or a super-admin who selected it.
   */
  mayMaintainReflexRule(triggerHospitalId: string | null | undefined): boolean {
    if (!this.canEditReflexRules) return false;
    if (!triggerHospitalId) return this.roleContext.isSuperAdmin();
    return triggerHospitalId === this.roleContext.effectiveHospitalIdForRequest();
  }

  /** The trigger tests the caller may write a rule on. */
  reflexTriggerOptions(): LabTestDefinition[] {
    return this.definitions().filter((d) => this.mayMaintainReflexRule(d.hospitalId));
  }

  /** The tests a rule may order: shared ones, plus those of the trigger test's hospital. */
  reflexTestOptions(): LabTestDefinition[] {
    const triggerId = this.reflexForm.triggerTestDefinitionId;
    const owner = this.definitions().find((d) => d.id === triggerId)?.hospitalId ?? null;
    return this.definitions().filter(
      (d) => !d.hospitalId || (owner !== null && d.hospitalId === owner),
    );
  }

  /**
   * A refused reflex-rule write, in words: the server's own sentence when it
   * gave one, the reflex-rule refusal for the opaque 403.
   */
  private reflexRefusal(err: unknown): string {
    const status = (err as { status?: unknown } | null)?.status;
    const code = (err as { error?: { code?: unknown } | null } | null)?.error?.code;
    if (status === 403 && code === 'ACCESS_DENIED') {
      return this.translate.instant('LAB_TEST_CONFIG.REFLEX_FORBIDDEN');
    }
    return (
      refusalReason(err) ??
      this.translate.instant(
        status === 403 ? 'LAB_TEST_CONFIG.REFLEX_FORBIDDEN' : 'LAB_TEST_CONFIG.REFLEX_SAVE_ERROR',
      )
    );
  }

  /**
   * QA D2730: which tests are sensitive is the lab director's decision (the
   * server refuses anyone else). Every result of a tagged test is withheld
   * from a family proxy, whatever visit ordered it.
   */
  readonly canClassifyTests = this.roleContext.hasAnyActiveRole([
    ...SERVICE_RULE_ROLES.labTestSensitivity,
  ]);
  /** The category chosen in the editor, and the one the definition had when it opened. */
  defSensitivity = signal<SensitivityCategory | null>(null);
  private defSensitivityBefore: SensitivityCategory | null = null;
  readonly sensitivityLabelKey = sensitivityLabelKey;

  loading = signal(true);
  error = signal<string | null>(null);
  definitions = signal<LabTestDefinition[]>([]);
  totalElements = signal(0);
  searchKeyword = signal('');
  page = signal(0);
  readonly pageSize = 20;

  /** Reference-range editor modal state */
  editingDef = signal<LabTestDefinition | null>(null);
  editRanges = signal<LabTestReferenceRange[]>([]);
  saving = signal(false);

  /** CRUD modal state */
  showDefModal = signal(false);
  editingDefCrud = signal(false);
  editingDefId = signal<string | null>(null);
  /**
   * QA D705/D721: the code, unit, sample type and LOINC of a submitted, approved or live
   * definition move only through a new approval (the API refuses the edit), so the form
   * shows them read-only.
   */
  clinicalFieldsLocked = signal(false);
  savingDef = signal(false);
  defForm: LabTestDefinitionRequest = this.emptyDefForm();

  /** Delete confirm */
  showDeleteDefConfirm = signal(false);
  deletingDef = signal<LabTestDefinition | null>(null);
  deletingDefInProgress = signal(false);

  /** Reflex rules */
  showReflexModal = signal(false);
  reflexRules = signal<LabReflexRule[]>([]);
  reflexLoading = signal(false);
  reflexSaving = signal(false);
  editingRuleId = signal<string | null>(null);
  reflexForm = this.emptyReflexForm();

  private get activeAssignmentId(): string {
    return this.assignment.id();
  }

  ngOnInit(): void {
    this.loadDefinitions();
    this.assignment.read();
  }

  emptyDefForm(): LabTestDefinitionRequest {
    return {
      testCode: '',
      testName: '',
      category: '',
      culture: false,
      bloodGrouping: false,
      pointOfCare: false,
      description: '',
      unit: '',
      loincCode: '',
      loincDisplay: '',
      sampleType: '',
      preparationInstructions: '',
      expectedResult: '',
      qualitativeChoices: '',
      turnaroundTime: undefined,
      isActive: true,
      assignmentId: this.activeAssignmentId || undefined,
      referenceRanges: [],
      components: [],
    };
  }

  // ── r63 (NFS panels): a panel test's components ─────────────────────

  addComponent(): void {
    this.defForm.components = [
      ...(this.defForm.components ?? []),
      { code: '', name: '', unit: '', referenceRanges: [this.emptyComponentRange()] },
    ];
  }

  removeComponent(index: number): void {
    this.defForm.components = (this.defForm.components ?? []).filter((_, i) => i !== index);
  }

  addComponentRange(index: number): void {
    const component = this.defForm.components?.[index];
    if (component) {
      component.referenceRanges = [
        ...(component.referenceRanges ?? []),
        this.emptyComponentRange(),
      ];
    }
  }

  removeComponentRange(index: number, rangeIndex: number): void {
    const component = this.defForm.components?.[index];
    if (component) {
      component.referenceRanges = (component.referenceRanges ?? []).filter(
        (_, i) => i !== rangeIndex,
      );
    }
  }

  private emptyComponentRange(): LabTestReferenceRange {
    return {
      minValue: null,
      maxValue: null,
      unit: null,
      ageMin: null,
      ageMax: null,
      gender: 'ALL',
      notes: null,
      criticalLow: null,
      criticalHigh: null,
      ageUnit: 'YEARS',
      source: null,
    };
  }

  /** LOINC code format: 1–7 digits, dash, single check digit (e.g. 718-7). */
  static readonly LOINC_PATTERN = /^\d{1,7}-\d$/;

  /** Returns true when the LOINC field is empty (optional) or matches the canonical shape. */
  isLoincValid(): boolean {
    const value = (this.defForm.loincCode ?? '').trim();
    if (value.length === 0) return true;
    return LabTestConfigComponent.LOINC_PATTERN.test(value);
  }

  loadDefinitions(): void {
    this.loading.set(true);
    this.error.set(null);

    this.labService
      .searchTestDefinitions({
        keyword: this.searchKeyword() || undefined,
        page: this.page(),
        size: this.pageSize,
      })
      .subscribe({
        next: (res) => {
          this.definitions.set(res.content);
          this.totalElements.set(res.totalElements);
          this.loading.set(false);
        },
        error: (err) => {
          console.error('Failed to load test definitions', err);
          this.error.set(this.translate.instant('LAB_TEST_CONFIG.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  onSearch(): void {
    this.page.set(0);
    this.loadDefinitions();
  }

  nextPage(): void {
    this.page.update((p) => p + 1);
    this.loadDefinitions();
  }

  prevPage(): void {
    this.page.update((p) => Math.max(0, p - 1));
    this.loadDefinitions();
  }

  totalPages(): number {
    return Math.ceil(this.totalElements() / this.pageSize) || 1;
  }

  /** Open the reference-ranges editor modal */
  openRangeEditor(def: LabTestDefinition): void {
    this.editingDef.set(def);
    const ranges = def.referenceRanges ?? [];
    this.editRanges.set(ranges.map((r) => ({ ...r })));
  }

  closeRangeEditor(): void {
    this.editingDef.set(null);
    this.editRanges.set([]);
  }

  addRange(): void {
    this.editRanges.update((list) => [
      ...list,
      {
        minValue: null,
        maxValue: null,
        unit: null,
        ageMin: null,
        ageMax: null,
        gender: 'ALL',
        notes: null,
        criticalLow: null,
        criticalHigh: null,
        ageUnit: 'YEARS',
        source: null,
      },
    ]);
  }

  removeRange(index: number): void {
    this.editRanges.update((list) => list.filter((_, i) => i !== index));
  }

  saveRanges(): void {
    const def = this.editingDef();
    if (!def) return;
    // A number the browser cannot read ("12,5" in a Firefox or Safari field)
    // reads as empty: it is refused on its field, and nothing is sent.
    if (this.refuseUnreadableNumbers()) return;

    this.saving.set(true);
    this.labService.updateReferenceRanges(def.id, this.editRanges()).subscribe({
      next: (updated) => {
        this.definitions.update((list) => list.map((d) => (d.id === updated.id ? updated : d)));
        this.toast.success(this.translate.instant('LAB_TEST_CONFIG.RANGES_SAVED'));
        this.saving.set(false);
        this.closeRangeEditor();
      },
      error: (err) => {
        console.error('Failed to save reference ranges', err);
        this.toast.error(
          err?.error?.message ?? this.translate.instant('LAB_TEST_CONFIG.SAVE_ERROR'),
        );
        this.saving.set(false);
      },
    });
  }

  exportCsv(): void {
    this.labService.exportTestDefinitionsCsv().subscribe({
      next: (blob) => this.downloadBlob(blob, 'lab-test-definitions.csv'),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_TEST_CONFIG.EXPORT_ERROR'),
        ),
    });
  }

  exportPdf(): void {
    this.labService.exportTestDefinitionsPdf().subscribe({
      next: (blob) => this.downloadBlob(blob, 'lab-test-definitions.pdf'),
      error: (err: unknown) =>
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('LAB_TEST_CONFIG.EXPORT_ERROR'),
        ),
    });
  }

  private downloadBlob(blob: Blob, filename: string): void {
    saveBlob(blob, filename);
  }

  // ── Test Definition CRUD ─────────────────────────────────────────────

  openCreateDef(): void {
    this.defForm = this.emptyDefForm();
    this.defForm.assignmentId = this.activeAssignmentId || undefined;
    this.editingDefCrud.set(false);
    this.clinicalFieldsLocked.set(false);
    this.editingDefId.set(null);
    this.defSensitivityBefore = null;
    this.defSensitivity.set(null);
    this.showDefModal.set(true);
  }

  openEditDef(def: LabTestDefinition): void {
    this.defForm = {
      testCode: def.testCode,
      testName: def.testName,
      category: def.category ?? '',
      culture: def.culture ?? false,
      bloodGrouping: def.bloodGrouping ?? false,
      pointOfCare: def.pointOfCare ?? false,
      description: def.description ?? '',
      unit: def.unit ?? '',
      loincCode: def.loincCode ?? '',
      loincDisplay: def.loincDisplay ?? '',
      sampleType: def.sampleType ?? '',
      preparationInstructions: def.preparationInstructions ?? '',
      expectedResult: def.expectedResult ?? '',
      qualitativeChoices: def.qualitativeChoices ?? '',
      turnaroundTime: def.turnaroundTime ?? undefined,
      isActive: def.isActive,
      assignmentId: this.activeAssignmentId || undefined,
      referenceRanges: def.referenceRanges ? def.referenceRanges.map((r) => ({ ...r })) : [],
      // r63: each component and its ranges are copied, so an edit never mutates the list row.
      components: (def.components ?? []).map((c) => ({
        ...c,
        referenceRanges: (c.referenceRanges ?? []).map((r) => ({ ...r })),
      })),
    };
    this.editingDefCrud.set(true);
    this.editingDefId.set(def.id);
    this.defSensitivityBefore = def.sensitivityCategory ?? null;
    this.defSensitivity.set(this.defSensitivityBefore);
    this.clinicalFieldsLocked.set(!this.isEditableDraft(def));
    this.showDefModal.set(true);
  }

  closeDefModal(): void {
    this.showDefModal.set(false);
  }

  submitDefForm(): void {
    refuseFields(this.host.nativeElement, [], DEF_CONTROL_IDS, '');
    if (!this.assignmentForSubmit()) return;
    this.savingDef.set(true);
    // QA D6501: a culture or a grouping is never a bedside test (the server refuses the pair).
    const body = this.withSensitivity({
      ...this.defForm,
      pointOfCare:
        !!this.defForm.pointOfCare && !this.defForm.culture && !this.defForm.bloodGrouping,
    });
    const op = this.editingDefCrud()
      ? this.labService.updateTestDefinition(this.editingDefId()!, body)
      : this.labService.createTestDefinition(body);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.editingDefCrud()
            ? this.translate.instant('LAB_TEST_CONFIG.DEF_UPDATED')
            : this.translate.instant('LAB_TEST_CONFIG.DEF_CREATED'),
        );
        this.closeDefModal();
        this.savingDef.set(false);
        this.loadDefinitions();
      },
      error: (err) => {
        const refused = refusedFieldReasons(err, DEF_FIELD_IDS);
        if (refused.length > 0) {
          refuseFields(
            this.host.nativeElement,
            refused.map(([id, message]) => ({ id, message })),
            DEF_CONTROL_IDS,
          );
        }
        this.toast.error(
          err?.error?.message ?? this.translate.instant('LAB_TEST_CONFIG.DEF_SAVE_ERROR'),
        );
        this.savingDef.set(false);
      },
    });
  }

  /**
   * QA D2730: the body with the director's choice. Only a change is sent: a
   * category picked, or the explicit clear when it was removed. Anyone else's
   * save names no category, and the server keeps the current one.
   */
  private withSensitivity(form: LabTestDefinitionRequest): LabTestDefinitionRequest {
    const chosen = this.defSensitivity();
    if (!this.canClassifyTests || chosen === this.defSensitivityBefore) return form;
    return chosen
      ? { ...form, sensitivityCategory: chosen }
      : { ...form, clearSensitivityCategory: true };
  }

  confirmDeleteDef(def: LabTestDefinition): void {
    this.deletingDef.set(def);
    this.showDeleteDefConfirm.set(true);
  }

  cancelDeleteDef(): void {
    this.showDeleteDefConfirm.set(false);
    this.deletingDef.set(null);
  }

  executeDeleteDef(): void {
    this.deletingDefInProgress.set(true);
    this.labService.deleteTestDefinition(this.deletingDef()!.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('LAB_TEST_CONFIG.DEF_DELETED'));
        this.cancelDeleteDef();
        this.deletingDefInProgress.set(false);
        this.loadDefinitions();
      },
      error: (err) => {
        this.toast.error(
          err?.error?.message ?? this.translate.instant('LAB_TEST_CONFIG.DELETE_ERROR'),
        );
        this.deletingDefInProgress.set(false);
      },
    });
  }

  /**
   * QA D617/D601: reference ranges are frozen once a definition is submitted,
   * and a definition is deleted only while it is a draft or rejected; an
   * active one is retired through the approval workflow instead. Mirrors
   * LabTestDefinitionServiceImpl (RANGES_LOCKED and delete).
   */
  /** QA D1120: only the live (ACTIVE) version gets a new version; a draft is edited directly. */
  canCreateVersion(def: { approvalStatus?: string | null }): boolean {
    return def.approvalStatus === 'ACTIVE';
  }

  readonly creatingVersionId = signal<string | null>(null);

  /**
   * QA D1120: copies the active definition into a linked DRAFT, which goes
   * through the same four-eyes approval and replaces it on activation.
   */
  createVersion(def: LabTestDefinition): void {
    if (this.creatingVersionId()) return;
    this.creatingVersionId.set(def.id);
    this.labService.createTestDefinitionVersion(def.id).subscribe({
      next: () => {
        this.creatingVersionId.set(null);
        this.toast.success(this.translate.instant('LAB_TEST_CONFIG.VERSION_CREATED'));
        this.loadDefinitions();
      },
      error: (err) => {
        this.creatingVersionId.set(null);
        this.toast.error(
          err?.error?.message ?? this.translate.instant('LAB_TEST_CONFIG.VERSION_ERROR'),
        );
      },
    });
  }

  /** QA D650: a retired definition is read-only (the API answers 409 to an edit). */
  isRetired(def: { approvalStatus?: string | null }): boolean {
    return def.approvalStatus === 'RETIRED';
  }

  isEditableDraft(def: { approvalStatus?: string | null }): boolean {
    const status = def.approvalStatus ?? 'DRAFT';
    return status === 'DRAFT' || status === 'REJECTED';
  }

  statusClass(status: string): string {
    switch (status) {
      case 'ACTIVE':
        return 'badge-active';
      case 'APPROVED':
        return 'badge-approved';
      case 'DRAFT':
        return 'badge-draft';
      case 'REJECTED':
        return 'badge-rejected';
      case 'RETIRED':
        return 'badge-retired';
      default:
        return 'badge-pending';
    }
  }

  // ── Reflex rules ─────────────────────────────────────────────────────

  emptyReflexForm(): {
    triggerTestDefinitionId: string;
    reflexTestDefinitionId: string;
    conditionType: 'severity' | 'threshold';
    severityFlag: 'ABNORMAL' | 'CRITICAL';
    thresholdOperator: 'GT' | 'GTE' | 'LT' | 'LTE';
    thresholdValue: number | null;
    description: string;
    active: boolean;
  } {
    return {
      triggerTestDefinitionId: '',
      reflexTestDefinitionId: '',
      conditionType: 'severity',
      severityFlag: 'ABNORMAL',
      thresholdOperator: 'GT',
      thresholdValue: null,
      description: '',
      active: true,
    };
  }

  openReflexRules(): void {
    this.reflexForm = this.emptyReflexForm();
    this.editingRuleId.set(null);
    this.showReflexModal.set(true);
    this.loadReflexRules();
  }

  closeReflexRules(): void {
    this.showReflexModal.set(false);
  }

  loadReflexRules(): void {
    this.reflexLoading.set(true);
    this.labService.listReflexRules().subscribe({
      next: (rules) => {
        this.reflexRules.set(rules ?? []);
        this.reflexLoading.set(false);
      },
      error: () => {
        this.toast.error(this.translate.instant('LAB_TEST_CONFIG.REFLEX_LOAD_ERROR'));
        this.reflexLoading.set(false);
      },
    });
  }

  editReflexRule(rule: LabReflexRule): void {
    const form = this.emptyReflexForm();
    form.triggerTestDefinitionId = rule.triggerTestDefinitionId;
    form.reflexTestDefinitionId = rule.reflexTestDefinitionId;
    form.description = rule.description ?? '';
    form.active = rule.active;
    try {
      const cond = JSON.parse(rule.condition ?? '{}');
      if (cond.severityFlag) {
        form.conditionType = 'severity';
        form.severityFlag = cond.severityFlag;
      } else if (cond.thresholdOperator) {
        form.conditionType = 'threshold';
        const symbols: Record<string, typeof form.thresholdOperator> = {
          '>': 'GT',
          '>=': 'GTE',
          '<': 'LT',
          '<=': 'LTE',
        };
        form.thresholdOperator = symbols[cond.thresholdOperator] ?? cond.thresholdOperator;
        form.thresholdValue = cond.thresholdValue ?? null;
      }
    } catch {
      // keep defaults for unparseable conditions
    }
    this.reflexForm = form;
    this.editingRuleId.set(rule.id);
  }

  cancelReflexEdit(): void {
    this.reflexForm = this.emptyReflexForm();
    this.editingRuleId.set(null);
  }

  private buildReflexRequest(): LabReflexRuleRequest | null {
    const f = this.reflexForm;
    if (!f.triggerTestDefinitionId || !f.reflexTestDefinitionId) return null;
    const condition =
      f.conditionType === 'severity'
        ? JSON.stringify({ severityFlag: f.severityFlag })
        : JSON.stringify({
            thresholdOperator: f.thresholdOperator,
            thresholdValue: f.thresholdValue,
          });
    if (f.conditionType === 'threshold' && f.thresholdValue === null) return null;
    return {
      triggerTestDefinitionId: f.triggerTestDefinitionId,
      reflexTestDefinitionId: f.reflexTestDefinitionId,
      condition,
      active: f.active,
      description: f.description.trim() || undefined,
    };
  }

  /** The reflex-rule fields buildReflexRequest() refuses, in reading order. */
  private reflexBlankFields(): string[] {
    const f = this.reflexForm;
    return [
      f.triggerTestDefinitionId ? null : 'reflexTrigger',
      f.reflexTestDefinitionId ? null : 'reflexTest',
      f.conditionType === 'threshold' && f.thresholdValue === null ? 'reflexValue' : null,
    ].filter((id): id is string => id !== null);
  }

  submitReflexRule(): void {
    const req = this.buildReflexRequest();
    // A threshold the browser cannot read ("12,5" in a Firefox or Safari
    // field) reads as empty: it is refused as such, with the blank fields, on
    // the same press, and nothing is sent (PR #1714 review).
    const validation = this.translate.instant('LAB_TEST_CONFIG.REFLEX_VALIDATION');
    const refusals = withUnreadableNumbers(
      this.host.nativeElement,
      REFLEX_FIELD_IDS,
      req ? [] : this.reflexBlankFields().map((id) => ({ id, message: validation })),
      this.translate.instant('COMMON.NUMBER_INVALID'),
    );
    if (!req || refusals.length > 0) {
      // QA D1306 (round 28): the blank fields are marked, not only a toast.
      refuseFields(this.host.nativeElement, refusals, REFLEX_FIELD_IDS);
      this.toast.error(joinReasons([...new Set(refusals.map((r) => r.message))]) ?? validation);
      return;
    }
    refuseFields(this.host.nativeElement, [], REFLEX_FIELD_IDS, '');
    this.reflexSaving.set(true);
    const id = this.editingRuleId();
    const op = id
      ? this.labService.updateReflexRule(id, req)
      : this.labService.createReflexRule(req);
    op.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(
            id ? 'LAB_TEST_CONFIG.REFLEX_UPDATED' : 'LAB_TEST_CONFIG.REFLEX_CREATED',
          ),
        );
        this.reflexSaving.set(false);
        this.cancelReflexEdit();
        this.loadReflexRules();
      },
      error: (err: unknown) => {
        this.toast.error(this.reflexRefusal(err));
        this.reflexSaving.set(false);
      },
    });
  }

  toggleReflexRule(rule: LabReflexRule): void {
    this.labService.updateReflexRule(rule.id, { active: !rule.active }).subscribe({
      next: (saved) => {
        this.toast.success(
          this.translate.instant(
            saved.active ? 'LAB_TEST_CONFIG.RULE_ON' : 'LAB_TEST_CONFIG.RULE_OFF',
          ),
        );
        this.loadReflexRules();
      },
      error: (err: unknown) => this.toast.error(this.reflexRefusal(err)),
    });
  }

  needsThresholdReview(rule: LabReflexRule): boolean {
    try {
      const cond = JSON.parse(rule.condition ?? '{}');
      return (
        ('thresholdOperator' in cond || 'thresholdValue' in cond) &&
        (!['GT', 'GTE', 'LT', 'LTE'].includes(String(cond.thresholdOperator).toUpperCase()) ||
          !Number.isFinite(cond.thresholdValue))
      );
    } catch {
      return true;
    }
  }

  describeCondition(rule: LabReflexRule): string {
    try {
      const cond = JSON.parse(rule.condition ?? '{}');
      // QA D963: the condition is read in the user's language, the flag through
      // its enum label, never the wire token ("severity = ABNORMAL").
      if (cond.severityFlag) {
        return this.translate.instant('LAB_TEST_CONFIG.REFLEX_CONDITION_SEVERITY', {
          flag: this.enumLabels.transform(cond.severityFlag, 'labSeverityFlag'),
        });
      }
      if (cond.thresholdOperator) {
        // Review of #975: a value that is not a number is shown as stored, never as "NaN".
        const operators: Record<string, string> = {
          '>': 'LAB_TEST_CONFIG.OP_GT',
          '>=': 'LAB_TEST_CONFIG.OP_GTE',
          '<': 'LAB_TEST_CONFIG.OP_LT',
          '<=': 'LAB_TEST_CONFIG.OP_LTE',
          GT: 'LAB_TEST_CONFIG.OP_GT',
          GTE: 'LAB_TEST_CONFIG.OP_GTE',
          LT: 'LAB_TEST_CONFIG.OP_LT',
          LTE: 'LAB_TEST_CONFIG.OP_LTE',
        };
        if (!Object.hasOwn(operators, cond.thresholdOperator)) return rule.condition ?? '—';
        const threshold = Number(cond.thresholdValue);
        return this.translate.instant('LAB_TEST_CONFIG.REFLEX_CONDITION_THRESHOLD', {
          operator: this.translate.instant(operators[cond.thresholdOperator]),
          value:
            cond.thresholdValue !== null &&
            cond.thresholdValue !== undefined &&
            cond.thresholdValue !== '' &&
            Number.isFinite(threshold)
              ? new Intl.NumberFormat(currentLocale(), { maximumFractionDigits: 20 }).format(
                  threshold,
                )
              : String(cond.thresholdValue ?? ''),
        });
      }
    } catch {
      // fall through to raw condition
    }
    return rule.condition ?? '—';
  }
}
