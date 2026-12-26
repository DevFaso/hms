import {
  SENSITIVITY_CATEGORIES as SHARED_SENSITIVITY_CATEGORIES,
  SensitivityCategory as SharedSensitivityCategory,
} from '../shared/sensitivity/sensitivity-category';
import { Component, inject, OnInit, signal, ChangeDetectionStrategy } from '@angular/core';

import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { NavAccessService } from '../core/nav-access.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { refusalReason } from '../shared/refusal-reason';
import { isRecordAbsent } from '../shared/load-failure';

/** The backend's DepartmentResponseDTO (guarded by scripts/check-department-dto.test.mjs). */
interface DepartmentDetail {
  id: string;
  name: string;
  departmentCode: string;
  description?: string;
  headOfDepartmentName?: string;
  active: boolean;
  hospitalId?: string;
  hospitalName?: string;
  createdAt?: string;
  updatedAt?: string;
}

/** One row of DepartmentWithStaffDTO.staffMembers (the backend's StaffMinimalDTO). */
interface DepartmentStaff {
  id: string;
  fullName: string | null;
  /** JobTitle enum token, rendered through `| enumLabel: 'jobTitle'`. */
  jobTitle: string | null;
}

/** E9 #63 — the department's default sensitive category (the backend's SensitivityTagResponseDTO). */
interface DepartmentSensitivity {
  id: string;
  departmentDefault: SensitivityCategory | null;
}

// Policy 2026-11-20: one list of categories for the whole portal (shared/sensitivity).
export type SensitivityCategory = SharedSensitivityCategory;
export const SENSITIVITY_CATEGORIES: readonly SensitivityCategory[] = SHARED_SENSITIVITY_CATEGORIES;

/**
 * The backend's DepartmentStatsDTO. QA D6306 (r94): the page read `activeStaff` and `totalPatients`,
 * which the server never sends, so their tiles were blank; the server counts the staff, its doctors
 * and its nurses (patients and appointments are not counted per department, so no tile claims them).
 */
interface DepartmentStats {
  totalStaff: number;
  totalDoctors: number;
  totalNurses: number;
}

@Component({
  selector: 'app-department-detail',
  standalone: true,
  imports: [RouterLink, TranslateModule, EnumLabelPipe],
  templateUrl: './department-detail.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './department-detail.scss',
})
export class DepartmentDetailComponent implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly http = inject(HttpClient);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly roleContext = inject(RoleContextService);
  private readonly navAccess = inject(NavAccessService);

  /** QA D6301 (r94): a staff member's row opens their record where the role may open /staff. */
  canOpenStaff(): boolean {
    return this.navAccess.canOpen('/staff');
  }

  /**
   * E9 #63 — a hospital admin classifies the department once; every untagged
   * row recorded in it inherits the category and stays behind
   * break-the-glass when another hospital reads the chart (decision D3).
   */
  readonly canClassify = this.roleContext.hasAnyActiveRole([
    'ROLE_HOSPITAL_ADMIN',
    'ROLE_SUPER_ADMIN',
  ]);
  readonly sensitivityCategories = SENSITIVITY_CATEGORIES;
  defaultSensitivity = signal<SensitivityCategory | null>(null);
  sensitivitySaving = signal(false);

  department = signal<DepartmentDetail | null>(null);
  staff = signal<DepartmentStaff[]>([]);
  stats = signal<DepartmentStats | null>(null);
  loading = signal(true);
  activeTab = signal<'overview' | 'staff' | 'stats'>('overview');

  ngOnInit(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (!id) {
      this.router.navigate(['/departments']);
      return;
    }
    this.loadDepartment(id);
  }

  /** QA r121 S-1: the department could not be read; it is not said to be missing. */
  readonly loadFailed = signal(false);

  retryLoad(): void {
    const id = this.route.snapshot.paramMap.get('id');
    if (id) this.loadDepartment(id);
  }

  private loadDepartment(id: string): void {
    this.loading.set(true);
    this.loadFailed.set(false);

    this.http.get<DepartmentDetail>(`/departments/${id}`).subscribe({
      next: (dept) => {
        this.department.set(dept);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        this.loading.set(false);
        if (!isRecordAbsent(err)) {
          // QA r121 S-1: a dropped connection or a server error is not "not found": stay and offer to retry.
          this.loadFailed.set(true);
          return;
        }
        this.toast.error(this.translate.instant('DEPARTMENTS.TOAST.NOT_FOUND'));
        this.router.navigate(['/departments']);
      },
    });

    // DepartmentWithStaffDTO sends `staffMembers`; reading `staff` left the
    // tab permanently empty.
    this.http
      .get<{ staffMembers?: DepartmentStaff[] | null }>(`/departments/${id}/with-staff`)
      .subscribe({
        next: (res) => this.staff.set(res?.staffMembers ?? []),
      });

    this.http.get<DepartmentStats>(`/departments/${id}/stats`).subscribe({
      next: (s) => this.stats.set(s),
      error: () => {
        /* stats optional — dept may not have computed stats yet */
      },
    });

    if (this.canClassify) {
      this.http.get<DepartmentSensitivity>(`/departments/${id}/default-sensitivity`).subscribe({
        next: (s) => this.defaultSensitivity.set(s?.departmentDefault ?? null),
        error: () =>
          this.toast.error(this.translate.instant('DEPARTMENTS.TOAST.SENSITIVITY_LOAD_FAILED')),
      });
    }
  }

  /** An empty selection clears the default: the department's rows become untagged again. */
  setDefaultSensitivity(value: string): void {
    const dept = this.department();
    if (!dept || !this.canClassify) return;
    const category = (value || null) as SensitivityCategory | null;
    const previous = this.defaultSensitivity();
    this.sensitivitySaving.set(true);
    this.defaultSensitivity.set(category);
    this.http
      .put<DepartmentSensitivity>(`/departments/${dept.id}/default-sensitivity`, { category })
      .subscribe({
        next: (s) => {
          this.defaultSensitivity.set(s?.departmentDefault ?? null);
          this.sensitivitySaving.set(false);
          this.toast.success(this.translate.instant('DEPARTMENTS.TOAST.SENSITIVITY_SAVED'));
        },
        error: (err: unknown) => {
          this.defaultSensitivity.set(previous);
          this.sensitivitySaving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('DEPARTMENTS.TOAST.SENSITIVITY_FAILED'),
          );
        },
      });
  }

  setTab(tab: 'overview' | 'staff' | 'stats'): void {
    this.activeTab.set(tab);
  }
}
