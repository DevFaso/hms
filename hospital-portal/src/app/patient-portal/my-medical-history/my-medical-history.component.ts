import { DateTimePipe } from '../../shared/pipes/date-time.pipe';
import { Component, OnInit, inject, signal, ChangeDetectionStrategy } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslateModule } from '@ngx-translate/core';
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
  imports: [ServerTimePipe, CommonModule, DateTimePipe, TranslateModule],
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

  getTobaccoStatus(): string {
    const sh = this.socialHistory();
    if (!sh) return '';
    if (sh.tobaccoQuitDate) return 'Former';
    if (sh.tobaccoUse) return 'Current';
    return 'Never';
  }

  getAlcoholStatus(): string {
    const sh = this.socialHistory();
    if (!sh) return '';
    if (sh.alcoholUse) return sh.alcoholFrequency || 'Yes';
    return '';
  }
}
