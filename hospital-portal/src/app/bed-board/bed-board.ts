import { textMatches } from '../shared/person-search';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { EnumLabelService } from '../core/enum-label.service';
import { HttpErrorResponse } from '@angular/common/http';
import {
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';

import {
  BedBoard,
  BedBoardEntry,
  BedBoardService,
  BedOccupant,
  WardBoard,
} from '../services/bed-board.service';
import {
  IsolationPrecautionResponse,
  IsolationPrecautionType,
  IsolationService,
} from '../services/isolation.service';
import { TransferOrderResponse, TransferService } from '../services/transfer.service';
import { BedService, WardResponse, newbornBed } from '../services/bed.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { AuthService } from '../auth/auth.service';
import { roleSatisfies } from '../core/role-equivalence';
import { catchError, finalize, forkJoin, of } from 'rxjs';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { UrgentAlertMarkComponent } from '../shared/urgent-alerts/urgent-alert-mark.component';
import { URGENT_ALERT_READER_ROLES } from '../shared/urgent-alerts/urgent-alert-age';
import { UrgentAlertsService } from '../services/urgent-alerts.service';
import { ConfirmDialogComponent } from '../shared/confirm-dialog/confirm-dialog.component';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { MeasurePipe } from '../shared/pipes/measure.pipe';
import { ReasonDialogComponent } from '../shared/reason-dialog/reason-dialog.component';

/**
 * The ward board (Tier 2 items 30, 31 and 32).
 *
 * <p>The occupancy tiles on the admin dashboard answer "how many beds are
 * free". This answers "who is in bay 3, and can the next admission go beside
 * them" — which is the question a charge nurse is actually holding.
 *
 * <p>Isolation is rendered on the bed itself rather than behind a click. The
 * people who most need to see it are the ones who never open the chart: the
 * porter moving the bed and the clerk assigning the next admission.
 *
 * <p>Transfers live here too, because the destination picker is the board: you
 * choose where a patient goes by looking at which beds are free, not by typing
 * an identifier into a separate screen.
 */
/** QA R103-04: the wards a baby under one year may take, in the order the picker offers them. */
const INFANT_WARD_TYPES: readonly string[] = ['NICU', 'MATERNITY', 'PEDIATRIC', 'EMERGENCY'];

@Component({
  selector: 'app-bed-board',
  standalone: true,
  imports: [
    DateTimePipe,
    ConfirmDialogComponent,
    ReasonDialogComponent,
    SubmitGuardDirective,
    MeasurePipe,
    ServerTimePipe,
    CommonModule,
    FormsModule,
    TranslatePipe,
    EnumLabelPipe,
    ModalDialogDirective,
    UrgentAlertMarkComponent,
  ],
  templateUrl: './bed-board.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './bed-board.scss',
})
export class BedBoardComponent implements OnInit {
  private readonly boardService = inject(BedBoardService);
  private readonly isolation = inject(IsolationService);
  private readonly transfers = inject(TransferService);
  private readonly beds = inject(BedService);
  private readonly toast = inject(ToastService);
  private readonly roleContext = inject(RoleContextService);
  /**
   * r96: a platform administrator holding no role at the hospital reads the board; precautions and
   * transfers are clinical acts of a role held there (the server decides).
   */
  protected readonly capabilities = inject(ActingCapabilitiesService);
  private readonly auth = inject(AuthService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly urgentAlerts = inject(UrgentAlertsService);

  private readonly translate = inject(TranslateService);
  private readonly enumLabels = inject(EnumLabelService);
  private readonly hospitalService = inject(HospitalService);
  private readonly router = inject(Router);
  roomLabel(room: string | null | undefined): string {
    const value = room?.trim();
    if (!value) return this.translate.instant('BED_BOARD.NO_ROOM');
    if (/^(salle|chambre|room|bay|sala|habitación)\b/iu.test(value)) return value;
    return this.translate.instant('BED_BOARD.ROOM', { room: value });
  }

  showWardType(ward: WardBoard): boolean {
    const label = this.enumLabels.transform(ward.wardType, 'wardType');
    return (
      label.trim().localeCompare(ward.wardName.trim(), this.translate.getCurrentLang() || 'fr', {
        sensitivity: 'base',
      }) !== 0
    );
  }

  readonly isNetworkView = computed(
    () => this.roleContext.isSuperAdmin() && this.roleContext.globalView(),
  );
  readonly networkWards = signal<WardResponse[]>([]);
  readonly networkHospitals = signal<HospitalResponse[]>([]);
  readonly loadError = signal(false);
  readonly hospitalNamesError = signal(false);
  readonly searchTerm = signal('');
  readonly networkRows = computed(() => {
    const groups = new Map<
      string,
      {
        hospitalId: string;
        name: string;
        code: string;
        wards: number;
        total: number;
        available: number;
        occupied: number;
      }
    >();
    for (const h of this.networkHospitals())
      groups.set(h.id, {
        hospitalId: h.id,
        name: h.name,
        code: h.code,
        wards: 0,
        total: 0,
        available: 0,
        occupied: 0,
      });
    for (const w of this.networkWards()) {
      const h = groups.get(w.hospitalId) ?? {
        hospitalId: w.hospitalId,
        name: w.hospitalId,
        code: '',
        wards: 0,
        total: 0,
        available: 0,
        occupied: 0,
      };
      h.wards++;
      h.total += w.totalBeds;
      h.available += w.availableBeds;
      h.occupied += w.occupiedBeds;
      groups.set(w.hospitalId, h);
    }
    return [...groups.values()].sort((a, b) => a.name.localeCompare(b.name));
  });
  readonly visibleHospitals = computed(() =>
    // QA R104-01: a hospital name typed with or without its accents. QA R108-02: any word of the
    // name, or the hospital's code, finds it, as the hospital pickers do.
    this.networkRows().filter((h) =>
      [h.name, h.code].some((v) => textMatches(v, this.searchTerm())),
    ),
  );
  readonly networkTotals = computed(() =>
    this.networkRows().reduce(
      (sum, h) => ({
        total: sum.total + h.total,
        available: sum.available + h.available,
        occupied: sum.occupied + h.occupied,
      }),
      { total: 0, available: 0, occupied: 0 },
    ),
  );
  private boardRequest = 0;

  occupancy(occupied: number, total: number): number {
    return total ? Math.round((occupied / total) * 1000) / 10 : 0;
  }

  openHospital(hospitalId: string): void {
    void this.router.navigate([], { queryParams: { hospitalId }, queryParamsHandling: 'merge' });
  }

  refresh(): void {
    // Refresh also re-asks for the write capabilities after a failed load.
    this.capabilities.refresh();
    if (this.isNetworkView()) this.loadNetwork();
    else {
      this.loadBoard();
      this.loadPendingTransfers();
    }
  }

  private loadNetwork(): void {
    const request = ++this.boardRequest;
    this.loading.set(true);
    this.loadError.set(false);
    this.hospitalNamesError.set(false);
    this.board.set(null);
    this.pendingTransfers.set([]);
    forkJoin({
      wards: this.beds.getWards(false),
      hospitals: this.hospitalService.list().pipe(
        catchError(() => {
          if (request === this.boardRequest) this.hospitalNamesError.set(true);
          return of<HospitalResponse[]>([]);
        }),
      ),
    })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ wards, hospitals }) => {
          if (request !== this.boardRequest) return;
          this.networkHospitals.set(hospitals);
          this.networkWards.set(wards);
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.boardRequest) return;
          this.networkWards.set([]);
          this.networkHospitals.set([]);
          this.loadError.set(true);
          this.loading.set(false);
        },
      });
  }

  loading = signal(false);
  board = signal<BedBoard | null>(null);
  pendingTransfers = signal<TransferOrderResponse[]>([]);

  /** Filters. Empty ward = all wards. */
  wardFilter = signal<string>('');
  showOnlyIsolation = signal(false);
  showOnlyAvailable = signal(false);

  /** Precaution modal state. */
  showPrecautionModal = signal(false);
  precautionTarget = signal<BedOccupant | null>(null);
  precautionHistory = signal<IsolationPrecautionResponse[]>([]);
  savingPrecaution = signal(false);

  precautionForm: { precautionType: IsolationPrecautionType; reason: string; organism: string } = {
    precautionType: 'CONTACT',
    reason: '',
    organism: '',
  };

  readonly precautionTypes: IsolationPrecautionType[] = [
    'CONTACT',
    'DROPLET',
    'AIRBORNE',
    'PROTECTIVE',
  ];

  /**
   * Isolation and transfers are clinical: IsolationController and
   * TransferController keep the hospital admin off the chart, so offering the
   * buttons to that role only produced 403s (D88).
   */
  readonly canManagePrecautions = this.actsAsAnyOf([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_SUPER_ADMIN',
  ]);

  /** Same roles the backend allows to order and carry out a move. */
  readonly canTransfer = this.canManagePrecautions;

  /** TransferController.WARD_TEAM: the clinical roles plus the front desk. */
  readonly canReadTransfers = this.actsAsAnyOf([
    'ROLE_DOCTOR',
    'ROLE_NURSE',
    'ROLE_MIDWIFE',
    'ROLE_RECEPTIONIST',
    'ROLE_SUPER_ADMIN',
  ]);

  /**
   * QA D229 (D88/D188 again): the session lists every role the account holds,
   * but a token minted after the login role picker carries only the picked
   * one, and `hasRole` on the server reads the token. A multi-role user acting
   * as hospital admin passed the session-only gate and got a 403 on
   * /transfers/pending. The gate therefore needs both: the role context (the
   * picked role, when one is pinned) and the token's own roles.
   */
  private actsAsAnyOf(roles: string[]): boolean {
    if (!this.roleContext.hasAnyActiveRole(roles)) return false;
    const tokenRoles = this.auth.getRoles();
    return tokenRoles.length === 0 || tokenRoles.some((r) => roleSatisfies(roles, r));
  }

  /**
   * QA D651: the beds this patient may take, from /beds/available?patientId=
   * (the same rule the server applies when the order is placed). Empty while
   * it loads, so a bed the server would refuse is never offered; null when the
   * lookup failed, and the server's own refusal is then the backstop.
   */
  readonly eligibleBedIds = signal<Set<string> | null>(null);
  /**
   * QA R103-04: true when every bed offered to this patient is in a ward a baby under one year may take
   * (the server refuses the others), so the picker lists them NICU, then maternity, paediatric, emergency.
   */
  private readonly infantWardOrder = signal(false);

  /** Transfer modal state. */
  showTransferModal = signal(false);
  transferTarget = signal<BedOccupant | null>(null);
  savingTransfer = signal(false);

  transferForm: {
    toBedId: string;
    reason: string;
    isolationOverride: boolean;
    isolationOverrideReason: string;
    laborAcknowledged: boolean;
  } = {
    toBedId: '',
    reason: '',
    isolationOverride: false,
    isolationOverrideReason: '',
    laborAcknowledged: false,
  };

  /**
   * QA D3308 (r70): a woman in active labour is bound for a bed outside a maternity unit. The dialog says
   * so before the order is sent, and the order needs the tick (the server refuses it otherwise). A move
   * between maternity beds asks nothing. A getter, not a computed: the chosen bed is a plain form field.
   */
  get transferNeedsLaborAck(): boolean {
    const target = this.transferTarget();
    if (!target?.inLabor || !this.transferForm.toBedId) {
      return false;
    }
    const chosen = this.destinationOptions().find((o) => o.bedId === this.transferForm.toBedId);
    return !!chosen && !chosen.maternity;
  }

  /** QA D3308: how many beds the search left on the board, said under the search box. */
  readonly searchSummary = computed<{ shown: number; total: number } | null>(() => {
    const current = this.board();
    if (!current || !this.searchTerm().trim()) {
      return null;
    }
    const count = (wards: WardBoard[]) =>
      wards.reduce((sum, w) => sum + w.rooms.reduce((n, r) => n + r.beds.length, 0), 0);
    return { shown: count(this.visibleWards()), total: count(current.wards) };
  });

  /** QA D3308: the pending transfer of a labouring woman being carried out; the confirm says she is in labour. */
  completingLaborTransfer = signal<TransferOrderResponse | null>(null);

  /**
   * Free beds, as the destination picker. Built from the board itself: you
   * choose where a patient goes by seeing what is empty, not by typing an id.
   * Beds already spoken for by a pending transfer are excluded — the backend
   * refuses them, and offering them would be an error waiting to happen.
   */
  readonly destinationOptions = computed<
    { bedId: string; label: string; isolation: boolean; maternity: boolean }[]
  >(() => {
    const current = this.board();
    if (!current) {
      return [];
    }
    const spokenFor = new Set(this.pendingTransfers().map((t) => t.toBedId));
    const eligible = this.eligibleBedIds();
    const stay = this.transferTarget();
    const options = current.wards.flatMap((w) =>
      w.rooms
        .flatMap((r) => r.beds)
        .filter((b) => b.status === 'AVAILABLE' && !spokenFor.has(b.bedId))
        .filter((b) => eligible === null || eligible.has(b.bedId))
        .filter((b) => !stay || stay.newbornStay || !newbornBed(w.wardType, b.bedType))
        .map((b) => ({
          bedId: b.bedId,
          label: `${w.wardName} — ${b.bedNumber}`,
          isolation: w.isolationCapable,
          maternity: w.wardType === 'MATERNITY',
        })),
    );
    // The server already ordered the eligible beds for a baby (NICU, maternity cots, maternity, paediatric,
    // emergency): keep its order instead of the board's ward order.
    if (this.infantWardOrder() && eligible) {
      const position = new Map([...eligible].map((id, index) => [id, index]));
      options.sort((a, b) => (position.get(a.bedId) ?? 0) - (position.get(b.bedId) ?? 0));
    }
    return options;
  });

  /**
   * True when the chosen destination cannot contain the patient's airborne
   * precaution. Drives the override prompt BEFORE submitting, so the refusal
   * is not the first the operator hears of it.
   */
  readonly destinationNeedsOverride = computed<boolean>(() => {
    const target = this.transferTarget();
    if (!target?.requiresIsolationWard || !this.transferForm.toBedId) {
      return false;
    }
    const chosen = this.destinationOptions().find((o) => o.bedId === this.transferForm.toBedId);
    return !!chosen && !chosen.isolation;
  });

  /** Wards after the filters, so the template stays declarative. */
  readonly visibleWards = computed<WardBoard[]>(() => {
    const current = this.board();
    if (!current) {
      return [];
    }
    const wardId = this.wardFilter();
    const isolationOnly = this.showOnlyIsolation();
    const availableOnly = this.showOnlyAvailable();
    const term = this.searchTerm().toLowerCase().trim();

    return current.wards
      .filter((w) => !wardId || w.wardId === wardId)
      .map((w) => ({
        ...w,
        rooms: w.rooms
          .map((room) => ({
            ...room,
            beds: room.beds.filter(
              (bed) =>
                this.matches(bed, isolationOnly, availableOnly) &&
                (!term ||
                  [
                    bed.bedNumber,
                    bed.occupant?.patientName,
                    bed.occupant?.mrn,
                    w.wardName,
                    room.roomNumber,
                  ].some((value) => textMatches(value, term))),
            ),
          }))
          .filter((room) => room.beds.length > 0),
      }))
      .filter((w) => w.rooms.length > 0);
  });

  /** Every mismatch on the board — an airborne case in a ward that cannot hold it. */
  readonly mismatches = computed<BedOccupant[]>(() => {
    const current = this.board();
    if (!current) {
      return [];
    }
    return current.wards
      .flatMap((w) => w.rooms)
      .flatMap((r) => r.beds)
      .map((b) => b.occupant)
      .filter((o): o is BedOccupant => !!o && o.isolationMismatch);
  });

  ngOnInit(): void {
    this.capabilities.refresh();
    if (this.isNetworkView()) {
      this.loadNetwork();
      return;
    }
    this.loadBoard();
    this.loadPendingTransfers();
    this.loadUrgentAlertMarks();
  }

  /**
   * QA D4101 (r81): the patients with an urgent alert nobody has acknowledged; their bed card carries the mark.
   * Read for the roles such an alert is filed to, and never in the network view (no single hospital there).
   */
  loadUrgentAlertMarks(): void {
    if (this.isNetworkView()) return;
    if (!this.roleContext.hasAnyActiveRole(URGENT_ALERT_READER_ROLES)) return;
    this.urgentAlerts.resetMarks();
    this.urgentAlerts.refreshMarks();
  }

  loadPendingTransfers(): void {
    if (this.isNetworkView()) return;
    if (!this.canReadTransfers) return;
    this.transfers
      .getPending()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => this.pendingTransfers.set(list),
        error: (err: unknown) => {
          // The worklist only marks held beds; a refusal (D188) is the server
          // applying decision D5, not a load failure.
          this.pendingTransfers.set([]);
          if ((err as { status?: number } | null)?.status === 403) return;
          this.toast.error(this.translate.instant('BED_BOARD.TRANSFERS_LOAD_ERROR'));
        },
      });
  }

  loadBoard(): void {
    if (this.isNetworkView()) {
      this.loadNetwork();
      return;
    }
    const request = ++this.boardRequest;
    this.loading.set(true);
    this.loadError.set(false);
    this.boardService
      .getBoard()
      .pipe(
        takeUntilDestroyed(this.destroyRef),
        finalize(() => {
          if (request === this.boardRequest) this.loading.set(false);
        }),
      )
      .subscribe({
        next: (board) => {
          if (request !== this.boardRequest) return;
          this.board.set(board);
          this.loading.set(false);
        },
        error: () => {
          if (request !== this.boardRequest) return;
          this.board.set(null);
          this.loadError.set(true);
          this.toast.error(this.translate.instant('BED_BOARD.LOAD_ERROR'));
          this.loading.set(false);
        },
      });
  }

  private matches(bed: BedBoardEntry, isolationOnly: boolean, availableOnly: boolean): boolean {
    if (availableOnly && bed.status !== 'AVAILABLE') {
      return false;
    }
    if (isolationOnly && (!bed.occupant || bed.occupant.isolationPrecautions.length === 0)) {
      return false;
    }
    return true;
  }

  bedStatusClass(bed: BedBoardEntry): string {
    if (bed.occupant?.isolationMismatch) {
      return 'bed-tile bed-mismatch';
    }
    if (bed.occupant && bed.occupant.isolationPrecautions.length > 0) {
      return 'bed-tile bed-isolation';
    }
    return `bed-tile bed-${bed.status.toLowerCase().replace(/_/g, '-')}`;
  }

  precautionClass(type: IsolationPrecautionType): string {
    return `chip chip-${type.toLowerCase()}`;
  }

  /** A bed marked OCCUPIED that no admission points at. */
  get hasOrphanedBeds(): boolean {
    return (this.board()?.census.orphanedOccupiedBeds ?? 0) > 0;
  }

  // ── Precautions ─────────────────────────────────────────────────────

  openPrecautions(occupant: BedOccupant): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.precautionTarget.set(occupant);
    this.precautionForm = { precautionType: 'CONTACT', reason: '', organism: '' };
    this.precautionHistory.set([]);
    this.showPrecautionModal.set(true);

    this.isolation.getActiveForPatient(occupant.patientId).subscribe({
      next: (list) => this.precautionHistory.set(list),
      error: () => this.toast.error(this.translate.instant('BED_BOARD.PRECAUTIONS_LOAD_ERROR')),
    });
  }

  closePrecautions(): void {
    this.showPrecautionModal.set(false);
    this.precautionTarget.set(null);
  }

  submitPrecaution(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const target = this.precautionTarget();
    if (!target || !this.precautionForm.reason.trim()) {
      return;
    }
    this.savingPrecaution.set(true);
    this.isolation
      .startPrecaution({
        patientId: target.patientId,
        admissionId: target.admissionId,
        precautionType: this.precautionForm.precautionType,
        reason: this.precautionForm.reason.trim(),
        suspectedOrganism: this.precautionForm.organism.trim() || undefined,
      })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('BED_BOARD.PRECAUTION_STARTED'));
          this.savingPrecaution.set(false);
          this.closePrecautions();
          this.loadBoard();
        },
        error: (err: HttpErrorResponse) => {
          this.toast.error(this.serverReason(err, 'BED_BOARD.PRECAUTION_ERROR'));
          this.savingPrecaution.set(false);
        },
      });
  }

  /** QA D1201: the precaution being lifted; the shared reason dialog asks why. */
  discontinuing = signal<IsolationPrecautionResponse | null>(null);
  discontinueBusy = signal(false);

  discontinue(precaution: IsolationPrecautionResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.discontinuing.set(precaution);
  }

  confirmDiscontinue(precaution: IsolationPrecautionResponse, reason: string): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    if (this.discontinueBusy()) return;
    this.discontinueBusy.set(true);
    this.isolation
      .discontinuePrecaution(precaution.id, { discontinuationReason: reason })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('BED_BOARD.PRECAUTION_LIFTED'));
          this.discontinueBusy.set(false);
          this.discontinuing.set(null);
          const target = this.precautionTarget();
          if (target) {
            this.openPrecautions(target);
          }
          this.loadBoard();
        },
        error: (err: HttpErrorResponse) => {
          this.discontinueBusy.set(false);
          this.toast.error(this.serverReason(err, 'BED_BOARD.DISCONTINUE_ERROR'));
        },
      });
  }

  // ── Transfers ───────────────────────────────────────────────────────

  openTransfer(occupant: BedOccupant): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.transferTarget.set(occupant);
    this.transferForm = {
      toBedId: '',
      reason: '',
      isolationOverride: false,
      isolationOverrideReason: '',
      laborAcknowledged: false,
    };
    this.eligibleBedIds.set(new Set());
    this.infantWardOrder.set(false);
    this.beds
      .getAvailableBeds(occupant.patientId)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (list) => {
          if (this.transferTarget() === occupant) {
            this.eligibleBedIds.set(new Set(list.map((b) => b.id)));
            this.infantWardOrder.set(
              list.length > 0 &&
                list.every((b) => !!b.wardType && INFANT_WARD_TYPES.includes(b.wardType)),
            );
          }
        },
        error: () => {
          if (this.transferTarget() === occupant) {
            this.eligibleBedIds.set(null);
          }
        },
      });
    this.showTransferModal.set(true);
  }

  closeTransfer(): void {
    this.showTransferModal.set(false);
    this.transferTarget.set(null);
    this.eligibleBedIds.set(null);
  }

  /** Blocked until the override is acknowledged with a reason. */
  get transferSubmittable(): boolean {
    if (!this.transferForm.toBedId || !this.transferForm.reason.trim()) {
      return false;
    }
    if (this.transferNeedsLaborAck && !this.transferForm.laborAcknowledged) {
      return false;
    }
    if (this.destinationNeedsOverride()) {
      return (
        this.transferForm.isolationOverride && !!this.transferForm.isolationOverrideReason.trim()
      );
    }
    return true;
  }

  submitTransfer(): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    const target = this.transferTarget();
    if (!target || !this.transferSubmittable) {
      return;
    }
    const override = this.destinationNeedsOverride();
    this.savingTransfer.set(true);
    this.transfers
      .requestTransfer({
        admissionId: target.admissionId,
        toBedId: this.transferForm.toBedId,
        reason: this.transferForm.reason.trim(),
        isolationOverride: override || undefined,
        isolationOverrideReason: override
          ? this.transferForm.isolationOverrideReason.trim()
          : undefined,
        laborAcknowledged: this.transferNeedsLaborAck ? true : undefined,
      })
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('BED_BOARD.TRANSFER_ORDERED'));
          this.savingTransfer.set(false);
          this.closeTransfer();
          this.refreshAll();
        },
        error: (err: HttpErrorResponse) => {
          this.toast.error(this.serverReason(err, 'BED_BOARD.TRANSFER_ERROR'));
          this.savingTransfer.set(false);
        },
      });
  }

  /**
   * QA D631: a refused write (4xx) carries the server's reason, already in the
   * reader's language ("a transfer is already pending"); a generic toast hid
   * it. A 5xx or a network failure keeps the generic text.
   */
  private serverReason(err: HttpErrorResponse, fallbackKey: string): string {
    const message = err?.status >= 400 && err.status < 500 ? err.error?.message : null;
    return typeof message === 'string' && message.trim()
      ? message
      : this.translate.instant(fallbackKey);
  }

  completeTransfer(order: TransferOrderResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    // QA D3308: a labouring woman bound for a bed outside maternity is moved only after the warning.
    if (order.laborAcknowledgementRequired) {
      this.completingLaborTransfer.set(order);
      return;
    }
    this.sendCompletion(order, false);
  }

  /** QA D3308: the labour warning was read and confirmed. */
  confirmLaborTransferCompletion(order: TransferOrderResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.completingLaborTransfer.set(null);
    this.sendCompletion(order, true);
  }

  private sendCompletion(order: TransferOrderResponse, laborAcknowledged: boolean): void {
    this.transfers
      .completeTransfer(order.id, laborAcknowledged ? { laborAcknowledged: true } : {})
      .subscribe({
        next: () => {
          this.toast.success(this.translate.instant('BED_BOARD.TRANSFER_COMPLETED'));
          this.refreshAll();
        },
        error: (err: HttpErrorResponse) =>
          this.toast.error(this.serverReason(err, 'BED_BOARD.TRANSFER_COMPLETE_ERROR')),
      });
  }

  /** QA D1201: the pending transfer being cancelled; the shared reason dialog asks why. */
  cancellingTransfer = signal<TransferOrderResponse | null>(null);
  cancelTransferBusy = signal(false);

  cancelTransfer(order: TransferOrderResponse): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    this.cancellingTransfer.set(order);
  }

  confirmCancelTransfer(order: TransferOrderResponse, reason: string): void {
    if (!this.capabilities.canWrite('clinicalWrite')) return;
    if (this.cancelTransferBusy()) return;
    this.cancelTransferBusy.set(true);
    this.transfers.cancelTransfer(order.id, { cancellationReason: reason }).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('BED_BOARD.TRANSFER_CANCELLED'));
        this.cancelTransferBusy.set(false);
        this.cancellingTransfer.set(null);
        this.refreshAll();
      },
      error: (err: HttpErrorResponse) => {
        this.cancelTransferBusy.set(false);
        this.toast.error(this.serverReason(err, 'BED_BOARD.TRANSFER_CANCEL_ERROR'));
      },
    });
  }

  /** A transfer changes both the board and the worklist, so reload both. */
  private refreshAll(): void {
    this.loadBoard();
    this.loadPendingTransfers();
  }
}
