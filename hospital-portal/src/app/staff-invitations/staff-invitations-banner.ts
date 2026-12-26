import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import {
  StaffInvitationReceived,
  StaffInvitationService,
} from '../services/staff-invitation.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { SessionScopeService } from '../core/session-scope.service';
import { refusalReason } from '../shared/refusal-reason';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { DateTimePipe } from '../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../shared/pipes/server-time.pipe';

/**
 * V755: the invitations of the signed-in account, from hospitals that ask it to join their staff.
 * Each names the inviting hospital and the role; the person accepts or declines here, from their own
 * account. Nothing is granted before « Accepter ». Shown on every staff page until answered.
 */
@Component({
  selector: 'app-staff-invitations-banner',
  standalone: true,
  imports: [CommonModule, TranslateModule, RoleLabelPipe, DateTimePipe, ServerTimePipe],
  templateUrl: './staff-invitations-banner.html',
  styleUrl: './staff-invitations-banner.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffInvitationsBannerComponent implements OnInit {
  private readonly service = inject(StaffInvitationService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly sessionScope = inject(SessionScopeService);
  private readonly roleContext = inject(RoleContextService);

  readonly invitations = signal<StaffInvitationReceived[]>([]);
  /** The invitation whose answer is on its way (its buttons are disabled). */
  readonly busyId = signal<string | null>(null);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.service.listMine().subscribe({
      next: (list) => this.invitations.set(list ?? []),
      // A banner that cannot load stays hidden: the invitations wait in the list for the next page.
      error: () => this.invitations.set([]),
    });
  }

  accept(invitation: StaffInvitationReceived): void {
    this.answer(invitation, true);
  }

  decline(invitation: StaffInvitationReceived): void {
    this.answer(invitation, false);
  }

  private answer(invitation: StaffInvitationReceived, accepting: boolean): void {
    if (this.busyId()) return;
    this.busyId.set(invitation.id);
    const call = accepting
      ? this.service.accept(invitation.id)
      : this.service.decline(invitation.id);
    call.subscribe({
      next: () => {
        this.busyId.set(null);
        this.invitations.update((list) => list.filter((i) => i.id !== invitation.id));
        if (accepting) this.offerTheNewHospital();
        this.toast.success(
          this.translate.instant(
            accepting ? 'STAFF_INVITE.BANNER.ACCEPTED' : 'STAFF_INVITE.BANNER.DECLINED',
          ),
        );
      },
      error: (err) => {
        this.busyId.set(null);
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('STAFF_INVITE.BANNER.ANSWER_ERROR'),
        );
        this.load();
      },
    });
  }

  /**
   * QA r118 (Y-1): the session is read again, so a role accepted in the profession the session
   * already acts in shows its hospital in the profile menu at once. The person stays where they
   * are working: the hospital on screen is kept as their choice, and the page is not replaced by
   * the choice of hospital while they are in the middle of something.
   */
  private offerTheNewHospital(): void {
    const here = this.roleContext.activeHospitalId;
    this.sessionScope.hydrate().subscribe(() => {
      if (here && this.roleContext.hospitalChoicePending()) {
        this.roleContext.chooseHospital(here);
      }
    });
  }
}
