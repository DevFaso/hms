import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import {
  DoseLimitSnapshot,
  FormularySnapshot,
  MedicationCatalogItemResponse,
  MedicationCatalogVersion,
  PharmacyService,
} from '../services/pharmacy.service';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { KeyLabelPipe } from '../shared/pipes/key-label.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { allRows } from '../shared/all-pages';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';
import { refusalReason } from '../shared/refusal-reason';
import { catalogFormLabel, catalogLabel, catalogRouteLabel } from './catalog-label';

/** One line of a version: a field, what was in force and what is proposed. */
export interface VersionLine {
  field: string;
  before: string;
  after: string;
  changed: boolean;
}

/** What a formulary version carries, in the order a pharmacist reads an entry. */
const FORMULARY_FIELDS: readonly (keyof FormularySnapshot)[] = [
  'nameFr',
  'genericName',
  'brandName',
  'atcCode',
  'form',
  'strength',
  'strengthUnit',
  'route',
  'rxnormCode',
  'tallManName',
  'controlled',
  'dispensingClass',
  'active',
];

/** What a new entry also carries (edited directly afterwards, so never part of a later version). */
const NEW_ENTRY_FIELDS: readonly (keyof FormularySnapshot)[] = [
  'category',
  'essentialList',
  'description',
];

const DOSE_FIELDS: readonly (keyof DoseLimitSnapshot)[] = [
  'maxDoseMgPerKg',
  'maxDailyMgPerKg',
  'maxSingleDoseMg',
  'maxDailyMg',
  'manualReviewUnderMonths',
  'weightBands',
  'source',
];

/**
 * Go-live D2 (V385): the approval circuit of the medication catalogue, as the pharmacy reads it.
 *
 * Without an entry: the hospital's queue (versions awaiting approval) and its history (every
 * version, decided or not). With an entry: that entry's versions, the latest first.
 *
 * A version shows what is proposed beside what was in force, who proposed it, when and why, and
 * what became of it. Approve and refuse are offered only where the server says this user may
 * (the right role at this hospital, and never their own proposal); a refusal asks its reason.
 */
@Component({
  selector: 'app-medication-catalog-approvals',
  standalone: true,
  imports: [DateTimePipe, KeyLabelPipe, TranslateModule, ServerTimePipe, ReasonDialogComponent],
  templateUrl: './medication-catalog-approvals.html',
  styleUrl: './medication-catalog-approvals.scss',
  changeDetection: ChangeDetectionStrategy.Eager,
})
export class MedicationCatalogApprovalsComponent {
  private readonly svc = inject(PharmacyService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirm = inject(ConfirmService);
  private readonly roleContext = inject(RoleContextService);

  /**
   * QA r82 D5151: the super-admin with no hospital picked reads the national list's queue, which
   * a platform administrator decides; the intro says so instead of naming the hospital's approvers.
   */
  readonly platformQueue = computed(
    () =>
      this.roleContext.hasAnyActiveRoleExactly(['ROLE_SUPER_ADMIN']) &&
      !this.roleContext.hasHospitalScope(),
  );

  /** A version of the national list (no hospital of its own). */
  national(version: MedicationCatalogVersion): boolean {
    return !version.hospitalId;
  }

  /** Why the caller cannot decide it: who does (QA r82 D5151, the national list's own sentence). */
  roleNoteKey(version: MedicationCatalogVersion): string {
    return this.national(version)
      ? 'PHARMACY.CATALOG_APPROVAL.ROLE_NOTE.PLATFORM'
      : `PHARMACY.CATALOG_APPROVAL.ROLE_NOTE.${version.kind}`;
  }

  /** The look-alikes that are entries or waiting proposals; the refused ones are listed apart. */
  lookAlikes(version: MedicationCatalogVersion) {
    return (version.similarEntries ?? []).filter((entry) => entry.state !== 'REFUSED');
  }

  /** QA r82 D5154: the proposals like this one refused recently, each with why. */
  refusedLookAlikes(version: MedicationCatalogVersion) {
    return (version.similarEntries ?? []).filter((entry) => entry.state === 'REFUSED');
  }

  /** The entry whose history is shown; none for the hospital's queue. */
  readonly entry = input<MedicationCatalogItemResponse | null>(null);
  /** Bumped by the host to have the versions read again (a version was just proposed). */
  readonly reloadKey = input(0);
  /** A version was approved, refused or withdrawn: the catalogue and the counts may have moved. */
  readonly decided = output<void>();
  /** How many versions await approval, each time the queue is read. */
  readonly pendingCount = output<number>();

  readonly view = signal<'PENDING' | 'HISTORY'>('PENDING');
  readonly versions = signal<MedicationCatalogVersion[]>([]);
  readonly loading = signal(true);
  readonly loadFailed = signal(false);
  readonly acting = signal<string | null>(null);
  private readVersion = 0;

  /** The version being refused: the shared reason dialog is open on it. */
  readonly refusing = signal<MedicationCatalogVersion | null>(null);

  readonly forOneEntry = computed(() => !!this.entry());

  /** What an empty list says: no version for this entry, none waiting, or none at all. */
  readonly emptyKey = computed(() => {
    if (this.forOneEntry()) return 'PHARMACY.CATALOG_APPROVAL.EMPTY_ENTRY';
    return this.view() === 'PENDING'
      ? 'PHARMACY.CATALOG_APPROVAL.EMPTY_PENDING'
      : 'PHARMACY.CATALOG_APPROVAL.EMPTY_HISTORY';
  });

  constructor() {
    // Reads again whenever the entry or the view changes.
    effect(() => {
      this.entry();
      this.view();
      this.reloadKey();
      this.load();
    });
  }

  show(view: 'PENDING' | 'HISTORY'): void {
    this.view.set(view);
  }

  load(): void {
    const version = ++this.readVersion;
    this.loading.set(true);
    this.loadFailed.set(false);
    const entry = this.entry();
    const pending = !entry && this.view() === 'PENDING';
    const failed = () => {
      if (version !== this.readVersion) return;
      this.versions.set([]);
      this.loadFailed.set(true);
      this.loading.set(false);
    };
    if (entry) {
      this.svc.catalogVersionHistory(entry.id).subscribe({
        next: (list) => {
          if (version !== this.readVersion) return;
          this.versions.set(list ?? []);
          this.loading.set(false);
        },
        error: failed,
      });
      return;
    }
    // Every page: a queue cut at one page would hide a version that waits (QA D1347).
    allRows((page, size) =>
      this.svc.listCatalogVersions(pending ? 'PENDING_APPROVAL' : null, page, size),
    ).subscribe({
      next: (rows) => {
        if (version !== this.readVersion) return;
        this.versions.set(rows);
        this.loading.set(false);
        if (pending) {
          this.pendingCount.emit(rows.length);
        }
      },
      error: failed,
    });
  }

  /** The lines of a version: every field for a new entry, else what it carries, changes marked. */
  lines(version: MedicationCatalogVersion): VersionLine[] {
    const changed = new Set(version.changedFields ?? []);
    if (version.kind === 'DOSE_LIMIT') {
      const after = version.doseLimits ?? {};
      const before = version.previousDoseLimits ?? {};
      return DOSE_FIELDS.map((field) => ({
        field,
        before: this.doseValue(before, field),
        after: this.doseValue(after, field),
        changed: changed.has(field),
      })).filter((line) => line.changed || line.after !== '—' || line.before !== '—');
    }
    const after = version.formulary ?? {};
    const before = version.previousFormulary;
    const fields =
      version.changeType === 'CREATE'
        ? [...FORMULARY_FIELDS, ...NEW_ENTRY_FIELDS]
        : FORMULARY_FIELDS;
    return fields
      .map((field) => ({
        field,
        before: before ? this.formularyValue(before, field) : '—',
        after: this.formularyValue(after, field),
        changed: changed.has(field),
      }))
      .filter((line) => line.changed || line.after !== '—' || line.before !== '—');
  }

  private formularyValue(snapshot: FormularySnapshot, field: keyof FormularySnapshot): string {
    const value = snapshot[field];
    if (typeof value === 'boolean') {
      return this.translate.instant(value ? 'COMMON.YES' : 'COMMON.NO');
    }
    // QA D4187 (r81): the form and the route in the reader's words, as the catalogue table writes them.
    if (field === 'form') return catalogFormLabel(this.translate, value as string | null);
    if (field === 'route') return catalogRouteLabel(this.translate, value as string | null);
    // QA r117: the class in the reader's words; a version that predates it is unclassified.
    if (field === 'dispensingClass') {
      return this.translate.instant(
        `PHARMACY.DISPENSING_CLASS.${(value as string) || 'UNCLASSIFIED'}`,
      );
    }
    return value == null || value === '' ? '—' : String(value);
  }

  /** The entry a version is about, its dosage form in the reader's words (QA D4187). */
  /**
   * QA D4754 (r82): the status a version is read under in the history. An approved version of an entry
   * that a later withdrawal took off the formulary (and no later approval put back) is no longer in
   * force: it reads « Validée, plus en vigueur (retirée du livret) », not « Validée, en vigueur ».
   */
  shownStatus(version: MedicationCatalogVersion): string {
    if (version.status !== 'APPROVED') return version.status;
    const same = this.versions().filter(
      (v) => v.catalogItemId === version.catalogItemId && v.kind === version.kind,
    );
    const withdrawal = same
      .filter(
        (v) =>
          v.changeType === 'WITHDRAWAL' &&
          v.status === 'RECORDED' &&
          v.versionNumber > version.versionNumber,
      )
      .reduce<number | null>((max, v) => Math.max(max ?? 0, v.versionNumber), null);
    if (withdrawal === null) return version.status;
    const backInForce = same.some((v) => v.status === 'APPROVED' && v.versionNumber > withdrawal);
    return backInForce ? version.status : 'APPROVED_WITHDRAWN';
  }

  label(text: string | null | undefined): string {
    return catalogLabel(this.translate, text);
  }

  /** A version still waiting; a decided one shows what it replaced, not what is in force now (QA D4189). */
  waiting(version: MedicationCatalogVersion): boolean {
    return version.status === 'PENDING_APPROVAL';
  }

  private doseValue(snapshot: DoseLimitSnapshot, field: keyof DoseLimitSnapshot): string {
    if (field === 'weightBands') {
      const bands = snapshot.weightBands ?? [];
      if (bands.length === 0) return '—';
      return bands
        .map((band) =>
          this.translate.instant('PHARMACY.CATALOG_APPROVAL.BAND', {
            min: band.minWeightKg ?? '0',
            max: band.maxWeightKg ?? '∞',
            // The dose and its unit as one value, as the pharmacy wrote them ("1 cp").
            dose: `${band.dosePerAdministration ?? '—'} ${band.doseUnit ?? ''}`.trim(),
            perDay: band.maxDosesPerDay ?? '—',
          }),
        )
        .join(' ; ');
    }
    const value = snapshot[field];
    return value == null || value === '' ? '—' : String(value);
  }

  /**
   * QA D4189 (r81): « Valider » acted on one click, and a decided version cannot be undone. The approver is
   * asked once, with the entry named and, when the catalogue already holds one that looks like it (QA D4180),
   * that entry said again.
   */
  async approve(version: MedicationCatalogVersion): Promise<void> {
    // The confirmation names what is in the catalogue or waiting; a refused proposal is on the card.
    const similar = this.lookAlikes(version);
    const sure = await this.confirm.ask({
      titleKey: 'PHARMACY.CATALOG_APPROVAL.APPROVE_CONFIRM_TITLE',
      messageKey:
        similar.length > 0
          ? 'PHARMACY.CATALOG_APPROVAL.APPROVE_CONFIRM_SIMILAR'
          : 'PHARMACY.CATALOG_APPROVAL.APPROVE_CONFIRM_MESSAGE',
      params: {
        label: this.label(version.itemLabel),
        similar: similar.map((entry) => this.label(entry.label)).join(' ; '),
      },
      confirmKey: 'PHARMACY.CATALOG_APPROVAL.APPROVE',
      dismissKey: 'COMMON.BACK',
    });
    if (!sure) return;
    this.act(version, this.svc.approveCatalogVersion(version.id), 'APPROVED_TOAST');
  }

  /** The author takes their waiting proposal back, after being asked once. */
  async withdraw(version: MedicationCatalogVersion): Promise<void> {
    const sure = await this.confirm.ask({
      titleKey: 'PHARMACY.CATALOG_APPROVAL.WITHDRAW_CONFIRM',
      confirmKey: 'PHARMACY.CATALOG_APPROVAL.WITHDRAW',
      dismissKey: 'COMMON.BACK',
    });
    if (!sure) return;
    this.act(version, this.svc.withdrawCatalogVersion(version.id), 'WITHDRAWN_TOAST');
  }

  startRefusal(version: MedicationCatalogVersion): void {
    this.refusing.set(version);
  }

  cancelRefusal(): void {
    this.refusing.set(null);
  }

  /** The refusal, with the reason the shared dialog asked for (never blank). */
  confirmRefusal(version: MedicationCatalogVersion, reason: string): void {
    this.act(version, this.svc.rejectCatalogVersion(version.id, reason), 'REFUSED_TOAST');
  }

  private act(
    version: MedicationCatalogVersion,
    call$: ReturnType<PharmacyService['approveCatalogVersion']>,
    toastKey: string,
  ): void {
    if (this.acting()) return;
    this.acting.set(version.id);
    call$.subscribe({
      next: () => {
        this.toast.success(this.translate.instant(`PHARMACY.CATALOG_APPROVAL.${toastKey}`));
        this.acting.set(null);
        this.refusing.set(null);
        this.load();
        this.decided.emit();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.CATALOG_APPROVAL.ACTION_FAILED'),
        );
        this.acting.set(null);
      },
    });
  }
}
