import {
  Component,
  computed,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { ActivatedRoute, RouterLink } from '@angular/router';
import { StaffService, StaffResponse } from '../services/staff.service';
import { AuthService } from '../auth/auth.service';
import {
  CredentialRenewalComponent,
  CredentialRenewalTarget,
} from '../dashboard/credential-renewal/credential-renewal.component';
import {
  StaffSchedulingService,
  StaffShiftResponse,
  StaffLeaveResponse,
} from '../services/staff-scheduling.service';
import { ToastService } from '../core/toast.service';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { currentLocale, formatClockTime, frenchFirst } from '../shared/i18n/app-locale';
import { RoleLabelPipe } from '../shared/pipes/role-label.pipe';
import { serverDateOrInstant, localDateString } from '../shared/date-utils';
import { inHospitalZone } from '../shared/hospital-clock';
import { isRecordAbsent } from '../shared/load-failure';

type TabType = 'overview' | 'employment' | 'department' | 'schedule';

@Component({
  selector: 'app-staff-detail',
  standalone: true,
  imports: [RouterLink, TranslatePipe, EnumLabelPipe, CredentialRenewalComponent, RoleLabelPipe],
  templateUrl: './staff-detail.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './staff-detail.scss',
})
export class StaffDetailComponent implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly staffService = inject(StaffService);
  private readonly schedulingService = inject(StaffSchedulingService);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);
  private readonly translate = inject(TranslateService);

  staff = signal<StaffResponse | null>(null);
  loading = signal(true);
  activeTab = signal<TabType>('overview');

  // Schedule data
  shifts = signal<StaffShiftResponse[]>([]);
  leaves = signal<StaffLeaveResponse[]>([]);
  shiftsLoading = signal(false);
  leavesLoading = signal(false);

  // Week navigation for shifts
  weekOffset = signal(0);

  /* -- Credentialing (Tier 2 item 40) ---------------------------------
   *
   * This screen is the general entry point, and the reason it has to exist
   * is that the other one cannot reach the people who need it. The dashboard
   * opens the same dialog from a licence-expiry alert, and that list comes
   * from a query requiring `licenseExpiryDate IS NOT NULL` within a cutoff.
   * Clinicians here are credentialed on a diploma, which has no expiry, so
   * they are never in it -- and a diploma recorded through the dialog drops
   * the practitioner out of it for good. Without this button the no-expiry
   * workflow V145 opened up would have had nowhere to be used from.
   */

  /**
   * Matches the @PreAuthorize on CredentialingController, NOT this route's
   * guard, which also admits receptionists, lab managers and quality
   * managers. Showing them the button would only buy them a 403.
   */
  readonly canRecordCredentials = computed(() =>
    this.auth.hasAnyRole(['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN']),
  );

  /** Null keeps the renewal dialog closed. */
  readonly credentialTarget = signal<CredentialRenewalTarget | null>(null);

  openCredentialing(): void {
    const s = this.staff();
    if (!s) return;
    this.credentialTarget.set({
      staffId: s.id,
      staffName: s.name,
      licenseNumber: s.licenseNumber ?? null,
      licenseExpiryDate: s.licenseExpiryDate ?? null,
    });
  }

  closeCredentialing(): void {
    this.credentialTarget.set(null);
  }

  onCredentialRecorded(): void {
    // Refetch rather than patch: the expiry shown on this page is the field
    // the recording just overwrote, and a null is as much a result as a date.
    this.closeCredentialing();
    const s = this.staff();
    if (s) this.loadStaff(s.id);
  }

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (id) {
      this.loadStaff(id);
    }
  }

  /**
   * QA r121 S-1: the member could not be read. The page said "not found" for any failure; that is
   * now kept for the server's 404, and anything else offers to try again.
   */
  readonly loadFailed = signal(false);

  retryLoad(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (id) this.loadStaff(id);
  }

  loadStaff(id: string): void {
    this.loading.set(true);
    this.loadFailed.set(false);
    this.staffService.getById(id).subscribe({
      next: (data) => {
        this.staff.set(data);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.loading.set(false);
        if (!isRecordAbsent(err)) {
          this.staff.set(null);
          this.loadFailed.set(true);
          return;
        }
        this.toast.error(this.translate.instant('STAFF.LOAD_MEMBER_FAILED'));
      },
    });
  }

  setTab(tab: TabType): void {
    this.activeTab.set(tab);
    if (tab === 'schedule') {
      this.loadScheduleData();
    }
  }

  // ── Schedule data ──
  private loadScheduleData(): void {
    const s = this.staff();
    if (!s) return;

    this.loadShifts();
    this.loadLeaves(s.id);
  }

  private loadShifts(): void {
    const s = this.staff();
    if (!s) return;
    this.shiftsLoading.set(true);

    const { start, end } = this.getWeekRange();
    this.schedulingService.listShifts({ staffId: s.id, startDate: start, endDate: end }).subscribe({
      next: (data) => {
        this.shifts.set(data);
        this.shiftsLoading.set(false);
      },
      error: () => {
        this.shifts.set([]);
        this.shiftsLoading.set(false);
      },
    });
  }

  private loadLeaves(staffId: string): void {
    this.leavesLoading.set(true);
    this.schedulingService.listLeaves({ staffId }).subscribe({
      next: (data) => {
        this.leaves.set(data);
        this.leavesLoading.set(false);
      },
      error: () => {
        this.leaves.set([]);
        this.leavesLoading.set(false);
      },
    });
  }

  changeWeek(delta: number): void {
    this.weekOffset.set(this.weekOffset() + delta);
    this.loadShifts();
  }

  goToCurrentWeek(): void {
    this.weekOffset.set(0);
    this.loadShifts();
  }

  getWeekRange(): { start: string; end: string } {
    const now = new Date();
    const day = now.getDay();
    const monday = new Date(now);
    monday.setDate(now.getDate() - (day === 0 ? 6 : day - 1) + this.weekOffset() * 7);
    const sunday = new Date(monday);
    sunday.setDate(monday.getDate() + 6);
    return {
      start: this.toISODate(monday),
      end: this.toISODate(sunday),
    };
  }

  getWeekDays(): { label: string; date: string; isToday: boolean }[] {
    const { start } = this.getWeekRange();
    const monday = new Date(start + 'T00:00:00');
    const today = this.toISODate(new Date());
    // The locale already knows its weekday abbreviations; no keys to maintain.
    const locale = currentLocale();
    return Array.from({ length: 7 }, (_, i) => {
      const d = new Date(monday);
      d.setDate(monday.getDate() + i);
      const date = this.toISODate(d);
      return {
        label: d.toLocaleDateString(locale, { weekday: 'short' }),
        date,
        isToday: date === today,
      };
    });
  }

  getShiftsForDay(date: string): StaffShiftResponse[] {
    return this.shifts().filter(
      (s) =>
        s.shiftDate === date ||
        // Cross-midnight: also show on the end-date column.
        (s.crossMidnight && s.shiftEndDate === date),
    );
  }

  getWeekLabel(): string {
    const { start, end } = this.getWeekRange();
    const s = new Date(start + 'T00:00:00');
    const e = new Date(end + 'T00:00:00');
    const from = frenchFirst(
      s.toLocaleDateString(currentLocale(), { month: 'short', day: 'numeric' }),
    );
    const to = frenchFirst(
      e.toLocaleDateString(currentLocale(), { month: 'short', day: 'numeric', year: 'numeric' }),
    );
    return `${from} – ${to}`;
  }

  // ── Helpers ──
  getInitials(name: string): string {
    if (!name) return '??';
    const parts = name.trim().split(/\s+/);
    if (parts.length >= 2) return (parts[0][0] + parts[1][0]).toUpperCase();
    return name.substring(0, 2).toUpperCase();
  }

  formatDate(date?: string): string {
    if (!date) return '—';
    // #948 review: startDate/endDate are calendar dates, createdAt/updatedAt UTC times.
    // r100: a calendar date keeps its day; an instant (createdAt) is read in the hospital's zone.
    return frenchFirst(
      serverDateOrInstant(date).toLocaleDateString(currentLocale(), {
        year: 'numeric',
        month: 'long',
        day: 'numeric',
        ...(date.includes('T') ? inHospitalZone() : {}),
      }),
    );
  }

  formatShortDate(date: string): string {
    return frenchFirst(
      new Date(date + 'T00:00:00').toLocaleDateString(currentLocale(), {
        month: 'short',
        day: 'numeric',
      }),
    );
  }

  formatTime(time?: string): string {
    if (!time) return '—';
    return formatClockTime(time);
  }

  /**
   * Returns a formatted time-range string for a shift.
   * Cross-midnight end times get a "+1" suffix so the viewer knows the shift
   * ends on the following calendar day.
   * e.g.  "5:00 PM – 1:30 AM (+1)"
   */
  formatShiftRange(shift: StaffShiftResponse): string {
    const start = this.formatTime(shift.startTime);
    const end = this.formatTime(shift.endTime);
    return shift.crossMidnight ? `${start} – ${end} (+1)` : `${start} – ${end}`;
  }

  shiftTypeIcon(type: string): string {
    const map: Record<string, string> = {
      MORNING: 'wb_sunny',
      AFTERNOON: 'wb_twilight',
      EVENING: 'nights_stay',
      NIGHT: 'dark_mode',
      FLEX: 'schedule',
    };
    return map[type] ?? 'schedule';
  }

  leaveTypeIcon(type: string): string {
    const map: Record<string, string> = {
      VACATION: 'beach_access',
      SICK: 'healing',
      EMERGENCY: 'emergency',
      TRAINING: 'school',
      UNPAID: 'money_off',
      OTHER: 'more_horiz',
      // SCH1: an absence whose reason this reader may not know.
      ABSENCE: 'event_busy',
    };
    return map[type] ?? 'event_busy';
  }

  private toISODate(d: Date): string {
    return localDateString(d);
  }
}
