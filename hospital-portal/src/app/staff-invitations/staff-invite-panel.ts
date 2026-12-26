import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  StaffInvitationSent,
  StaffInvitationService,
  StaffInvitationStatus,
} from '../services/staff-invitation.service';
import { DepartmentLookupService, DepartmentOption } from '../services/department-lookup.service';
import { RoleResponse } from '../services/role.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { refusalReason, refusedFieldReasons } from '../shared/refusal-reason';
import { refuseFields } from '../shared/forms/invalid-fields';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { FormControlStyleDirective } from '../shared/forms/form-control-style.directive';
import { allRows } from '../shared/all-pages';

/** The translation key of each state of a sent invitation (no key is built by concatenation). */
const STATUS_KEYS: Readonly<Record<StaffInvitationStatus, string>> = {
  PENDING: 'STAFF_INVITE.STATUS.PENDING',
  ACCEPTED: 'STAFF_INVITE.STATUS.ACCEPTED',
  // Never sent to the inviting hospital, which is not told of a refusal: it reads as waiting.
  DECLINED: 'STAFF_INVITE.STATUS.PENDING',
  EXPIRED: 'STAFF_INVITE.STATUS.EXPIRED',
  WITHDRAWN: 'STAFF_INVITE.STATUS.WITHDRAWN',
};

/** The field each name of the request is typed in. */
const FIELD_IDS = {
  identifier: 'staff-invite-identifier',
  roleId: 'staff-invite-role',
  departmentId: 'staff-invite-department',
};

/**
 * V755: « Inviter depuis un autre établissement ». A hospital admin names a person who already holds
 * a staff account at another facility by one exact identifier, with the role and optionally the
 * department; the answer is the same whether or not an account matched. Below, the invitations this
 * hospital sent and their state; the person is named only once they accepted.
 */
@Component({
  selector: 'app-staff-invite-panel',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    TranslateModule,
    RoleLabelPipe,
    DateTimePipe,
    ServerTimePipe,
    SubmitGuardDirective,
    ModalDialogDirective,
    FormControlStyleDirective,
  ],
  templateUrl: './staff-invite-panel.html',
  styleUrl: './staff-invite-panel.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffInvitePanelComponent {
  private readonly service = inject(StaffInvitationService);
  private readonly departments = inject(DepartmentLookupService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly confirmService = inject(ConfirmService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** The roles the admin may grant (the page's grantable list: no admin role, never PATIENT). */
  readonly roles = input<RoleResponse[]>([]);

  /** Shown to a hospital admin acting at a hospital only: the server admits no one else. */
  readonly canInvite = computed(
    () =>
      this.roleContext.hasAnyActiveRole(['ROLE_HOSPITAL_ADMIN']) &&
      !!this.roleContext.activeHospitalId,
  );

  readonly open = signal(false);
  readonly saving = signal(false);
  readonly identifier = signal('');
  readonly roleId = signal('');
  readonly departmentId = signal('');
  /** The server's answer, shown as sent: it is the same whatever the identifier matched. */
  readonly answer = signal<string | null>(null);
  readonly departmentOptions = signal<DepartmentOption[]>([]);

  readonly sentOpen = signal(false);
  readonly sent = signal<StaffInvitationSent[]>([]);
  readonly sentLoading = signal(false);
  readonly sentError = signal(false);

  /** The invitation being taken back; one at a time. */
  readonly withdrawing = signal(false);

  statusKey(status: StaffInvitationStatus): string {
    return STATUS_KEYS[status] ?? STATUS_KEYS.PENDING;
  }

  openDialog(): void {
    this.identifier.set('');
    this.roleId.set('');
    this.departmentId.set('');
    this.answer.set(null);
    this.open.set(true);
    const hospitalId = this.roleContext.activeHospitalId;
    if (hospitalId) {
      this.departments.getActiveDepartments(hospitalId).subscribe({
        next: (list) => this.departmentOptions.set(list),
        error: () => this.departmentOptions.set([]),
      });
    }
  }

  close(): void {
    this.open.set(false);
  }

  submit(): void {
    // The submit guard has named and marked what is missing before this runs.
    if (this.saving() || this.identifier().trim() === '' || this.roleId() === '') return;
    this.saving.set(true);
    this.service
      .invite({
        identifier: this.identifier().trim(),
        roleId: this.roleId(),
        departmentId: this.departmentId() || null,
      })
      .subscribe({
        next: (res) => {
          this.saving.set(false);
          this.answer.set(res?.message ?? this.translate.instant('STAFF_INVITE.SENT_FALLBACK'));
          this.identifier.set('');
          if (this.sentOpen()) this.loadSent();
        },
        error: (err) => {
          this.saving.set(false);
          const refused = refusedFieldReasons(err, FIELD_IDS);
          if (refused.length) {
            refuseFields(
              this.host.nativeElement,
              refused.map(([id, message]) => ({ id, message })),
              Object.values(FIELD_IDS),
            );
          }
          this.toast.error(refusalReason(err) ?? this.translate.instant('STAFF_INVITE.SEND_ERROR'));
        },
      });
  }

  async withdraw(row: StaffInvitationSent): Promise<void> {
    const confirmed = await this.confirmService.ask({
      titleKey: 'STAFF_INVITE.WITHDRAW_TITLE',
      messageKey: 'STAFF_INVITE.WITHDRAW_MESSAGE',
      confirmKey: 'STAFF_INVITE.WITHDRAW',
    });
    if (!confirmed || this.withdrawing()) return;
    this.withdrawing.set(true);
    this.service.withdraw(row.id).subscribe({
      next: () => {
        this.withdrawing.set(false);
        this.toast.success(this.translate.instant('STAFF_INVITE.WITHDRAWN_DONE'));
        this.loadSent();
      },
      error: (err) => {
        this.withdrawing.set(false);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('STAFF_INVITE.WITHDRAW_ERROR'),
        );
        this.loadSent();
      },
    });
  }

  toggleSent(): void {
    const next = !this.sentOpen();
    this.sentOpen.set(next);
    if (next) this.loadSent();
  }

  loadSent(): void {
    this.sentLoading.set(true);
    this.sentError.set(false);
    allRows((page, size) => this.service.listSent(page, size)).subscribe({
      next: (rows) => {
        this.sent.set(rows);
        this.sentLoading.set(false);
      },
      error: () => {
        this.sentLoading.set(false);
        this.sentError.set(true);
      },
    });
  }
}
