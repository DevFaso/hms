import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { DialogFocusDirective } from '../../shared/a11y/dialog-focus.directive';
import { refuseFields } from '../../shared/forms/invalid-fields';
import { PhoneFieldDirective, refuseInvalidPhones } from '../../shared/forms/phone-field.directive';
import { PluralPipe } from '../../shared/i18n/plural';
import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';
import { refusalReason } from '../../shared/refusal-reason';
import { missingRequiredMessage } from '../../shared/required-fields';
import { PendingNewbornRegistration, ReceptionService } from '../reception.service';

/** Every field the form may refuse, so a corrected one loses its mark. */
const CONTACT_FIELDS = ['nb-contact-name', 'nb-contact-phone', 'nb-contact-relationship'];

/**
 * The births of this hospital whose babies have no patient record yet. The desk completes each one here, with the
 * contact the family gives: nothing is filled in from the mother's record.
 */
@Component({
  selector: 'app-newborns-panel',
  standalone: true,
  imports: [
    FormsModule,
    TranslateModule,
    DialogFocusDirective,
    PhoneFieldDirective,
    DateTimePipe,
    ServerTimePipe,
    PluralPipe,
  ],
  templateUrl: './newborns-panel.component.html',
  styleUrl: '../recalls-panel/recalls-panel.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class NewbornsPanelComponent {
  readonly births = input.required<PendingNewbornRegistration[]>();
  readonly patientClicked = output<string>();
  /** The babies of a birth were registered: the desk reads its lists again. */
  readonly registered = output<void>();

  private readonly receptionService = inject(ReceptionService);
  private readonly capabilities = inject(ActingCapabilitiesService);
  private readonly roleContext = inject(RoleContextService);
  private readonly toast = inject(ToastService);
  private readonly translate = inject(TranslateService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** The roles `POST /reception/newborn-registrations/{id}` admits, held at this hospital. */
  readonly canRegister = computed(
    () =>
      this.capabilities.canWrite('patientRecordWrite') &&
      this.roleContext.hasAnyActiveRoleExactly(['ROLE_RECEPTIONIST', 'ROLE_HOSPITAL_ADMIN']),
  );

  readonly birth = signal<PendingNewbornRegistration | null>(null);
  readonly contactName = signal('');
  readonly contactPhone = signal('');
  readonly contactRelationship = signal('');
  readonly saving = signal(false);

  open(birth: PendingNewbornRegistration): void {
    if (!this.canRegister()) return;
    this.contactName.set('');
    this.contactPhone.set('');
    this.contactRelationship.set('');
    this.birth.set(birth);
  }

  close(): void {
    if (!this.saving()) this.birth.set(null);
  }

  submit(): void {
    const birth = this.birth();
    if (!birth || this.saving() || !this.canRegister()) return;
    const contactName = this.contactName().trim();
    const contactPhone = this.contactPhone().trim();
    const contactRelationship = this.contactRelationship().trim();
    const missing = missingRequiredMessage(this.translate, [
      { labelKey: 'RECEPTION.NEWBORN_CONTACT_NAME', value: contactName },
      { labelKey: 'RECEPTION.NEWBORN_CONTACT_PHONE', value: contactPhone },
      { labelKey: 'RECEPTION.NEWBORN_CONTACT_RELATIONSHIP', value: contactRelationship },
    ]);
    if (missing) {
      refuseFields(
        this.host.nativeElement,
        [
          contactName ? null : 'nb-contact-name',
          contactPhone ? null : 'nb-contact-phone',
          contactRelationship ? null : 'nb-contact-relationship',
        ].filter((id): id is string => id !== null),
        CONTACT_FIELDS,
        this.translate.instant('COMMON.FIELD_REQUIRED'),
      );
      this.toast.error(missing);
      return;
    }
    // A number the server would refuse is shown on its field and not sent.
    if (refuseInvalidPhones(this.host.nativeElement)) return;
    this.saving.set(true);
    this.receptionService
      .registerNewborns(birth.deliveryRecordId, { contactName, contactPhone, contactRelationship })
      .subscribe({
        next: (babies) => {
          this.saving.set(false);
          this.birth.set(null);
          if (babies.length === 0) {
            // The birth changed while the form was open (no baby is recorded live-born any more): nothing was
            // registered, so say that, and read the list again.
            this.toast.info(this.translate.instant('RECEPTION.NEWBORNS_NONE_REGISTERED'));
            this.registered.emit();
            return;
          }
          this.toast.success(
            this.translate.instant('RECEPTION.NEWBORNS_REGISTERED', {
              babies: babies
                .map((baby) => (baby.mrn ? `${baby.displayName} (${baby.mrn})` : baby.displayName))
                .join(', '),
            }),
          );
          this.registered.emit();
        },
        error: (err) => {
          this.saving.set(false);
          this.toast.error(
            refusalReason(err) ?? this.translate.instant('RECEPTION.NEWBORN_REGISTER_FAILED'),
          );
        },
      });
  }
}
