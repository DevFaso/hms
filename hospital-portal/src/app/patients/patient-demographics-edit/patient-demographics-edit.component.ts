import { RoleContextService } from '../../core/role-context.service';
import { focusFirstInvalid, refuseFields } from '../../shared/forms/invalid-fields';
import { refusedFieldReasons } from '../../shared/refusal-reason';
import {
  earliestBirthDate,
  identityRefusals,
  latestBirthDate,
} from '../../shared/patient-identity';
import {
  ChangeDetectionStrategy,
  Component,
  EventEmitter,
  Input,
  OnInit,
  Output,
  inject,
  signal,
  ElementRef,
  viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import {
  PatientDemographicsPatch,
  PatientResponse,
  PatientService,
} from '../../services/patient.service';
import { ToastService } from '../../core/toast.service';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import {
  PhoneFieldDirective,
  invalidPhoneInputs,
  refuseInvalidPhones,
} from '../../shared/forms/phone-field.directive';
import { joinReasons, missingRequiredMessage } from '../../shared/required-fields';
import { NationalUniqueIdEditorComponent } from '../national-unique-id-editor.component';
import { NationalUniqueIdChange } from '../national-unique-id';
import { NationalHealthCodeEditorComponent } from '../national-health-code-editor.component';
import { NationalHealthCodeChange } from '../national-health-code';

import { DateFieldDirective } from '../../shared/forms/date-field.directive';
import { LocalDayService } from '../../shared/local-day.service';
import { contactsWithheld } from '../contacts-withheld';
/**
 * QA D926: the front desk corrects a registered patient's identity, contact
 * details and guardian (emergency contact). Only the fields that changed are
 * sent (PATCH /patients/{id}); the server refuses a blank name, sex or phone,
 * and a number or e-mail another record holds.
 */
/** QA D1072: each required field's element id in the dialog. */
const DEMOGRAPHICS_FIELD_IDS: Readonly<Record<string, string>> = {
  firstName: 'demoFirstName',
  lastName: 'demoLastName',
  dateOfBirth: 'demoDob',
  gender: 'demoGender',
  phoneNumberPrimary: 'demoPhone',
};

/** The fields the identity rules can refuse; a corrected one loses its mark (QA D1422). */
const IDENTITY_FIELD_IDS: readonly string[] = [
  'demoDob',
  'demoFirstName',
  'demoMiddleName',
  'demoLastName',
];

/** The label each required field is shown under, to name it when it is blank (QA D1358). */
const DEMOGRAPHICS_LABEL_KEYS: Readonly<Record<string, string>> = {
  firstName: 'PATIENTS.FIRST_NAME',
  lastName: 'PATIENTS.LAST_NAME',
  dateOfBirth: 'PATIENTS.DOB',
  gender: 'PATIENTS.GENDER',
  phoneNumberPrimary: 'PATIENTS.PHONE',
};

@Component({
  selector: 'app-patient-demographics-edit',
  standalone: true,
  imports: [
    DateFieldDirective,
    PhoneFieldDirective,
    FormsModule,
    TranslatePipe,
    DialogFocusDirective,
    NationalUniqueIdEditorComponent,
    NationalHealthCodeEditorComponent,
  ],
  templateUrl: './patient-demographics-edit.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: [
    '../../reception/walkin-dialog/walkin-dialog.component.scss',
    './patient-demographics-edit.component.scss',
  ],
})
export class PatientDemographicsEditComponent implements OnInit {
  @Input({ required: true }) patient!: PatientResponse;
  @Output() dismissed = new EventEmitter<void>();
  @Output() saved = new EventEmitter<PatientResponse>();

  private readonly patientService = inject(PatientService);
  private readonly roleContext = inject(RoleContextService);

  /**
   * QA D2120 review: the blood group, allergies and history summary are clinical fields, which
   * the server keeps unless a doctor, nurse or midwife writes them (PatientServiceImpl
   * writesClinicalFields); they are offered to those roles only, not to the desk, an admin or a
   * super-admin alone.
   */
  writesClinicalFields(): boolean {
    return this.roleContext.hasAnyActiveRole(['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE']);
  }

  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly saving = signal(false);
  nationalUniqueIdChange: NationalUniqueIdChange = {};
  nationalUniqueIdReady = true;
  private readonly iuEditor = viewChild(NationalUniqueIdEditorComponent);
  nationalUniqueIdError: string | null = null;
  nationalHealthCodeChange: NationalHealthCodeChange = {};
  nationalHealthCodeReady = true;
  private readonly healthCodeEditor = viewChild(NationalHealthCodeEditorComponent);
  nationalHealthCodeError: string | null = null;
  onNationalHealthCodeUpdated(change: NationalHealthCodeChange): void {
    this.nationalHealthCodeChange = change;
    this.nationalHealthCodeError = null;
  }
  onNationalUniqueIdUpdated(change: NationalUniqueIdChange): void {
    this.nationalUniqueIdChange = change;
    this.nationalUniqueIdError = null;
  }
  get identityScope(): string | null {
    return this.roleContext.activeHospitalId;
  }
  readonly error = signal<string | null>(null);
  /** QA R109-02: « Enregistrer » with nothing changed says so, and the dialog stays open. */
  readonly notice = signal<string | null>(null);

  /** The editable copy; compared with {@link patient} on save. */
  form: Required<PatientDemographicsPatch> = {
    firstName: '',
    middleName: '',
    lastName: '',
    dateOfBirth: '',
    gender: '',
    phoneNumberPrimary: '',
    phoneNumberSecondary: '',
    email: '',
    addressLine1: '',
    addressLine2: '',
    city: '',
    state: '',
    country: '',
    postalCode: '',
    ethnicity: '',
    bloodType: '',
    emergencyContactName: '',
    emergencyContactPhone: '',
    emergencyContactRelationship: '',
    medicalHistorySummary: '',
  };

  readonly genders = ['MALE', 'FEMALE', 'OTHER'];
  /** QA D1036: the groups the server accepts. */
  readonly bloodTypes = ['A+', 'A-', 'B+', 'B-', 'AB+', 'AB-', 'O+', 'O-'];
  /** The latest birth date the server accepts (it must be in the past). */
  private readonly clock = inject(LocalDayService);
  get today(): string {
    return latestBirthDate(this.clock.todayDate());
  }
  /** QA D1414: a record stored before the rule keeps its date, so the picker's lower limit is advisory. */
  get earliest(): string {
    return earliestBirthDate(this.clock.todayDate());
  }

  /**
   * A record held by another organisation reaches this facility with its
   * contact details masked (•), and the server keeps the stored ones on a
   * save. The fields are shown read-only, so a masked value is never typed
   * over or sent back.
   */
  get contactsHeldElsewhere(): boolean {
    const p = this.patient as unknown as Record<string, unknown>;
    return ['phoneNumberPrimary', 'phoneNumberSecondary', 'email'].some(
      (k) => typeof p[k] === 'string' && (p[k] as string).includes('\u2022'),
    );
  }

  /**
   * The record reaches this facility from another organisation: its identity, contact details and standing are
   * changed by its home facility only (the server refuses such a change). Only the shared clinical fields stay open.
   */
  get identityLocked(): boolean {
    return this.patient.demographicsEditable === false;
  }

  /** QA R109-03: the emergency contact is held by the patient's home facility and was not sent here. */
  get emergencyContactWithheld(): boolean {
    return contactsWithheld(this.patient);
  }

  /** The contact fields: locked with the identity, or when they arrive masked. */
  get contactsLocked(): boolean {
    return this.identityLocked || this.contactsHeldElsewhere;
  }

  ngOnInit(): void {
    for (const key of Object.keys(this.form) as (keyof PatientDemographicsPatch)[]) {
      this.form[key] = this.original(key);
    }
  }

  private original(key: keyof PatientDemographicsPatch): string {
    const p = this.patient as unknown as Record<string, unknown>;
    // QA D1036: the record calls the postal code `zipCode`.
    const raw = key === 'postalCode' ? p['zipCode'] : p[key];
    // Older records keep the street in `address` only.
    if (key === 'addressLine1' && (raw === undefined || raw === null || raw === '')) {
      return typeof p['address'] === 'string' ? this.streetOf(p['address'] as string) : '';
    }
    return typeof raw === 'string' ? raw : '';
  }

  /**
   * The street of a legacy composed address ("Secteur 15, Ouagadougou,
   * Burkina Faso"): the trailing parts that repeat the record's own city,
   * region, postal code or country are dropped, or an address edit would send
   * them back as the street and the server would append them a second time
   * (review round 8).
   */
  private streetOf(address: string): string {
    const known = [
      this.patient.city,
      this.patient.state,
      this.patient.zipCode,
      this.patient.country,
    ]
      .map((v) => (v ?? '').trim().toLowerCase())
      .filter((v) => v !== '');
    const parts = address.split(',').map((s) => s.trim());
    while (parts.length > 1 && known.includes(parts[parts.length - 1].toLowerCase())) {
      parts.pop();
    }
    return parts.join(', ');
  }

  /** Only what changed travels; an untouched field is left as it is. */
  changes(): PatientDemographicsPatch {
    const out: PatientDemographicsPatch = {};
    for (const key of Object.keys(this.form) as (keyof PatientDemographicsPatch)[]) {
      const now = (this.form[key] ?? '').trim();
      if (now !== this.original(key).trim()) {
        out[key] = now;
      }
    }
    // The server rebuilds the mailing address from its components. A legacy
    // record kept the street in `address` only, so any address change also
    // sends the street shown in the form, or the rebuild would drop it.
    const addressKeys: (keyof PatientDemographicsPatch)[] = [
      'addressLine1',
      'addressLine2',
      'city',
      'state',
      'postalCode',
      'country',
    ];
    if (!this.patient.addressLine1 && addressKeys.some((k) => k in out)) {
      out.addressLine1 = (this.form.addressLine1 ?? '').trim();
    }
    return out;
  }

  /** QA D1422: the changed identity fields the rules refuse, each marked on itself. */
  private refuseIdentity(body: PatientDemographicsPatch): boolean {
    const refused = identityRefusals(
      {
        dateOfBirth: { id: DEMOGRAPHICS_FIELD_IDS['dateOfBirth'], value: body.dateOfBirth },
        names: [
          { id: DEMOGRAPHICS_FIELD_IDS['firstName'], value: body.firstName },
          { id: 'demoMiddleName', value: body.middleName },
          { id: DEMOGRAPHICS_FIELD_IDS['lastName'], value: body.lastName },
        ],
      },
      (key) => this.translate.instant(key),
    );
    refuseFields(this.host.nativeElement, refused, IDENTITY_FIELD_IDS);
    this.error.set(joinReasons([...new Set(refused.map((r) => r.message))]));
    return refused.length > 0;
  }

  submit(): void {
    // QA D2032: an unresolved identifier refused the save with no word.
    if (!this.nationalUniqueIdReady) {
      const refusal = this.iuEditor()?.refuseSubmit() ?? {
        key: 'NATIONAL_IU.WAIT_CHECK',
        fieldId: 'demoNationalUniqueId',
      };
      focusFirstInvalid(this.host.nativeElement, [refusal.fieldId]);
      this.error.set(this.translate.instant(refusal.key));
      return;
    }
    // The national health code the same way: another patient holds it and nothing was decided yet.
    if (!this.nationalHealthCodeReady) {
      const refusal = this.healthCodeEditor()?.refuseSubmit() ?? {
        key: 'NATIONAL_HEALTH_CODE.WAIT_CHECK',
        fieldId: 'demoNationalHealthCode',
      };
      focusFirstInvalid(this.host.nativeElement, [refusal.fieldId]);
      this.error.set(this.translate.instant(refusal.key));
      return;
    }
    // The date of birth is required too (NOT NULL on the record): a cleared
    // one would be sent as "" and kept by the server, while the dialog said
    // "saved" (review round 10).
    const required: (keyof PatientDemographicsPatch)[] = [
      'firstName',
      'lastName',
      'dateOfBirth',
      'gender',
      'phoneNumberPrimary',
    ];
    // A locked field is not this facility's to fill: it is sent back unchanged (or not at all).
    const missing = this.identityLocked ? [] : required.filter((k) => !(this.form[k] ?? '').trim());
    // QA D1072: every missing field is marked under itself and the first one focused.
    refuseFields(
      this.host.nativeElement,
      missing.map((k) => DEMOGRAPHICS_FIELD_IDS[k]),
      required.map((k) => DEMOGRAPHICS_FIELD_IDS[k]),
      this.translate.instant('COMMON.FIELD_REQUIRED'),
    );
    // QA D1289 (round 27): a phone number the server refuses is refused on its
    // field, in the same press as the missing fields.
    const badPhones = invalidPhoneInputs(this.host.nativeElement);
    if (missing.length > 0 || badPhones.length > 0) {
      refuseInvalidPhones(this.host.nativeElement, badPhones, missing.length === 0);
      this.error.set(
        joinReasons([
          // QA D1358: the blank fields by name, never a fixed sentence (it named
          // filled fields and left out the date of birth).
          missingRequiredMessage(
            this.translate,
            missing.map((k) => ({ labelKey: DEMOGRAPHICS_LABEL_KEYS[k], value: '' })),
          ),
          badPhones.length > 0 && this.translate.instant('USERS.PHONE_INVALID'),
        ]),
      );
      return;
    }
    const body = {
      ...this.changes(),
      ...this.nationalUniqueIdChange,
      ...this.nationalHealthCodeChange,
    };
    if (Object.keys(body).length === 0) {
      // QA R109-02: the dialog closed as if it had saved. Nothing was sent, and the reader is told
      // so; on another organisation's record, also why most fields cannot change here.
      this.error.set(null);
      this.notice.set(
        this.translate.instant(
          this.identityLocked
            ? 'PATIENTS.EDIT_NOTHING_CHANGED_HOME_ONLY'
            : 'PATIENTS.EDIT_NOTHING_CHANGED',
        ),
      );
      return;
    }
    this.notice.set(null);
    // QA D1403 + D1414: only a change is judged, as on the server: a record stored
    // before the rule stays editable on its other fields.
    if (this.refuseIdentity(body)) {
      return;
    }
    this.saving.set(true);
    this.patientService.patchDemographics(this.patient.id, body).subscribe({
      next: (updated) => {
        this.saving.set(false);
        this.toast.success(
          this.translate.instant(
            updated?.accountPhoneSynced === true
              ? 'PATIENTS.EDIT_SAVED_ACCOUNT_PHONE'
              : 'PATIENTS.EDIT_SAVED',
          ),
        );
        // D-SMS-1: the record took the number and the sign-in account did not. The desk is told,
        // because activation codes and reset links follow the account.
        if (updated?.accountPhoneSynced === false) {
          this.toast.warning(
            this.translate.instant(accountPhoneKeptKey(updated.accountPhoneSyncIssue)),
          );
        }
        this.saved.emit(updated);
      },
      error: (err) => {
        this.saving.set(false);
        this.nationalUniqueIdError = err?.error?.fieldErrors?.nationalUniqueId ?? null;
        this.nationalHealthCodeError = err?.error?.fieldErrors?.nationalHealthCode ?? null;
        // QA D1422: the server's own refusal of a field is marked on it too.
        const refused = refusedFieldReasons(err, {
          ...DEMOGRAPHICS_FIELD_IDS,
          middleName: 'demoMiddleName',
        }).map(([id, message]) => ({ id, message }));
        if (refused.length > 0) {
          refuseFields(this.host.nativeElement, refused, IDENTITY_FIELD_IDS);
        }
        this.error.set(err?.error?.message ?? this.translate.instant('PATIENTS.EDIT_FAILED'));
      },
    });
  }
}

/** D-SMS-1: why the sign-in account kept its number, in the desk's words. */
function accountPhoneKeptKey(issue: PatientResponse['accountPhoneSyncIssue']): string {
  if (issue === 'PHONE_ON_ANOTHER_ACCOUNT') {
    return 'PATIENTS.ACCOUNT_PHONE_KEPT_TAKEN';
  }
  if (issue === 'ACCOUNT_HAS_ITS_OWN_NUMBER') {
    return 'PATIENTS.ACCOUNT_PHONE_KEPT_OWN';
  }
  if (issue === 'ACCOUNT_ACTIVE_VERIFY_REQUIRED') {
    return 'PATIENTS.ACCOUNT_PHONE_KEPT_ACTIVE';
  }
  return issue === 'STAFF_ACCOUNT'
    ? 'PATIENTS.ACCOUNT_PHONE_KEPT_STAFF'
    : 'PATIENTS.ACCOUNT_PHONE_KEPT';
}
