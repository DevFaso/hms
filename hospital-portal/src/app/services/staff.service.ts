import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

import { allRows, PageSlice } from '../shared/all-pages';
import { ServerRowAction } from '../shared/server-actions';

/** QA r111 P3-05: one account the staff form may link to (no contact details). */
export interface StaffEligibleUser {
  id: string;
  name: string;
  /** Absent when the login is an e-mail address: the picker never shows one. */
  username: string | null;
}

/** QA r111 P3-01: a deactivation's effect on the staff member's future work. */
export interface StaffDeactivationImpact {
  futureAppointments: number;
  activeTemplates: number;
  openSlots: number;
  appointments: {
    id: string;
    date: string;
    startTime: string;
    status: string;
    departmentName?: string | null;
  }[];
  templates: {
    id: string;
    dayOfWeek: number;
    startTime: string;
    endTime: string;
    visitTypeName?: string | null;
    effectiveFrom?: string | null;
    effectiveTo?: string | null;
  }[];
  firstOpenSlot?: string | null;
  lastOpenSlot?: string | null;
  /** QA r112 R112-03: scheduled shifts still to come, cancelled by the deactivation. */
  futureShifts?: number;
  shifts?: {
    id: string;
    date: string;
    startTime: string;
    endTime: string;
    departmentName?: string | null;
  }[];
  appliedAt?: string | null;
}

export interface StaffResponse {
  id: string;
  userId: string;
  username: string;
  name: string;
  email: string;
  phoneNumber?: string;
  hospitalId: string;
  hospitalName?: string;
  hospitalEmail?: string;
  departmentId?: string;
  departmentName?: string;
  departmentEmail?: string;
  departmentPhoneNumber?: string;
  /** The staff member's role assignment at this hospital (QA D872). */
  assignmentId?: string;
  roleCode?: string;
  roleName?: string;
  jobTitle?: string;
  employmentType?: string;
  specialization?: string;
  licenseNumber?: string;
  /** Absent for a qualification that does not expire — a diploma. */
  licenseExpiryDate?: string;
  startDate?: string;
  endDate?: string;
  active: boolean;
  headOfDepartment?: boolean;
  /**
   * QA R107-07: the row actions the server takes from this caller (DEACTIVATE:
   * DELETE /staff/{id}; REACTIVATE: the reactivation link leads to a step the
   * caller may take). Set on the administrators' list only.
   */
  availableActions?: ServerRowAction[];
  /** QA r111 P3-04: ACTIVE, INACTIVE or PENDING_ACTIVATION (administrators' list). */
  status?: 'ACTIVE' | 'INACTIVE' | 'PENDING_ACTIVATION';
  createdAt: string;
  updatedAt?: string;
}

export interface StaffUpsertRequest {
  /** Review of #1734 (privacy): the account, named by its id; no login or address travels. */
  userId: string;
  /** Legacy: an account named by e-mail or username, for callers without the id. */
  userEmail?: string;
  hospitalName: string;
  departmentName?: string;
  specialization?: string;
  licenseNumber?: string;
  jobTitle?: string;
  employmentType?: string;
  startDate?: string;
  roleName?: string;
  /**
   * QA r117: an update that names another hospital moves the person out of the one they leave;
   * the server refuses it without this explicit confirmation.
   */
  confirmHospitalMove?: boolean;
}

export interface LabStaffRoleUpdateRequest {
  roleCode: string;
}

export interface PagedResponse<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

/**
 * Role codes whose holders may write a prescription and see patients as the
 * accountable provider. Mirrors hospital-core's RoleValidator.canCreatePrescription
 * (doctor, physician, surgeon, nurse, midwife) — the server refuses any other
 * prescriber, so a picker must not offer an admin or a receptionist.
 */
export const CLINICAL_PROVIDER_ROLE_CODES: readonly string[] = [
  'DOCTOR',
  'PHYSICIAN',
  'SURGEON',
  'NURSE',
  'MIDWIFE',
];

/**
 * Role codes the server accepts as admitting, attending or discharging
 * provider: physicians only (AdmissionServiceImpl.requirePhysician, QA D84 and
 * D176). A nurse or a midwife is refused, so a picker must not offer one.
 */
export const PHYSICIAN_ROLE_CODES: readonly string[] = ['DOCTOR', 'PHYSICIAN', 'SURGEON'];

/** True when the staff member's assignment role is a physician's. */
export function isPhysician(staff: Pick<StaffResponse, 'roleCode'>): boolean {
  const code = (staff.roleCode ?? '').toUpperCase().replace(/^ROLE_/, '');
  return PHYSICIAN_ROLE_CODES.includes(code);
}

/** True when the staff member's assignment role is a clinical provider role. */
export function isClinicalProvider(staff: Pick<StaffResponse, 'roleCode'>): boolean {
  const code = (staff.roleCode ?? '').toUpperCase().replace(/^ROLE_/, '');
  return CLINICAL_PROVIDER_ROLE_CODES.includes(code);
}

@Injectable({ providedIn: 'root' })
export class StaffService {
  private readonly http = inject(HttpClient);

  /**
   * QA r111 P3-01/P3-02: the staff a picker may assign work to: active ones only. The server
   * refuses a deactivated practitioner on every assigning write (ActivePractitionerGuard); a picker
   * built on {@link list} with no hospital would still offer them. Only the staff page itself
   * lists everyone.
   */
  assignable(hospitalId?: string): Observable<StaffResponse[]> {
    return this.list(hospitalId).pipe(map((rows) => rows.filter((s) => s.active !== false)));
  }

  list(hospitalId?: string): Observable<StaffResponse[]> {
    if (hospitalId) {
      // Use the hospital-scoped active endpoint which filters correctly.
      // QA D1347: every active staff member (all pages), not the first 200 —
      // the pickers built on this list could not offer the 201st.
      return allRows((page, size) =>
        this.http.get<PageSlice<StaffResponse>>(`/staff/hospital/${hospitalId}/active`, {
          // A total order, so no row repeats or falls between two pages.
          params: new HttpParams().set('page', page).set('size', size).set('sort', 'id'),
        }),
      );
    }
    return this.http.get<StaffResponse[]>('/staff');
  }

  getById(id: string): Observable<StaffResponse> {
    return this.http.get<StaffResponse>(`/staff/${id}/active`);
  }

  create(req: StaffUpsertRequest): Observable<StaffResponse> {
    return this.http.post<StaffResponse>('/staff', req);
  }

  update(id: string, req: Partial<StaffUpsertRequest>): Observable<StaffResponse> {
    return this.http.put<StaffResponse>(`/staff/${id}`, req);
  }

  deactivate(id: string): Observable<void> {
    return this.http.delete<void>(`/staff/${id}`);
  }

  /**
   * QA r111 P3-05 (privacy): the accounts a staff record at this hospital may be linked to: name and
   * username only, never a patient account, never another hospital's.
   */
  eligibleUsers(hospitalId: string): Observable<StaffEligibleUser[]> {
    return this.http.get<StaffEligibleUser[]>('/staff/eligible-users', { params: { hospitalId } });
  }

  /** QA r111 P3-01: what deactivating this staff member does to their future work. */
  deactivationImpact(id: string): Observable<StaffDeactivationImpact> {
    return this.http.get<StaffDeactivationImpact>(`/staff/${id}/deactivation-impact`);
  }

  // ── MVP 3: Lab Staff Management ─────────────────────────────

  getLabStaff(hospitalId: string, page = 0, size = 20): Observable<PagedResponse<StaffResponse>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<PagedResponse<StaffResponse>>(`/staff/hospital/${hospitalId}/lab`, {
      params,
    });
  }

  updateLabStaffRole(staffId: string, roleCode: string): Observable<StaffResponse> {
    const body: LabStaffRoleUpdateRequest = { roleCode };
    return this.http.put<StaffResponse>(`/staff/${staffId}/lab-role`, body);
  }
}
