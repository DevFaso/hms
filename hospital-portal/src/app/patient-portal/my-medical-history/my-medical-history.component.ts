import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { Component, OnInit, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { forkJoin } from 'rxjs';
import {
  PatientPortalService,
  PatientDiagnosisSummary,
  SurgicalHistorySummary,
  FamilyHistorySummary,
  SocialHistorySummary,
} from '../../services/patient-portal.service';
import { ServerTimePipe } from '../../shared/pipes/server-time.pipe';

@Component({
  selector: 'app-my-medical-history',
  standalone: true,
  imports: [ServerTimePipe, CommonModule, DateTimePipe, TranslatePipe],
  templateUrl: './my-medical-history.component.html',
  changeDetection: ChangeDetectionStrategy.Eager,
  styleUrls: ['./my-medical-history.component.scss', '../patient-portal-pages.scss'],
})
export class MyMedicalHistoryComponent implements OnInit {
  private readonly portal = inject(PatientPortalService);

  medicalHistory = signal<PatientDiagnosisSummary[]>([]);
  surgicalHistory = signal<SurgicalHistorySummary[]>([]);
  familyHistory = signal<FamilyHistorySummary[]>([]);
  socialHistory = signal<SocialHistorySummary | null>(null);
  loading = signal(true);

  ngOnInit(): void {
    forkJoin({
      medical: this.portal.getMyMedicalHistory(),
      surgical: this.portal.getMySurgicalHistory(),
      family: this.portal.getMyFamilyHistory(),
      social: this.portal.getMySocialHistory(),
    }).subscribe({
      next: (data) => {
        this.medicalHistory.set(data.medical);
        this.surgicalHistory.set(data.surgical);
        this.familyHistory.set(data.family);
        this.socialHistory.set(data.social);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  private readonly translations = inject(TranslateService);
  private readonly known = new Set([
    'VALUE_FATHER',
    'VALUE_MOTHER',
    'VALUE_BROTHER',
    'VALUE_SISTER',
    'VALUE_SON',
    'VALUE_DAUGHTER',
    'VALUE_CHILD',
    'VALUE_PARENT',
    'VALUE_SIBLING',
    'VALUE_GRANDFATHER',
    'VALUE_GRANDMOTHER',
    'VALUE_GRANDPARENT',
    'VALUE_MATERNAL_GRANDFATHER',
    'VALUE_MATERNAL_GRANDMOTHER',
    'VALUE_PATERNAL_GRANDFATHER',
    'VALUE_PATERNAL_GRANDMOTHER',
    'VALUE_UNCLE',
    'VALUE_AUNT',
    'VALUE_COUSIN',
    'VALUE_SPOUSE',
    'VALUE_OTHER',
    'VALUE_UNKNOWN',
    'VALUE_FORMER',
    'VALUE_CURRENT',
    'VALUE_NEVER',
    'VALUE_YES',
    'VALUE_NO',
    'VALUE_SOCIAL',
    'VALUE_DAILY',
    'VALUE_WEEKLY',
    'VALUE_MONTHLY',
    'VALUE_OCCASIONALLY',
    'VALUE_OCCASIONAL',
    'VALUE_RARELY',
    'VALUE_REGULAR',
    'VALUE_FREQUENT',
    'VALUE_NONE',
    'VALUE_CIGARETTES',
    'VALUE_CIGARS',
    'VALUE_CHEWING_TOBACCO',
    'VALUE_VAPING',
  ]);

  historyValue(value: string | null | undefined): string {
    const key = 'VALUE_' + (value ?? '').trim().toUpperCase().replaceAll(/[ -]/g, '_');
    return this.known.has(key) ? this.translations.instant('MED_HISTORY.' + key) : (value ?? '');
  }

  getTobaccoStatus(): string {
    const sh = this.socialHistory();
    if (!sh) return '';
    if (sh.tobaccoQuitDate) return this.historyValue('Former');
    if (sh.tobaccoUse) return this.historyValue('Current');
    return this.historyValue(sh.tobaccoUse === false ? 'Never' : 'Unknown');
  }

  getAlcoholStatus(): string {
    const sh = this.socialHistory();
    if (!sh) return '';
    if (sh.alcoholUse) return this.historyValue(sh.alcoholFrequency || 'Yes');
    return this.historyValue(sh.alcoholUse === false ? 'No' : 'Unknown');
  }
}
