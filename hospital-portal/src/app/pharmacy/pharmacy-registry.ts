import { refusalReason } from '../shared/refusal-reason';
import {
  Component,
  ElementRef,
  inject,
  OnInit,
  signal,
  ChangeDetectionStrategy,
} from '@angular/core';

import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ModalDialogDirective } from '../shared/a11y/modal-dialog.directive';
import { ToastService } from '../core/toast.service';
import { HospitalService, HospitalResponse } from '../services/hospital.service';
import { RoleContextService } from '../core/role-context.service';
import { PharmacyService, PharmacyRequest, PharmacyResponse } from '../services/pharmacy.service';
import { EnumLabelPipe } from '../shared/pipes/enum-label.pipe';
import { SubmitGuardDirective } from '../shared/forms/submit-guard.directive';
import { blankFields, refuseFields } from '../shared/forms/invalid-fields';
import { PhoneFieldDirective } from '../shared/forms/phone-field.directive';
import { missingRequiredMessage } from '../shared/required-fields';
import { ListLoadFailedComponent } from '../shared/list-load-failed/list-load-failed.component';

/** The required fields of the pharmacy form (QA D1306). */
const REG_IDS = ['pHospital', 'pName'];

@Component({
  selector: 'app-pharmacy-registry',
  standalone: true,
  imports: [
    ListLoadFailedComponent,
    PhoneFieldDirective,
    SubmitGuardDirective,
    FormsModule,
    TranslateModule,
    EnumLabelPipe,
    ModalDialogDirective,
  ],
  templateUrl: './pharmacy-registry.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrl: './pharmacy-registry.scss',
})
export class PharmacyRegistryComponent implements OnInit {
  private readonly svc = inject(PharmacyService);
  private readonly hospitalService = inject(HospitalService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  pharmacies = signal<PharmacyResponse[]>([]);
  loading = signal(true);
  /** QA r117: the last read failed; said as such with a retry, never as an empty list. */
  readonly loadFailed = signal(false);
  /** Only the latest read's answer is applied; an older one landing late changes nothing. */
  private pharmaciesRequest = 0;
  /** The search term and page the pharmacies on screen answer; a failed read of another drops them. */
  private pharmaciesView: string | null = null;
  searchTerm = '';

  hospitals = signal<HospitalResponse[]>([]);
  hospitalLocked = !this.roleContext.isSuperAdmin();

  // Pagination
  currentPage = 0;
  pageSize = 20;
  totalElements = 0;
  totalPages = 0;

  // Modal
  showModal = signal(false);
  editing = signal<PharmacyResponse | null>(null);
  saving = signal(false);
  form: PharmacyRequest = this.emptyForm();

  // Delete
  showDeleteConfirm = signal(false);
  deletingItem = signal<PharmacyResponse | null>(null);
  deleting = signal(false);

  ngOnInit(): void {
    this.loadPharmacies();
    this.loadHospitals();
  }

  private loadHospitals(): void {
    if (this.roleContext.isSuperAdmin()) {
      this.hospitalService.list().subscribe({
        next: (data) => this.hospitals.set(data),
      });
    } else {
      this.hospitalService.getMyHospitalAsResponse().subscribe({
        next: (h) => {
          this.hospitals.set([h]);
          this.form.hospitalId = h.id;
        },
      });
    }
  }

  get lockedHospitalName(): string {
    const h = this.hospitals();
    return h.length === 1 ? h[0].name : this.translate.instant('COMMON.NO_HOSPITAL_ASSIGNED');
  }

  hospitalName(hospitalId: string): string | undefined {
    return this.hospitals().find((hospital) => hospital.id === hospitalId)?.name;
  }

  loadPharmacies(): void {
    const request = ++this.pharmaciesRequest;
    const view = `${this.searchTerm.trim()}|${this.currentPage}`;
    this.loading.set(true);
    const obs = this.searchTerm.trim()
      ? this.svc.searchPharmacies(this.searchTerm.trim(), this.currentPage, this.pageSize)
      : this.svc.listPharmacies(this.currentPage, this.pageSize);

    obs.subscribe({
      next: (page) => {
        if (request !== this.pharmaciesRequest) return;
        const list = page?.content ?? [];
        this.pharmacies.set(list);
        this.pharmaciesView = view;
        this.totalElements = page?.totalElements ?? 0;
        this.totalPages = page?.totalPages ?? 0;
        this.loadFailed.set(false);
        this.loading.set(false);
      },
      error: () => {
        if (request !== this.pharmaciesRequest) return;
        // QA r117: the pharmacies of the same search and page stay, marked as possibly out of
        // date; those of another search or page would sit under the wrong page number, and go.
        if (view !== this.pharmaciesView) this.pharmacies.set([]);
        this.loadFailed.set(true);
        this.toast.error(this.translate.instant('PHARMACY.TOAST.LOAD_FAILED'));
        this.loading.set(false);
      },
    });
  }

  onSearch(): void {
    this.currentPage = 0;
    this.loadPharmacies();
  }

  prevPage(): void {
    if (this.currentPage > 0) {
      this.currentPage--;
      this.loadPharmacies();
    }
  }

  nextPage(): void {
    if (this.currentPage < this.totalPages - 1) {
      this.currentPage++;
      this.loadPharmacies();
    }
  }

  openCreate(): void {
    this.form = this.emptyForm();
    const h = this.hospitals();
    if (this.hospitalLocked && h.length === 1) {
      this.form.hospitalId = h[0].id;
    }
    this.editing.set(null);
    this.showModal.set(true);
  }

  openEdit(item: PharmacyResponse): void {
    this.editing.set(item);
    this.form = {
      hospitalId: item.hospitalId,
      name: item.name,
      pharmacyType: item.pharmacyType ?? '',
      licenseNumber: item.licenseNumber ?? '',
      facilityCode: item.facilityCode ?? '',
      phoneNumber: item.phoneNumber ?? '',
      email: item.email ?? '',
      addressLine1: item.addressLine1 ?? '',
      addressLine2: item.addressLine2 ?? '',
      city: item.city ?? '',
      region: item.region ?? '',
      postalCode: item.postalCode ?? '',
      country: item.country ?? '',
      fulfillmentMode: item.fulfillmentMode ?? '',
      active: item.active,
    };
    this.showModal.set(true);
  }

  closeModal(): void {
    this.showModal.set(false);
    this.editing.set(null);
  }

  submitForm(): void {
    const root = this.host.nativeElement;
    const blank = blankFields({ pHospital: this.form.hospitalId, pName: this.form.name }, REG_IDS);
    if (blank.length > 0) {
      // QA D1306 (round 28): every blank field is marked, not only a toast.
      // QA D1358: name the blank fields, not a fixed list.
      const message =
        missingRequiredMessage(this.translate, [
          { labelKey: 'ENCOUNTERS.HOSPITAL', value: this.form.hospitalId },
          { labelKey: 'PHARMACY.PHARMACY_NAME', value: this.form.name },
        ]) ?? this.translate.instant('COMMON.SUBMIT_BLOCKED_REQUIRED');
      refuseFields(root, blank, REG_IDS, this.translate.instant('COMMON.FIELD_REQUIRED'));
      this.toast.error(message);
      return;
    }
    refuseFields(root, [], REG_IDS, '');
    this.saving.set(true);
    const existing = this.editing();
    // QA D336: an unselected type or mode went out as "" and the server
    // could not read it as a value, so the save failed with a bare field name.
    const payload = this.toRequest();
    const req$ = existing
      ? this.svc.updatePharmacy(existing.id, payload)
      : this.svc.createPharmacy(payload);

    req$.subscribe({
      next: () => {
        this.toast.success(
          this.translate.instant(existing ? 'PHARMACY.TOAST.UPDATED' : 'PHARMACY.TOAST.CREATED'),
        );
        this.closeModal();
        this.saving.set(false);
        this.loadPharmacies();
      },
      error: (err) => {
        const msg =
          refusalReason(err) ??
          this.translate.instant(
            existing ? 'PHARMACY.TOAST.UPDATE_FAILED' : 'PHARMACY.TOAST.CREATE_FAILED',
          );
        this.toast.error(msg);
        this.saving.set(false);
      },
    });
  }

  confirmDelete(item: PharmacyResponse): void {
    this.deletingItem.set(item);
    this.showDeleteConfirm.set(true);
  }

  cancelDelete(): void {
    this.showDeleteConfirm.set(false);
    this.deletingItem.set(null);
  }

  executeDelete(): void {
    const item = this.deletingItem();
    if (!item) return;
    this.deleting.set(true);
    this.svc.deletePharmacy(item.id).subscribe({
      next: () => {
        this.toast.success(this.translate.instant('PHARMACY.TOAST.DELETED'));
        this.cancelDelete();
        this.deleting.set(false);
        this.loadPharmacies();
      },
      error: (err) => {
        this.toast.error(
          refusalReason(err) ?? this.translate.instant('PHARMACY.TOAST.DELETE_FAILED'),
        );
        this.deleting.set(false);
      },
    });
  }

  /** The form as the server reads it: an empty choice is no value, not "". */
  toRequest(): PharmacyRequest {
    return {
      ...this.form,
      pharmacyType: this.form.pharmacyType || undefined,
      fulfillmentMode: this.form.fulfillmentMode || undefined,
    } as PharmacyRequest;
  }

  /**
   * QA D336: only a hospital or super admin may create, edit or delete a
   * registry entry (the server refuses everyone else with 403); a pharmacist
   * reads it.
   */
  canManage(): boolean {
    return this.roleContext.hasAnyActiveRoleExactly(['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN']);
  }

  private emptyForm(): PharmacyRequest {
    return {
      hospitalId: '',
      name: '',
      pharmacyType: '',
      licenseNumber: '',
      facilityCode: '',
      phoneNumber: '',
      email: '',
      addressLine1: '',
      addressLine2: '',
      city: '',
      region: '',
      postalCode: '',
      country: 'Burkina Faso',
      fulfillmentMode: '',
      active: true,
    };
  }
}
