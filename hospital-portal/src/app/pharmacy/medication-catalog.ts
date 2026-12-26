import { PharmacyEyebrowComponent } from '../shared/pharmacy-eyebrow/pharmacy-eyebrow.component';
import { refusalReason } from '../shared/refusal-reason';
import {
  Component,
  computed,
  ElementRef,
  Injector,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import {
  PharmacyService,
  MedicationCatalogItemRequest,
  MedicationCatalogItemResponse,
  MedicationCatalogOwnerFilter,
  MedicationCatalogScope,
  MedicationDispensingClass,
  MEDICATION_DISPENSING_CLASSES,
  MedicationCatalogSimilarEntry,
  PediatricDosingRequest,
  PediatricWeightBand,
} from '../services/pharmacy.service';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { blankFields, focusFirstInvalid, refuseFields } from '../shared/forms/invalid-fields';
import { DashPipe } from '../shared/pipes/dash.pipe';
import { missingRequiredMessage } from '../shared/required-fields';
import { SensitivitySelectComponent } from '../shared/sensitivity/sensitivity-select';
import { allRows } from '../shared/all-pages';
import { MedicationCatalogApprovalsComponent } from './medication-catalog-approvals';
import { catalogLabel } from './catalog-label';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import {
  SensitivityCategory,
  sensitivityLabelKey,
} from '../shared/sensitivity/sensitivity-category';
import { NumberEntryDirective } from '../shared/forms/number-entry.directive';

/** The required fields of the medication form (QA D1306). */
const MED_REQUIRED_IDS = ['nameFr', 'genericName'];

/**
 * Go-live D2 (V385): the fields of an entry that prescribing and dispensing read. A change to one
 * of them is not saved on the entry: it is sent for approval, with its reason.
 */
const APPROVED_FIELDS = [
  'nameFr',
  'genericName',
  'brandName',
  'atcCode',
  'form',
  'strength',
  'strengthUnit',
  'rxnormCode',
  'route',
] as const;

@Component({
  selector: 'app-medication-catalog',
  standalone: true,
  imports: [
    NumberEntryDirective,
    PharmacyEyebrowComponent,
    MedicationCatalogApprovalsComponent,
    ReasonDialogComponent,
    SensitivitySelectComponent,
    DashPipe,
    SubmitGuardDirective,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
    ModalDialogDirective,
    KeyLabelPipe,
    DateTimePipe,
    ServerTimePipe,
  ],
  templateUrl: './medication-catalog.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './medication-catalog.scss',
})
export class MedicationCatalogComponent implements OnInit {
  private readonly svc = inject(PharmacyService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly roleContext = inject(RoleContextService);
  /** Read only in the super-admin's global view (the owner filter's hospitals). */
  private readonly injector = inject(Injector);

  /**
   * QA D50: creating, editing and deleting a catalog entry is the hospital
   * admin's and the super-admin's (MedicationCatalogController POST/PUT/
   * DELETE). Everyone else who may read the catalog (the pharmacist among
   * them) sees it read-only instead of a button the API answers with 403.
   */
  readonly canManage = computed(() =>
    this.roleContext.hasAnyActiveRoleExactly(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']),
  );

  /**
   * r66 D2901: a platform entry (the national list, no hospital of its own) is
   * shared by every hospital, so only the platform administrator edits or
   * deactivates it (MedicationCatalogItemServiceImpl.requireWritable). The
   * hospital admin edits the hospital's own entries; a platform row shows no
   * button the API would refuse.
   */
  private readonly isPlatformAdmin = computed(() =>
    this.roleContext.hasAnyActiveRoleExactly(['ROLE_SUPER_ADMIN']),
  );

  canManageItem(item: MedicationCatalogItemResponse): boolean {
    return this.canManage() && (!!item.hospitalId || this.isPlatformAdmin());
  }

  /**
   * QA r82 D5156: who may propose a new medicine. The hospital admin and the super-admin, as
   * before, and the hospital's pharmacist, who proposes for the national list (a platform
   * administrator decides it).
   */
  readonly canPropose = computed(
    () => this.canManage() || this.roleContext.hasAnyActiveRoleExactly(['ROLE_PHARMACIST']),
  );

  /** The super-admin with no hospital picked: every hospital's catalogue and the national list. */
  readonly inGlobalView = computed(
    () => this.isPlatformAdmin() && !this.roleContext.hasHospitalScope(),
  );

  /**
   * QA r82 D5150: where a new medicine may be proposed, as the server allows it. The hospital's own
   * catalogue: its administrator, or a super-admin who picked that hospital (in global view there is
   * no hospital to add to). The national list: every proposer; it is always a proposal.
   */
  readonly scopeOptions = computed<MedicationCatalogScope[]>(() => {
    const options: MedicationCatalogScope[] = [];
    const hospitalAdmin = this.roleContext.hasAnyActiveRoleExactly(['ROLE_HOSPITAL_ADMIN']);
    if (hospitalAdmin || (this.isPlatformAdmin() && this.roleContext.hasHospitalScope())) {
      options.push('HOSPITAL');
    }
    if (this.canPropose()) options.push('NATIONAL');
    return options;
  });

  /** The scope picked in the form; none until the author chooses (one option is preselected). */
  readonly chosenScope = signal<MedicationCatalogScope | null>(null);

  chooseScope(scope: MedicationCatalogScope): void {
    this.chosenScope.set(scope);
    this.form.scope = scope;
    refuseFields(this.host.nativeElement, [], ['catalog-scope'], '');
  }

  /** What the reason field's hint says of who validates the new medicine (QA r82 D5151). */
  createHintKey(): string {
    switch (this.chosenScope()) {
      case 'NATIONAL':
        return 'PHARMACY.CATALOG_APPROVAL.CREATE_HINT_NATIONAL';
      case 'HOSPITAL':
        return 'PHARMACY.CATALOG_APPROVAL.CREATE_HINT';
      default:
        return 'PHARMACY.CATALOG_SCOPE.CHOOSE_HINT';
    }
  }

  /** The page's subtitle: the super-admin in global view reads every catalogue (QA r82 D5151). */
  subtitleKey(): string {
    return this.inGlobalView() ? 'PHARMACY.CATALOG_SUBTITLE_GLOBAL' : 'PHARMACY.CATALOG_SUBTITLE';
  }

  /**
   * QA r82 D5152: the super-admin's global view narrowed to the national list, every hospital's own
   * entries, or one hospital's. '' lists them all.
   */
  ownerFilter = '';
  readonly hospitals = signal<HospitalResponse[]>([]);

  /** QA r117: only the entries nobody classified yet, so a pharmacist works through them. */
  unclassifiedOnly = false;

  onUnclassifiedFilter(): void {
    this.currentPage = 0;
    this.loadItems();
  }

  readonly dispensingClasses = MEDICATION_DISPENSING_CLASSES;

  /** The class of an entry; one that predates the field is unclassified. */
  dispensingClassOf(item: {
    dispensingClass?: MedicationDispensingClass | null;
  }): MedicationDispensingClass {
    return item.dispensingClass ?? 'UNCLASSIFIED';
  }

  private ownerFilterParams(): MedicationCatalogOwnerFilter | undefined {
    // « Unclassified only » narrows within the owner filter and the search box, never instead of them.
    const byClass: MedicationCatalogOwnerFilter = this.unclassifiedOnly
      ? { dispensingClass: 'UNCLASSIFIED' }
      : {};
    const owner = this.ownerParams();
    if (!owner && !this.unclassifiedOnly) return undefined;
    return { ...owner, ...byClass };
  }

  private ownerParams(): MedicationCatalogOwnerFilter | undefined {
    if (!this.inGlobalView() || !this.ownerFilter) return undefined;
    if (this.ownerFilter === 'NATIONAL' || this.ownerFilter === 'HOSPITAL') {
      return { owner: this.ownerFilter };
    }
    return { owner: 'HOSPITAL', hospitalId: this.ownerFilter };
  }

  onOwnerFilter(): void {
    this.currentPage = 0;
    this.loadItems();
  }

  private loadHospitals(): void {
    if (!this.inGlobalView()) return;
    this.injector
      .get(HospitalService)
      .list()
      .subscribe({
        next: (list) => this.hospitals.set(list ?? []),
        error: () => this.hospitals.set([]),
      });
  }

  /**
   * Round 18 (QA D935): the paediatric dose limits are the pharmacy's, as in a
   * real formulary: the pharmacist (and the hospital admin) sets and approves
   * them in their own dialog, audited server-side.
   */
  readonly canEditDosing = computed(() =>
    this.roleContext.hasAnyActiveRoleExactly(['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN']),
  );

  /**
   * Go-live D2 (V385): who reads the approval queue and an entry's history, mirroring
   * MedicationCatalogController (those who propose and those who decide). Which of them may
   * approve WHICH version is the server's answer on each version, never guessed here. With the doctor
   * equivalence, as the route guard and the server read it: a médecin-chef who holds ROLE_PHYSICIAN or
   * ROLE_SURGEON decides dose limits, so the panel is theirs too (review of #1360).
   */
  readonly canSeeApprovals = computed(() =>
    this.roleContext.hasAnyActiveRole([
      'ROLE_PHARMACIST',
      'ROLE_HOSPITAL_ADMIN',
      'ROLE_DOCTOR',
      'ROLE_SUPER_ADMIN',
    ]),
  );

  /** The approval panel: closed until asked for, with the number of versions waiting. */
  readonly approvalsOpen = signal(false);
  readonly pendingApprovals = signal<number | null>(null);

  toggleApprovals(): void {
    this.approvalsOpen.update((open) => !open);
  }

  /** How many versions await approval at this hospital (the panel's label). */
  refreshPendingApprovals(): void {
    if (!this.canSeeApprovals()) return;
    // Every page of the queue, counted: never one page taken for the whole (QA D1347).
    allRows((page, size) => this.svc.listCatalogVersions('PENDING_APPROVAL', page, size)).subscribe(
      {
        next: (waiting) => this.pendingApprovals.set(waiting.length),
        error: () => this.pendingApprovals.set(null),
      },
    );
  }

  /** A version was approved, refused or withdrawn: the entries and the count may have moved. */
  onVersionDecided(): void {
    this.loadItems();
    this.refreshPendingApprovals();
  }

  // The history of one entry (go-live D2)
  historyItem = signal<MedicationCatalogItemResponse | null>(null);
  submittingAsIs = signal(false);
  /** The shared reason dialog is open to submit the entry as it stands. */
  askingAsIsReason = signal(false);
  /** Bumped to make the history dialog read its versions again. */
  historyRead = signal(0);

  openHistory(item: MedicationCatalogItemResponse): void {
    this.askingAsIsReason.set(false);
    this.historyItem.set(item);
  }

  closeHistory(): void {
    this.askingAsIsReason.set(false);
    this.historyItem.set(null);
  }

  /**
   * An entry nobody approved yet (it predates the approval circuit) may be submitted as it
   * stands by whoever manages it, unless a version is already waiting.
   */
  canSubmitAsIs(item: MedicationCatalogItemResponse): boolean {
    return (
      this.canManageItem(item) &&
      item.formularyApprovedVersion == null &&
      !item.pendingFormularyVersionId
    );
  }

  /** Submits the entry as it stands, with the reason the shared dialog asked for (never blank). */
  submitAsIs(reason: string): void {
    const item = this.historyItem();
    if (!item) return;
    this.submittingAsIs.set(true);
    this.svc.requestCatalogApproval(item.id, reason).subscribe({
      next: (updated) => {
        this.toast.success(this.translate.instant('PHARMACY.CATALOG_APPROVAL.SUBMITTED_TOAST'));
        this.submittingAsIs.set(false);
        this.askingAsIsReason.set(false);
        this.historyItem.set({ ...item, ...updated });
        this.historyRead.update((n) => n + 1);
        this.onVersionDecided();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CATALOG_APPROVAL.ACTION_FAILED'),
        );
        this.submittingAsIs.set(false);
      },
    });
  }

  /** The dosage forms the editor offers, each with a PHARMACY.FORM_OPTION key. */
  static readonly DOSAGE_FORMS: readonly string[] = [
    'TABLET',
    'CAPSULE',
    'SYRUP',
    'INJECTION',
    'CREAM',
    'OINTMENT',
    'DROPS',
    'SUSPENSION',
    'POWDER',
    'INHALER',
    'SUPPOSITORY',
  ];

  /**
   * The catalog table's form column in the reader's language (QA D434): a
   * known dosage form through its translation key, anything older typed as
   * free text as it was stored, and a dash when there is none.
   */
  formLabel(form: string | null | undefined): string {
    if (!form) return '—';
    return MedicationCatalogComponent.DOSAGE_FORMS.includes(form)
      ? this.translate.instant(`PHARMACY.FORM_OPTION.${form}`)
      : form;
  }

  items = signal<MedicationCatalogItemResponse[]>([]);
  filtered = signal<MedicationCatalogItemResponse[]>([]);
  loading = signal(true);
  loadFailed = signal(false);
  private readVersion = 0;
  pageCount(flag: 'essentialList' | 'controlled'): number {
    return this.filtered().filter((item) => item[flag]).length;
  }
  searchTerm = '';

  // Pagination
  currentPage = 0;
  pageSize = 20;
  totalElements = 0;
  totalPages = 0;

  // Modal
  showModal = signal(false);
  editing = signal<MedicationCatalogItemResponse | null>(null);
  saving = signal(false);
  form: MedicationCatalogItemRequest = this.emptyForm();

  // Paediatric dosing (round 18, QA D935)
  dosingItem = signal<MedicationCatalogItemResponse | null>(null);
  dosingSaving = signal(false);
  dosingForm: PediatricDosingRequest = this.emptyDosing();

  // Delete
  showDeleteConfirm = signal(false);
  deletingItem = signal<MedicationCatalogItemResponse | null>(null);
  deleting = signal(false);

  /**
   * QA D4180 (r81): what the catalogue already holds that looks like the entry in the editor, asked
   * before a proposal is sent. The same medicine was proposed and approved twice with no word to
   * anyone. An exact one is refused (by the server too); a similar one is shown once, and the
   * proposer sends again knowingly.
   */
  readonly similar = signal<MedicationCatalogSimilarEntry[]>([]);
  /** The name, form and strength `similar` was read for; any change of them asks again. */
  private similarFor = '';
  readonly checkingSimilar = signal(false);

  ngOnInit(): void {
    this.loadItems();
    this.refreshPendingApprovals();
    this.loadHospitals();
  }

  loadItems(): void {
    const version = ++this.readVersion;
    this.loadFailed.set(false);
    this.loading.set(true);
    const filter = this.ownerFilterParams();
    const obs = this.searchTerm.trim()
      ? this.svc.searchMedications(this.searchTerm.trim(), this.currentPage, this.pageSize, filter)
      : this.svc.listMedications(this.currentPage, this.pageSize, filter);

    obs.subscribe({
      next: (page) => {
        if (version !== this.readVersion) return;
        const list = page?.content ?? [];
        this.items.set(list);
        this.filtered.set(list);
        this.totalElements = page?.totalElements ?? 0;
        this.totalPages = page?.totalPages ?? 0;
        this.loading.set(false);
      },
      error: () => {
        if (version !== this.readVersion) return;
        this.loadFailed.set(true);
        this.loading.set(false);
      },
    });
  }

  onSearch(): void {
    this.currentPage = 0;
    this.loadItems();
  }

  prevPage(): void {
    if (this.currentPage > 0) {
      this.currentPage--;
      this.loadItems();
    }
  }

  nextPage(): void {
    if (this.currentPage < this.totalPages - 1) {
      this.currentPage++;
      this.loadItems();
    }
  }

  /**
   * Policy 2026-11-20 (provisional): the sensitive category of the medicine in
   * the editor, and the one it had when the editor opened. A prescription of
   * a tagged medicine is hidden from a family proxy, whatever visit wrote it.
   */
  medSensitivity = signal<SensitivityCategory | null>(null);
  private medSensitivityBefore: SensitivityCategory | null = null;
  readonly sensitivityLabelKey = sensitivityLabelKey;

  /** The form, plus the category when it changed: left out, the server keeps the one it has. */
  private withSensitivity(form: MedicationCatalogItemRequest): MedicationCatalogItemRequest {
    const chosen = this.medSensitivity();
    if (chosen === this.medSensitivityBefore) return form;
    return chosen
      ? { ...form, sensitivityCategory: chosen }
      : { ...form, clearSensitivityCategory: true };
  }

  openCreate(): void {
    this.form = this.emptyForm();
    // QA r82 D5150: the scope is chosen, never assumed; a single option is shown and preselected.
    const options = this.scopeOptions();
    const only = options.length === 1 ? options[0] : null;
    this.chosenScope.set(only);
    if (only) this.form.scope = only;
    this.medSensitivityBefore = null;
    this.medSensitivity.set(null);
    this.editing.set(null);
    this.showModal.set(true);
  }

  openEdit(item: MedicationCatalogItemResponse): void {
    this.editing.set(item);
    this.medSensitivityBefore = item.sensitivityCategory ?? null;
    this.medSensitivity.set(this.medSensitivityBefore);
    this.form = {
      nameFr: item.nameFr,
      genericName: item.genericName,
      brandName: item.brandName ?? '',
      atcCode: item.atcCode ?? '',
      form: item.form ?? '',
      strength: item.strength ?? '',
      strengthUnit: item.strengthUnit ?? '',
      rxnormCode: item.rxnormCode ?? '',
      route: item.route ?? '',
      category: item.category ?? '',
      essentialList: item.essentialList ?? false,
      controlled: item.controlled ?? false,
      dispensingClass: this.dispensingClassOf(item),
      description: item.description ?? '',
      changeReason: '',
    };
    this.showModal.set(true);
  }

  /**
   * Go-live D2 (V385): whether the editor changes what prescribing and dispensing read. A new
   * entry always does; an edit does when a name, the ATC or RxNorm code, the form, the strength,
   * the route, the controlled flag or the dispensing class (QA r117) differs from the entry in force.
   */
  needsApproval(): boolean {
    const existing = this.editing();
    if (!existing) return true;
    const text = (value: unknown) => (typeof value === 'string' ? value.trim() : '');
    return (
      APPROVED_FIELDS.some((field) => text(this.form[field]) !== text(existing[field])) ||
      (this.form.controlled ?? false) !== (existing.controlled ?? false) ||
      this.dispensingClassOf(this.form) !== this.dispensingClassOf(existing)
    );
  }

  closeModal(): void {
    this.showModal.set(false);
    this.editing.set(null);
    this.similar.set([]);
    this.similarFor = '';
  }

  /** What the editor's entry is compared by: its name, its form, its strength. */
  private identityKey(): string {
    const text = (value: unknown) => (typeof value === 'string' ? value.trim().toLowerCase() : '');
    // The catalogue it is compared with is part of it: a national proposal is compared with the
    // national list (QA r82 D5150).
    return [
      this.form.nameFr,
      this.form.form,
      this.form.strength,
      this.form.strengthUnit,
      this.editing() ? '' : (this.chosenScope() ?? ''),
    ]
      .map(text)
      .join('|');
  }

  /** The look-alikes of the entry as it is typed now; none once the name, form or strength changed. */
  similarEntries(): MedicationCatalogSimilarEntry[] {
    return this.similarFor === this.identityKey() ? this.similar() : [];
  }

  /** An exact one, in the catalogue or waiting: the proposal would be refused. */
  hasExactDuplicate(): boolean {
    return this.similarEntries().some((entry) => MedicationCatalogComponent.refuses(entry));
  }

  /**
   * Whether a look-alike refuses the proposal: an exact twin in the catalogue or waiting. A withdrawn
   * entry and a proposal refused recently (QA r82 D5154) are shown, never refusing.
   */
  static refuses(entry: MedicationCatalogSimilarEntry): boolean {
    return entry.exact && (entry.state === 'IN_CATALOGUE' || entry.state === 'PENDING');
  }

  /** The look-alikes that are entries or waiting proposals (the refused ones are listed apart). */
  lookAlikes(): MedicationCatalogSimilarEntry[] {
    return this.similarEntries().filter((entry) => entry.state !== 'REFUSED');
  }

  /** QA r82 D5154: the proposals like this one refused recently, each with why. */
  refusedLookAlikes(): MedicationCatalogSimilarEntry[] {
    return this.similarEntries().filter((entry) => entry.state === 'REFUSED');
  }

  /**
   * QA r82 D5155: what the warning asks of the author. An exact twin still waiting is not an entry
   * one can edit: the author waits for its decision, or asks its author to take it back.
   */
  exactHintKey(): string {
    const twin = this.similarEntries().find((entry) => MedicationCatalogComponent.refuses(entry));
    return twin?.state === 'PENDING'
      ? 'PHARMACY.CATALOG_DUPLICATE.EXACT_HINT_PENDING'
      : 'PHARMACY.CATALOG_DUPLICATE.EXACT_HINT';
  }

  /** A catalogue label with its dosage form in the reader's words (QA D4187). */
  catalogLabel(label: string): string {
    return catalogLabel(this.translate, label);
  }

  /** Whether the entry in the editor is new, or renames an entry (its name, form or strength). */
  private changesIdentity(): boolean {
    const existing = this.editing();
    if (!existing) return true;
    const text = (value: unknown) => (typeof value === 'string' ? value.trim() : '');
    return (['nameFr', 'form', 'strength', 'strengthUnit'] as const).some(
      (field) => text(this.form[field]) !== text(existing[field]),
    );
  }

  /**
   * WHO ATC at level 3, 4 or 5: J01 (therapeutic group), J01C (pharmacological
   * subgroup), J01CA (chemical subgroup) or J01CA04 (substance). A 5-character
   * chemical subgroup is a valid ATC code and used to be rejected (D129).
   */
  static readonly ATC_PATTERN = /^[A-Z]\d{2}(?:[A-Z](?:[A-Z](?:\d{2})?)?)?$/;

  /** RxNorm RxCUI: 1–12 digits. */
  static readonly RXNORM_PATTERN = /^\d{1,12}$/;

  isAtcValid(): boolean {
    const value = (this.form.atcCode ?? '').trim().toUpperCase();
    if (value.length === 0) return true;
    return MedicationCatalogComponent.ATC_PATTERN.test(value);
  }

  isRxNormValid(): boolean {
    const value = (this.form.rxnormCode ?? '').trim();
    if (value.length === 0) return true;
    return MedicationCatalogComponent.RXNORM_PATTERN.test(value);
  }

  submitForm(): void {
    // QA D1306 (round 28): a refused field is marked and focused, not only a toast.
    const root = this.host.nativeElement;
    const blank = blankFields(
      { nameFr: this.form.nameFr, genericName: this.form.genericName },
      MED_REQUIRED_IDS,
    );
    if (blank.length > 0) {
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'PHARMACY.NAME_FR', value: this.form.nameFr },
          { labelKey: 'PHARMACY.GENERIC_NAME', value: this.form.genericName },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      refuseFields(root, blank, MED_REQUIRED_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], MED_REQUIRED_IDS, '');
    // The code fields bind their own aria-invalid and hint: focus the field.
    if (!this.isAtcValid()) {
      focusFirstInvalid(root, ['atcCode']);
      this.toast.error(this.translate.instant('PHARMACY.ATC_FORMAT_HINT'));
      return;
    }
    if (!this.isRxNormValid()) {
      focusFirstInvalid(root, ['rxnormCode']);
      this.toast.error(this.translate.instant('PHARMACY.RXNORM_FORMAT_HINT'));
      return;
    }
    if (!this.editing() && !this.chosenScope()) {
      // QA r82 D5150: where the medicine goes is the author's explicit choice.
      const message = this.translate.instant('PHARMACY.CATALOG_SCOPE.REQUIRED');
      refuseFields(root, ['catalog-scope'], ['catalog-scope'], message);
      this.toast.error(message);
      return;
    }
    const proposes = this.needsApproval();
    if (proposes && !(this.form.changeReason ?? '').trim()) {
      focusFirstInvalid(root, ['changeReason']);
      this.toast.error(this.translate.instant('PHARMACY.CATALOG_APPROVAL.CHANGE_REASON_REQUIRED'));
      return;
    }
    // QA D4180: a proposal that names a new medicine is compared with the catalogue first.
    if (proposes && this.changesIdentity() && this.similarFor !== this.identityKey()) {
      this.checkSimilarThenSubmit();
      return;
    }
    if (this.hasExactDuplicate()) {
      this.refuseDuplicate();
      return;
    }
    this.saving.set(true);
    const existing = this.editing();
    const body = this.withSensitivity(this.form);
    // An edit answers the entry; a create answers the version awaiting approval. Neither is read here.
    const req$: Observable<unknown> = existing
      ? this.svc.updateMedication(existing.id, body)
      : this.svc.createMedication(body);

    req$.subscribe({
      next: () => {
        // Go-live D2 (V385): what was proposed is not in force yet, and the toast says so.
        let saved = 'PHARMACY.MED_UPDATED';
        if (proposes && existing) {
          saved = 'PHARMACY.CATALOG_APPROVAL.PROPOSED_TOAST_UPDATE';
        } else if (proposes) {
          saved =
            body.scope === 'NATIONAL'
              ? 'PHARMACY.CATALOG_APPROVAL.PROPOSED_TOAST_CREATE_NATIONAL'
              : 'PHARMACY.CATALOG_APPROVAL.PROPOSED_TOAST_CREATE';
        }
        this.toast.success(this.translate.instant(saved));
        this.closeModal();
        this.saving.set(false);
        this.loadItems();
        this.refreshPendingApprovals();
      },
      error: (err: unknown) => {
        const msg =
          refusalReason(err) ??
          this.translate.instant(
            existing ? 'PHARMACY.MED_UPDATE_FAILED' : 'PHARMACY.MED_CREATE_FAILED',
          );
        this.toast.error(msg);
        this.saving.set(false);
      },
    });
  }

  /**
   * Asks the server what looks like the entry. Nothing found: the proposal goes. Something found: it is
   * shown above the reason and the proposer decides (an exact one cannot be sent). The check failing
   * does not hold a proposal back: the server refuses an exact duplicate whatever this page knows.
   */
  private checkSimilarThenSubmit(): void {
    const key = this.identityKey();
    this.checkingSimilar.set(true);
    this.svc
      .similarMedications(
        {
          nameFr: this.form.nameFr.trim(),
          form: this.form.form,
          strength: this.form.strength,
          strengthUnit: this.form.strengthUnit,
        },
        this.editing()?.id,
        this.editing() ? null : this.chosenScope(),
      )
      .subscribe({
        next: (found) => {
          this.checkingSimilar.set(false);
          this.similar.set(found ?? []);
          this.similarFor = key;
          if (this.similarEntries().length === 0) {
            this.submitForm();
          } else if (this.hasExactDuplicate()) {
            this.refuseDuplicate();
          } else {
            // QA r82 D5154: only a refused proposal looks like it: the toast says that, not « au livret ».
            this.toast.error(
              this.translate.instant(
                this.lookAlikes().length > 0
                  ? 'PHARMACY.CATALOG_DUPLICATE.SIMILAR_TOAST'
                  : 'PHARMACY.CATALOG_DUPLICATE.REFUSED_TOAST',
              ),
            );
          }
        },
        error: () => {
          this.checkingSimilar.set(false);
          this.similar.set([]);
          this.similarFor = key;
          this.submitForm();
        },
      });
  }

  /** The name is marked, with the entry that is already there. */
  private refuseDuplicate(): void {
    const twin = this.similarEntries().find((entry) => MedicationCatalogComponent.refuses(entry));
    const message = this.translate.instant(
      twin?.state === 'PENDING'
        ? 'PHARMACY.CATALOG_DUPLICATE.EXACT_PENDING'
        : 'PHARMACY.CATALOG_DUPLICATE.EXACT_IN_CATALOGUE',
      { label: this.catalogLabel(twin?.label ?? '') },
    );
    refuseFields(this.host.nativeElement, ['nameFr'], MED_REQUIRED_IDS, message);
    this.toast.error(message);
  }

  confirmDelete(item: MedicationCatalogItemResponse): void {
    this.deletingItem.set(item);
    this.showDeleteConfirm.set(true);
  }

  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingItem.set(null);
  }

  /** QA D4190 (r81): a withdrawal says why; who, when and why are then on the entry's history. */
  executeDelete(reason: string): void {
    const item = this.deletingItem();
    if (!item) return;
    this.deleting.set(true);
    this.svc.deleteMedication(item.id, reason).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.MED_DELETED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.loadItems();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.MED_DELETE_FAILED'),
        );
        this.deleting.set(false);
      },
    });
  }

  private emptyForm(): MedicationCatalogItemRequest {
    return {
      nameFr: '',
      genericName: '',
      brandName: '',
      atcCode: '',
      form: '',
      strength: '',
      strengthUnit: '',
      rxnormCode: '',
      route: '',
      category: '',
      essentialList: false,
      controlled: false,
      dispensingClass: 'UNCLASSIFIED',
      description: '',
      changeReason: '',
    };
  }

  /**
   * Go-live D2 (V385): what the row says of an entry's paediatric limits. A default nobody
   * approved here; limits one person set before the approval circuit (provisional, they judge a
   * dose as before); or the version a second person approved.
   */
  doseBadgeKey(item: MedicationCatalogItemResponse): string {
    if (item.pediatricDoseStatus !== 'APPROVED') return 'PHARMACY.DOSING.BADGE_PENDING';
    return item.doseLimitApprovedVersion
      ? 'PHARMACY.CATALOG_APPROVAL.DOSE_BADGE_APPROVED'
      : 'PHARMACY.CATALOG_APPROVAL.DOSE_BADGE_PROVISIONAL';
  }

  /** Whether an item has any paediatric limit on file. */
  hasPediatricLimits(item: MedicationCatalogItemResponse): boolean {
    return (
      item.pediatricMaxDoseMgPerKg != null ||
      item.pediatricMaxDailyMgPerKg != null ||
      item.pediatricMaxSingleDoseMg != null ||
      item.pediatricMaxDailyMg != null ||
      (item.pediatricWeightBands?.length ?? 0) > 0
    );
  }

  openDosing(item: MedicationCatalogItemResponse): void {
    this.dosingForm = {
      pediatricMaxDoseMgPerKg: item.pediatricMaxDoseMgPerKg ?? null,
      pediatricMaxDailyMgPerKg: item.pediatricMaxDailyMgPerKg ?? null,
      pediatricMaxSingleDoseMg: item.pediatricMaxSingleDoseMg ?? null,
      pediatricMaxDailyMg: item.pediatricMaxDailyMg ?? null,
      pediatricManualReviewUnderMonths: item.pediatricManualReviewUnderMonths ?? null,
      pediatricWeightBands: (item.pediatricWeightBands ?? []).map((b) => ({ ...b })),
      pediatricDoseSource: item.pediatricDoseSource ?? null,
      changeReason: '',
    };
    this.dosingItem.set(item);
  }

  closeDosing(): void {
    this.dosingItem.set(null);
  }

  addBand(): void {
    this.dosingForm.pediatricWeightBands = [
      ...this.dosingForm.pediatricWeightBands,
      {
        minWeightKg: null,
        maxWeightKg: null,
        dosePerAdministration: null,
        doseUnit: '',
        maxDosesPerDay: null,
      } as PediatricWeightBand,
    ];
  }

  removeBand(index: number): void {
    this.dosingForm.pediatricWeightBands = this.dosingForm.pediatricWeightBands.filter(
      (_, i) => i !== index,
    );
  }

  saveDosing(): void {
    const item = this.dosingItem();
    if (!item) return;
    if (!this.dosingForm.changeReason.trim()) {
      focusFirstInvalid(this.host.nativeElement, ['dose-reason']);
      this.toast.error(this.translate.instant('PHARMACY.CATALOG_APPROVAL.CHANGE_REASON_REQUIRED'));
      return;
    }
    this.dosingSaving.set(true);
    this.svc.updatePediatricDosing(item.id, this.dosingForm).subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant('PHARMACY.CATALOG_APPROVAL.PROPOSED_TOAST_DOSING'),
        );
        this.dosingSaving.set(false);
        this.closeDosing();
        this.loadItems();
        this.refreshPendingApprovals();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.DOSING.SAVE_FAILED'),
        );
        this.dosingSaving.set(false);
      },
    });
  }

  private emptyDosing(): PediatricDosingRequest {
    return {
      pediatricMaxDoseMgPerKg: null,
      pediatricMaxDailyMgPerKg: null,
      pediatricMaxSingleDoseMg: null,
      pediatricMaxDailyMg: null,
      pediatricManualReviewUnderMonths: null,
      pediatricWeightBands: [],
      pediatricDoseSource: null,
      changeReason: '',
    };
  }
}
