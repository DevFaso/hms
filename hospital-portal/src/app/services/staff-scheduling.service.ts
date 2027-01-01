import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

// ── Shift ──
export type StaffShiftType = 'MORNING' | 'AFTERNOON' | 'EVENING' | 'NIGHT' | 'ON_CALL' | 'FLEX';
export type StaffShiftStatus = 'SCHEDULED' | 'COMPLETED' | 'CANCELLED';

export interface StaffShiftRequest {
  staffId: string;
  hospitalId: string;
  departmentId?: string;
  shiftDate: string;
  startTime: string;
  endTime: string;
  shiftType: StaffShiftType;
  notes?: string;
}

export interface StaffShiftResponse {
  id: string;
  staffId: string;
  staffName: string;
  staffRole: string;
  hospitalId: string;
  hospitalName: string;
  departmentId?: string;
  departmentName?: string;
  shiftDate: string;
  startTime: string;
  endTime: string;
  /** True when the shift spans midnight (endTime < startTime). */
  crossMidnight: boolean;
  /** The calendar date the shift ends on — shiftDate for same-day, shiftDate+1 for cross-midnight. */
  shiftEndDate: string;
  shiftType: StaffShiftType;
  status: StaffShiftStatus;
  published: boolean;
  notes?: string;
  cancellationReason?: string;
  scheduledByUserId: string;
  scheduledByName: string;
  lastModifiedByUserId?: string;
  lastModifiedByName?: string;
  statusChangedAt?: string;
  createdAt: string;
  updatedAt?: string;
}

export interface StaffShiftStatusUpdate {
  status: StaffShiftStatus;
  cancellationReason?: string;
}

// ── Bulk Scheduling ──
export type DayOfWeek =
  'MONDAY' | 'TUESDAY' | 'WEDNESDAY' | 'THURSDAY' | 'FRIDAY' | 'SATURDAY' | 'SUNDAY';

export interface BulkShiftRequest {
  staffId: string;
  hospitalId: string;
  departmentId?: string;
  /** First date (inclusive), ISO-8601 (YYYY-MM-DD) */
  startDate: string;
  /** Last date (inclusive), ISO-8601 (YYYY-MM-DD) */
  endDate: string;
  /** Days of the week to create shifts on */
  daysOfWeek: DayOfWeek[];
  startTime: string;
  endTime: string;
  shiftType: StaffShiftType;
  notes?: string;
  /** When true, conflicting dates are silently skipped instead of aborting the batch */
  skipConflicts: boolean;
}

export interface BulkShiftSkip {
  date: string;
  reason: string;
}

export interface BulkShiftResult {
  scheduled: StaffShiftResponse[];
  skipped: BulkShiftSkip[];
  totalScheduled: number;
  totalSkipped: number;
}

// ── Leave ──
export type StaffLeaveType = 'VACATION' | 'SICK' | 'EMERGENCY' | 'TRAINING' | 'UNPAID' | 'OTHER';
export type StaffLeaveStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';

export interface StaffLeaveRequest {
  staffId: string;
  hospitalId: string;
  departmentId?: string;
  startDate: string;
  endDate: string;
  startTime?: string;
  endTime?: string;
  leaveType: StaffLeaveType;
  requiresCoverage: boolean;
  reason?: string;
}

/** Cancel a pending request, cancel an approved leave not started, or end one under way the day before. */
export type StaffLeaveCancellationKind = 'CANCEL_REQUEST' | 'CANCEL_APPROVED' | 'END_EARLY';

export interface StaffLeaveResponse {
  id: string;
  staffId: string;
  staffName: string;
  staffRole: string;
  hospitalId: string;
  hospitalName: string;
  departmentId?: string;
  departmentName?: string;
  /** SCH1: 'ABSENCE' for a reader who may not know why the colleague is away (no reason, no note). */
  leaveType: StaffLeaveType | 'ABSENCE';
  status: StaffLeaveStatus;
  startDate: string;
  endDate: string;
  startTime?: string;
  endTime?: string;
  requiresCoverage: boolean;
  reason?: string;
  managerNote?: string;
  requestedByUserId: string;
  requestedByName: string;
  reviewedByUserId?: string;
  reviewedByName?: string;
  reviewedAt?: string;
  createdAt: string;
  updatedAt?: string;
  /**
   * Whether the server accepts this reader's approval or refusal of this request now (absent from an
   * older server: nothing is offered).
   */
  canDecide?: boolean;
  /** Whether the server accepts this reader's cancellation of this request now. */
  canCancel?: boolean;
  /**
   * What a cancellation does today, on the server's date: the portal names the action from it and sends it
   * back, never working it out from the PC's clock (absent when the leave cannot be cancelled, and from an
   * older server: no cancellation is offered).
   */
  cancellationKind?: StaffLeaveCancellationKind | null;
}

export interface StaffLeaveDecision {
  status: StaffLeaveStatus;
  managerNote?: string;
}

// ── Availability ──
export interface StaffAvailabilityRequest {
  staffId: string;
  hospitalId: string;
  departmentId: string;
  date: string;
  availableFrom?: string;
  availableTo?: string;
  dayOff: boolean;
  note?: string;
}

export interface StaffAvailabilityResponse {
  id: string;
  staffId: string;
  staffName: string;
  staffLicenseNumber?: string;
  hospitalId: string;
  hospitalName: string;
  departmentId?: string;
  departmentName?: string;
  departmentTranslationName?: string;
  date: string;
  availableFrom?: string;
  availableTo?: string;
  dayOff: boolean;
  note?: string;
}

export interface SchedulingCapabilities {
  canManageSchedules: boolean;
  /** Whether the caller's own leave request is accepted where they act (absent from an older server). */
  canRequestLeave?: boolean;
}

@Injectable({ providedIn: 'root' })
export class StaffSchedulingService {
  private readonly http = inject(HttpClient);

  /**
   * QA D878: whether the caller's shift-planning writes for others succeed
   * (an administrator of the acting hospital or a department head). The
   * page offers bulk planning only then; the permission map alone let every
   * doctor see a button whose POST answered 403.
   */
  capabilities(): Observable<SchedulingCapabilities> {
    return this.http.get<SchedulingCapabilities>('/staff/scheduling/capabilities');
  }

  // ── Shifts ──
  listShifts(filters?: {
    hospitalId?: string;
    departmentId?: string;
    staffId?: string;
    startDate?: string;
    endDate?: string;
  }): Observable<StaffShiftResponse[]> {
    let params = new HttpParams();
    if (filters?.hospitalId) params = params.set('hospitalId', filters.hospitalId);
    if (filters?.departmentId) params = params.set('departmentId', filters.departmentId);
    if (filters?.staffId) params = params.set('staffId', filters.staffId);
    if (filters?.startDate) params = params.set('startDate', filters.startDate);
    if (filters?.endDate) params = params.set('endDate', filters.endDate);
    return this.http.get<StaffShiftResponse[]>('/staff/scheduling/shifts', { params });
  }

  createShift(req: StaffShiftRequest): Observable<StaffShiftResponse> {
    return this.http.post<StaffShiftResponse>('/staff/scheduling/shifts', req);
  }

  updateShift(shiftId: string, req: StaffShiftRequest): Observable<StaffShiftResponse> {
    return this.http.put<StaffShiftResponse>(`/staff/scheduling/shifts/${shiftId}`, req);
  }

  updateShiftStatus(shiftId: string, req: StaffShiftStatusUpdate): Observable<StaffShiftResponse> {
    return this.http.patch<StaffShiftResponse>(`/staff/scheduling/shifts/${shiftId}/status`, req);
  }

  bulkScheduleShifts(req: BulkShiftRequest): Observable<BulkShiftResult> {
    return this.http.post<BulkShiftResult>('/staff/scheduling/shifts/bulk', req);
  }

  // ── Leaves ──
  listLeaves(filters?: {
    hospitalId?: string;
    departmentId?: string;
    staffId?: string;
    startDate?: string;
    endDate?: string;
  }): Observable<StaffLeaveResponse[]> {
    let params = new HttpParams();
    if (filters?.hospitalId) params = params.set('hospitalId', filters.hospitalId);
    if (filters?.departmentId) params = params.set('departmentId', filters.departmentId);
    if (filters?.staffId) params = params.set('staffId', filters.staffId);
    if (filters?.startDate) params = params.set('startDate', filters.startDate);
    if (filters?.endDate) params = params.set('endDate', filters.endDate);
    return this.http.get<StaffLeaveResponse[]>('/staff/scheduling/leaves', { params });
  }

  requestLeave(req: StaffLeaveRequest): Observable<StaffLeaveResponse> {
    return this.http.post<StaffLeaveResponse>('/staff/scheduling/leaves', req);
  }

  decideLeave(leaveId: string, decision: StaffLeaveDecision): Observable<StaffLeaveResponse> {
    return this.http.patch<StaffLeaveResponse>(
      `/staff/scheduling/leaves/${leaveId}/decision`,
      decision,
    );
  }

  /**
   * `expectedStatus` is the state the request was shown in when its cancellation was confirmed, and
   * `expectedKind` the act that was confirmed (as the server named it): the server refuses when the request has
   * been decided since, or when cancelling it is no longer that act on the server's date.
   */
  cancelLeave(
    leaveId: string,
    expectedStatus: StaffLeaveStatus,
    expectedKind: StaffLeaveCancellationKind,
  ): Observable<StaffLeaveResponse> {
    const params = new HttpParams()
      .set('expectedStatus', expectedStatus)
      .set('expectedKind', expectedKind);
    return this.http.patch<StaffLeaveResponse>(
      `/staff/scheduling/leaves/${leaveId}/cancel`,
      {},
      { params },
    );
  }

  // ── Availability ──
  checkAvailability(staffId: string, datetime: string): Observable<boolean> {
    const params = new HttpParams().set('staffId', staffId).set('datetime', datetime);
    return this.http.get<boolean>('/availability/check', { params });
  }

  createAvailability(req: StaffAvailabilityRequest): Observable<StaffAvailabilityResponse> {
    return this.http.post<StaffAvailabilityResponse>('/availability', req);
  }
}
