import { Routes } from '@angular/router';
import { AuthGuard } from './auth/auth.guard';
import { AccountSetupGuard } from './auth/account-setup.guard';
import { LoginRedirectGuard } from './auth/login-redirect.guard';
import { RoleGuard } from './auth/role.guard';
import { empiEnabledGuard } from './reception/empi-status.service';
import { SuperAdminRedirectGuard } from './auth/super-admin-redirect.guard';
import { superAdminPathRewriteGuard } from './auth/super-admin-path-rewrite.guard';
import { FacilityTypeGuard, ProviderHomeRedirectGuard } from './auth/facility-type.guard';
import { AppointmentLinkGuard } from './patient-portal/my-appointments/appointment-link.guard';
import { unknownAddressGuard } from './errors/unknown-address.guard';
import { hospitalScopeFromUrlGuard } from './core/hospital-scope-gate.service';
import { featureFlagsUiGuard } from './core/feature-flags-ui';
import { platformRegistryUiGuard } from './core/platform-registry-ui';

export const routes: Routes = [
  { path: '', redirectTo: 'login', pathMatch: 'full' },

  // Public
  {
    path: 'login',
    canActivate: [LoginRedirectGuard],
    loadComponent: () => import('./login/login').then((m) => m.Login),
  },
  {
    path: 'mfa-challenge',
    loadComponent: () => import('./mfa/mfa-challenge').then((m) => m.MfaChallengeComponent),
  },
  {
    path: 'mfa-enroll',
    loadComponent: () => import('./mfa/mfa-enroll').then((m) => m.MfaEnrollComponent),
  },
  {
    path: 'reset-password',
    loadComponent: () =>
      import('./reset-password/reset-password').then((m) => m.ResetPasswordComponent),
  },
  {
    // Landing page of the e-mail activation link (see VerifyEmailComponent).
    path: 'verify',
    loadComponent: () => import('./verify-email/verify-email').then((m) => m.VerifyEmailComponent),
  },
  {
    path: 'privacy-policy',
    loadComponent: () =>
      import('./privacy-policy/privacy-policy').then((m) => m.PrivacyPolicyComponent),
  },
  {
    // QA D6402 (r94): public legal notice and terms of use, linked from the sign-in page.
    path: 'mentions-legales',
    loadComponent: () => import('./legal/mentions-legales').then((m) => m.MentionsLegalesComponent),
  },
  {
    path: 'cgu',
    loadComponent: () => import('./legal/cgu').then((m) => m.CguComponent),
  },
  {
    path: 'onboarding/role-welcome',
    loadComponent: () =>
      import('./onboarding/role-welcome/role-welcome').then((m) => m.RoleWelcomeComponent),
  },

  // First-login credential setup (authenticated but not yet through account-setup guard)
  {
    path: 'account-setup',
    canActivate: [AuthGuard],
    loadComponent: () =>
      import('./account-setup/account-setup').then((m) => m.AccountSetupComponent),
  },

  // Authenticated shell
  {
    path: '',
    canActivate: [AuthGuard, AccountSetupGuard],
    loadComponent: () => import('./shell/shell').then((m) => m.ShellComponent),
    children: [
      {
        path: 'dashboard',
        // A provider user (private pharmacy or laboratory) lands on /provider.
        canActivate: [SuperAdminRedirectGuard, ProviderHomeRedirectGuard],
        loadComponent: () => import('./dashboard/dashboard').then((m) => m.DashboardComponent),
      },

      // ─── Patient Portal (ROLE_PATIENT only) ───────────────────
      {
        path: 'my-appointments',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-appointments/my-appointments.component').then(
            (m) => m.MyAppointmentsComponent,
          ),
      },
      // The two URL shapes appointment confirmation emails have always used
      // (`app.frontend.appointments.*-path` + appointmentId). Neither had a
      // route until 2026-08-25, so every one of those links landed on the
      // wildcard. They redirect into the view above with the right modal
      // open. NO RoleGuard here deliberately: the guard 403s a signed-out
      // visitor, and someone arriving from an email is signed out by
      // default — AuthGuard on the parent bounces them to login with a
      // returnUrl, and RoleGuard on /my-appointments does the role check
      // once they land.
      {
        path: 'appointments/reschedule/:id',
        canActivate: [AppointmentLinkGuard],
        data: { action: 'reschedule' },
        children: [],
      },
      {
        path: 'appointments/cancel/:id',
        canActivate: [AppointmentLinkGuard],
        data: { action: 'cancel' },
        children: [],
      },
      {
        path: 'my-education',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-education/my-education.component').then(
            (m) => m.MyEducationComponent,
          ),
      },
      {
        path: 'my-medications',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-medications/my-medications.component').then(
            (m) => m.MyMedicationsComponent,
          ),
      },
      {
        path: 'my-lab-results',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-lab-results/my-lab-results.component').then(
            (m) => m.MyLabResultsComponent,
          ),
      },
      {
        // QA D2342 (r63): the patient's released imaging reports and key images.
        path: 'my-imaging',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-imaging/my-imaging.component').then(
            (m) => m.MyImagingComponent,
          ),
      },
      {
        path: 'my-vitals',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-vitals/my-vitals.component').then((m) => m.MyVitalsComponent),
      },
      {
        path: 'my-screenings',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-screenings/my-screenings.component').then(
            (m) => m.MyScreeningsComponent,
          ),
      },
      {
        path: 'my-billing',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-billing/my-billing.component').then(
            (m) => m.MyBillingComponent,
          ),
      },
      {
        // T-45: patient portal pharmacy invoice & payment history
        path: 'my-pharmacy-invoices',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-pharmacy-invoices/my-pharmacy-invoices.component').then(
            (m) => m.MyPharmacyInvoicesComponent,
          ),
      },
      {
        path: 'my-visits',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-visits/my-visits.component').then((m) => m.MyVisitsComponent),
      },
      {
        path: 'my-care-team',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-care-team/my-care-team.component').then(
            (m) => m.MyCareTeamComponent,
          ),
      },
      {
        path: 'my-records',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-records/my-records.component').then(
            (m) => m.MyRecordsComponent,
          ),
      },
      {
        path: 'my-medical-history',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-medical-history/my-medical-history.component').then(
            (m) => m.MyMedicalHistoryComponent,
          ),
      },
      {
        path: 'my-sharing',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-sharing/my-sharing.component').then(
            (m) => m.MySharingComponent,
          ),
      },
      {
        path: 'my-family-access',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-family-access/my-family-access.component').then(
            (m) => m.MyFamilyAccessComponent,
          ),
      },
      {
        path: 'my-family-access/:patientId',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-family-access/proxy-data-viewer/proxy-data-viewer.component').then(
            (m) => m.ProxyDataViewerComponent,
          ),
      },
      {
        path: 'my-summaries',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-summaries/my-summaries.component').then(
            (m) => m.MySummariesComponent,
          ),
      },
      {
        path: 'my-documents',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-documents/my-documents.component').then(
            (m) => m.MyDocumentsComponent,
          ),
      },
      {
        path: 'my-notifications',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./patient-portal/my-notifications/my-notifications.component').then(
            (m) => m.MyNotificationsComponent,
          ),
      },

      // Patients
      {
        path: 'patients',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_SCIENTIST',
            // 2026-08-23 role audit: both backend layers (GET /patients
            // matcher + controller) always admitted lab technicians; the
            // guard was the only rejecting layer.
            'ROLE_LAB_TECHNICIAN',
            'ROLE_QUALITY_MANAGER',
            // E9 #69: the pharmacist reads the chart to verify a prescription.
            'ROLE_PHARMACIST',
            // Role audit D7: consulting clinicians read the chart. Admitted
            // only once ALL five backend layers the page calls were widened
            // (patient read, vitals, encounters, appointments, hospital
            // scope) — admitting the route alone would have traded one 403
            // for four empty panels.
            'ROLE_RADIOLOGIST',
            'ROLE_ANESTHESIOLOGIST',
            'ROLE_PHYSIOTHERAPIST',
          ],
        },
        children: [
          {
            path: '',
            loadComponent: () =>
              import('./patients/patient-list').then((m) => m.PatientListComponent),
          },
          {
            // Exactly the registrars POST /patients admits (QA D55): a doctor
            // reached the form and got a 403 on submit.
            path: 'new',
            canActivate: [RoleGuard],
            data: {
              roles: [
                'ROLE_SUPER_ADMIN',
                'ROLE_HOSPITAL_ADMIN',
                'ROLE_RECEPTIONIST',
                'ROLE_NURSE',
                'ROLE_MIDWIFE',
              ],
            },
            loadComponent: () =>
              import('./patients/patient-form').then((m) => m.PatientFormComponent),
          },
          {
            path: ':id',
            loadComponent: () =>
              import('./patients/patient-detail').then((m) => m.PatientDetailComponent),
          },
        ],
      },

      // Appointments
      {
        path: 'appointments',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            // 2026-08-23 role audit: the backend admits STAFF on every
            // appointment read endpoint — the guard was the outlier.
            'ROLE_STAFF',
          ],
        },
        children: [
          {
            path: '',
            canActivate: [hospitalScopeFromUrlGuard],
            data: { requiresHospitalScope: true, supportsGlobalHospitalView: true },
            loadComponent: () =>
              import('./appointments/appointment-list').then((m) => m.AppointmentListComponent),
          },
          {
            path: 'new',
            loadComponent: () =>
              import('./appointments/appointment-form').then((m) => m.AppointmentFormComponent),
          },
          {
            // Cadence visual scheduling grid (P1 #7) — lazy so FullCalendar
            // only ships when this route is visited.
            path: 'calendar',
            data: { requiresHospitalScope: true },
            loadComponent: () =>
              import('./appointments/calendar/appointment-calendar.component').then(
                (m) => m.AppointmentCalendarComponent,
              ),
          },
          {
            path: ':id',
            loadComponent: () =>
              import('./appointments/appointment-detail').then((m) => m.AppointmentDetailComponent),
          },
        ],
      },

      // Disease registries (Tier 2 item 35). Role set mirrors the
      // @PreAuthorize on ProgramRegistryController / ProgramEnrollmentController
      // exactly - the clinical write set, MIDWIFE included because ANC is one
      // of the six programmes. A broader guard here would land users on 403s.
      {
        path: 'registries',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./registries/registries').then((m) => m.RegistriesComponent),
      },

      // Panel management / empanelment (Tier 2 item 37). Role set mirrors
      // the @PreAuthorize on PatientPanelController / PanelWorklistController
      // exactly - the same clinical write set as /registries.
      {
        path: 'panels',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_DOCTOR',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./panel/panel').then((m) => m.PanelComponent),
      },

      // Release of information (Tier 2 item 39b). Role set mirrors the
      // @PreAuthorize on PatientRoiController / RoiWorklistController
      // exactly - intake includes the desk; decisions tighten in-page.
      {
        path: 'roi',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_RECEPTIONIST',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_DOCTOR',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./roi/roi').then((m) => m.RoiComponent),
      },

      // API keys + outbound webhooks (Tier 2 item 45) — mirrors
      // ApiKeyController / WebhookEndpointController exactly. ROLE_IT_STAFF
      // was never seeded by any migration (E9 #68): dropped here and there.
      {
        path: 'webhooks',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./webhooks/webhooks').then((m) => m.WebhooksComponent),
      },

      // Patient notification sends (V312, scorecard K3) — mirrors
      // PatientNotificationDeliveryController; the backend needs one pinned
      // hospital, so a super-admin in global view picks one first.
      {
        path: 'patient-notifications',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./patient-notifications/patient-notifications').then(
            (m) => m.PatientNotificationsComponent,
          ),
      },

      // Staff
      {
        path: 'staff',
        canActivate: [RoleGuard],
        data: {
          // The list follows the hospital the super-admin selected: the shell shows the scope chip
          // and honours ?hospitalId=; the all-hospitals view stays available.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_RECEPTIONIST',
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            // 2026-08-23 role audit: the backend GET /staff matcher admits
            // quality managers — the guard was the outlier.
            'ROLE_QUALITY_MANAGER',
          ],
        },
        children: [
          {
            path: '',
            loadComponent: () => import('./staff/staff-list').then((m) => m.StaffListComponent),
          },
          {
            path: ':id',
            loadComponent: () => import('./staff/staff-detail').then((m) => m.StaffDetailComponent),
          },
        ],
      },

      // Staff Scheduling
      {
        path: 'scheduling',
        canActivate: [RoleGuard, hospitalScopeFromUrlGuard],
        data: {
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_SCIENTIST',
            'ROLE_QUALITY_MANAGER',
          ],
        },
        loadComponent: () => import('./scheduling/scheduling').then((m) => m.SchedulingComponent),
      },

      // On-call rota (P2 #13). Own top-level route, NOT a /scheduling child:
      // doctorHiddenRoutes hides /scheduling from doctors, who are readers
      // here. Roles mirror OnCallScheduleController.READ_ROLES exactly (no
      // ROLE_ADMIN — the backend does not grant it); write controls are gated
      // in-component to the narrower WRITE_ROLES.
      {
        path: 'on-call',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./on-call/on-call').then((m) => m.OnCallComponent),
      },

      // Departments
      {
        path: 'departments',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_RECEPTIONIST',
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_SCIENTIST',
            'ROLE_QUALITY_MANAGER',
          ],
        },
        children: [
          {
            path: '',
            loadComponent: () =>
              import('./departments/department-list').then((m) => m.DepartmentListComponent),
          },
          {
            path: ':id',
            loadComponent: () =>
              import('./departments/department-detail').then((m) => m.DepartmentDetailComponent),
          },
        ],
      },

      // Billing-money plan PR 2: the hospital's price list (grille tarifaire).
      // Read by every role that bills or quotes; the page offers writes only to
      // the hospital admin and the accountant (action-permissions.ts).
      {
        path: 'billing/tarifs',
        canActivate: [RoleGuard],
        data: {
          // The list follows the hospital the super-admin selected: the shell shows the scope chip
          // and honours ?hospitalId=; the all-hospitals view stays available.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_RECEPTIONIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/price-list/price-list.component').then((m) => m.PriceListComponent),
      },

      // Billing-money plan PR 6: the hospital's payer catalogue (organismes
      // payeurs, formules and their rules). Read by every role that bills or
      // links a coverage; writes are the hospital admin's and the accountant's
      // only (action-permissions.ts).
      {
        path: 'billing/organismes',
        canActivate: [RoleGuard],
        data: {
          // The list follows the hospital the super-admin selected: the shell shows the scope chip
          // and honours ?hospitalId=; the all-hospitals view stays available.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_RECEPTIONIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/payers/payers.component').then((m) => m.PayersComponent),
      },

      // Insurer claims PRs 2-4 (QA D3983): bordereaux, insurer payments and receivables; mirrors
      // InsurerClaimController (the hospital admin and the accountant alone record payments and decide write-offs;
      // each screen shows the other claims roles what they may read).
      {
        path: 'billing/bordereaux',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/insurer-claims/claim-batches.component').then(
            (m) => m.ClaimBatchesComponent,
          ),
      },
      {
        path: 'billing/bordereaux/:id',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/insurer-claims/claim-batch-detail.component').then(
            (m) => m.ClaimBatchDetailComponent,
          ),
      },
      {
        path: 'billing/reglements-assureurs',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/insurer-claims/insurer-payments.component').then(
            (m) => m.InsurerPaymentsComponent,
          ),
      },
      {
        path: 'billing/creances-assureurs',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/insurer-claims/insurer-receivables.component').then(
            (m) => m.InsurerReceivablesComponent,
          ),
      },

      // QA D2706 (r70): the hospital's insurer shares in one list, the claims reviewer's own screen; mirrors
      // GET /billing-invoices/payer-shares (InvoicePayerShareController).
      {
        path: 'billing/parts-assureurs',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
          ],
        },
        loadComponent: () =>
          import('./billing/payer-shares/payer-shares-list.component').then(
            (m) => m.PayerSharesListComponent,
          ),
      },

      // Billing-money plan PR 10 (QA r65 D2326): every till of the hospital on a day, the day report and
      // the journal. Hospital admin and accountant (the super-admin reads); mirrors CashSessionController.
      {
        path: 'billing/caisses',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: ['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN', 'ROLE_ACCOUNTANT'],
        },
        loadComponent: () =>
          import('./billing/cash-session/cash-supervisor.component').then(
            (m) => m.CashSupervisorComponent,
          ),
      },

      // Billing-money plan PR 10 (QA r65 D2672): the pharmacist's own till, counted and closed.
      {
        path: 'pharmacy/caisse',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_PHARMACIST'],
        },
        loadComponent: () =>
          import('./billing/cash-session/pharmacy-cash.page').then(
            (m) => m.PharmacyCashPageComponent,
          ),
      },

      // Billing
      {
        path: 'billing',
        canActivate: [RoleGuard],
        data: {
          // The list follows the hospital the super-admin selected: the shell shows the scope chip
          // and honours ?hospitalId=; the all-hospitals view stays available.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_ACCOUNTANT',
            'ROLE_RECEPTIONIST',
          ],
        },
        loadComponent: () => import('./billing/billing').then((m) => m.BillingComponent),
      },

      // Laboratory
      {
        path: 'lab',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            'ROLE_SUPER_ADMIN',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
          ],
        },
        loadComponent: () => import('./lab/lab').then((m) => m.LabComponent),
      },
      {
        path: 'lab-results',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            // ROLE_ADMIN removed (B16): neither the SecurityConfig matcher on
            // GET /lab-results nor the @PreAuthorize on the controller admits
            // it, so the entry was a link to a 403. PHARMACIST is admitted by
            // the read endpoint (E9 #69) but stays out here on purpose — this
            // screen also loads /lab-orders and the critical queue, which
            // refuse a pharmacist; they read results from the chart instead.
            'ROLE_SUPER_ADMIN',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-results/lab-results').then((m) => m.LabResultsComponent),
      },
      {
        // Blood bank workbench (Tier 2 item 28). Roles mirror
        // TransfusionController's READER set exactly; the request / laboratory
        // / bedside actions are gated in-component to the narrower sets, which
        // are themselves the controller's PRESCRIBER, LABORATORY and BEDSIDE
        // expressions.
        path: 'transfusions',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_SURGEON',
            'ROLE_MIDWIFE',
            'ROLE_NURSE',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./transfusion/transfusion').then((m) => m.TransfusionComponent),
      },
      {
        // Roles mirror MortalityController's READER set; recording is gated in-component.
        // The screen and its API existed with no route, so nobody could open it (QA round 35).
        path: 'mortality',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_SURGEON',
            'ROLE_MIDWIFE',
            'ROLE_NURSE',
            'ROLE_QUALITY_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./mortality/mortality').then((m) => m.MortalityComponent),
      },
      {
        // Roles mirror MicroCultureController.READ_ROLES exactly (P3 #19) —
        // resulting/finalize buttons are gated in-component to the narrower
        // ENTRY/FINALIZE role sets.
        path: 'microbiology',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_PHARMACIST',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./micro/microbiology').then((m) => m.MicrobiologyComponent),
      },
      {
        path: 'lab-approval-queue',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-approval-queue/lab-approval-queue').then(
            (m) => m.LabApprovalQueueComponent,
          ),
      },
      // Release worklist (B14). Roles mirror the @PreAuthorize on
      // GET /lab-results/pending-release — the five laboratory roles — plus
      // SUPER_ADMIN, which that annotation does not name but the backend
      // admits anyway: RoleExpansion.SUPER_ADMIN_INHERITS grants every
      // super-admin ROLE_LAB_SCIENTIST, so hasAnyRole(...) passes. Omitting
      // it here 403'd the one role LabResultAuthority.RELEASE_ROLES
      // guarantees may always release, out of its own queue.
      // Scope-gated: getPendingRelease refuses a scopeless read outright
      // ("A hospital scope is required for the release worklist"), so a
      // super-admin in global view is asked to pick a hospital first.
      {
        path: 'lab-release-worklist',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-release-worklist/lab-release-worklist').then(
            (m) => m.LabReleaseWorklistComponent,
          ),
      },
      {
        // r65 D2183: the critical results still waiting for a clinician's
        // read-back, read-only, for the hospital admin the escalation pages
        // from round 2. GET /lab-results/hospital/{id}/critical/unacknowledged.
        path: 'lab-critical-pending',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          hospitalNetworkTitleKey: 'NAV.LAB_CRITICAL_PENDING',
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN', 'ROLE_LAB_DIRECTOR'],
        },
        loadComponent: () =>
          import('./lab/lab-critical-pending/lab-critical-pending').then(
            (m) => m.LabCriticalPendingComponent,
          ),
      },
      {
        path: 'lab-qc-dashboard',
        canActivate: [RoleGuard],
        data: {
          // ADMIN removed per role audit C1 — the QC backend rejects it.
          // r63 D2304: the technician runs and records the daily controls, so
          // the bench roles reach the dashboard (the QC endpoints admit them).
          roles: [
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-qc-dashboard/lab-qc-dashboard').then((m) => m.LabQcDashboardComponent),
      },
      {
        path: 'lab-ops-dashboard',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_QUALITY_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-ops-dashboard/lab-ops-dashboard').then(
            (m) => m.LabOpsDashboardComponent,
          ),
      },
      {
        path: 'lab-staff',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-staff-list/lab-staff-list').then((m) => m.LabStaffListComponent),
      },
      {
        path: 'lab-test-config',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_SCIENTIST',
            'ROLE_QUALITY_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-test-config/lab-test-config').then((m) => m.LabTestConfigComponent),
      },
      {
        path: 'lab-instruments',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-instruments/lab-instruments').then((m) => m.LabInstrumentsComponent),
      },
      // Instrument outbox monitor (P2 #17) — roles mirror the backend READ set
      // on GET /lab-instrument-outbox/** exactly.
      {
        path: 'lab-outbox',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-outbox/lab-outbox').then((m) => m.LabOutboxComponent),
      },
      {
        path: 'lab-inventory',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_LAB_DIRECTOR',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_SCIENTIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./lab/lab-inventory/lab-inventory').then((m) => m.LabInventoryComponent),
      },

      // Profile (all authenticated users)
      {
        path: 'profile',
        loadComponent: () => import('./profile/profile').then((m) => m.ProfileComponent),
      },

      // Settings hub — preferences, language, shortcuts to security/notification
      // pages. Replaced the old /settings → /profile redirect because both
      // header menu items pointed at the same screen, which surprised users.
      {
        path: 'settings',
        loadComponent: () => import('./settings/settings').then((m) => m.SettingsComponent),
      },

      // Notifications
      {
        path: 'notifications',
        loadComponent: () =>
          import('./notifications/notification-list').then((m) => m.NotificationListComponent),
      },
      {
        path: 'notification-settings',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_PATIENT'] },
        loadComponent: () =>
          import('./notifications/notification-settings').then(
            (m) => m.NotificationSettingsComponent,
          ),
      },

      // Chat / Messages
      {
        path: 'chat',
        loadComponent: () => import('./chat/chat').then((m) => m.ChatComponent),
      },

      // Announcements (all authenticated users can view; admins can also manage)
      {
        path: 'announcements',
        loadComponent: () =>
          import('./announcements/announcement-list').then((m) => m.AnnouncementListComponent),
      },

      // Hospitals (Admin)
      {
        path: 'hospitals',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_SUPER_ADMIN',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_RECEPTIONIST',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
          ],
        },
        loadComponent: () =>
          import('./hospitals/hospital-list').then((m) => m.HospitalListComponent),
      },

      // Reading only; the lifecycle management route retains its own role gate.
      {
        path: 'hospitals/:id/overview',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_HOSPITAL_ADMIN'] },
        loadComponent: () =>
          import('./hospitals/hospital-overview').then((m) => m.HospitalOverviewComponent),
      },

      // Hospital detail with Lifecycle panel (MVP-c2-frontend — see
      // docs/super-admin-gaps.md). Super-admin-only because the
      // panel can suspend / archive / schedule purge.
      {
        path: 'hospitals/:id',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./hospitals/hospital-detail').then((m) => m.HospitalDetailComponent),
      },

      // Organizations (Admin)
      {
        path: 'organizations',
        canActivate: [RoleGuard],
        // ADMIN removed per role audit C1 — org management is platform IT
        // and every backend call rejected the role anyway.
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./organizations/organization-list').then((m) => m.OrganizationListComponent),
      },
      {
        path: 'organizations/:id',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./organizations/organization-detail').then((m) => m.OrganizationDetailComponent),
      },

      // Users (Admin)
      {
        path: 'users',
        canActivate: [RoleGuard],
        // The hospital admin onboards their own staff (QA D117).
        data: { roles: ['ROLE_ADMIN', 'ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN'] },
        loadComponent: () => import('./users/user-list').then((m) => m.UserListComponent),
      },

      // Roles (Admin)
      {
        path: 'roles',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./roles/role-list').then((m) => m.RoleListComponent),
      },

      // Platform (Admin)
      // MVP-5b: SUPER_ADMIN is rewritten to /super-admin/platform for
      // namespace consistency; ADMIN keeps the legacy /platform path.
      {
        path: 'platform',
        // Hidden for now (core/platform-registry-ui.ts): the address lands on the dashboard.
        canActivate: [
          platformRegistryUiGuard,
          superAdminPathRewriteGuard('/super-admin/platform'),
          RoleGuard,
        ],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./platform/platform').then((m) => m.PlatformComponent),
      },

      // Encounters
      {
        path: 'encounters',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./encounters/encounters').then((m) => m.EncountersComponent),
      },
      // D96: the worklist's "start" and every deep link land on one encounter.
      {
        path: 'encounters/:id',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./encounters/encounters').then((m) => m.EncountersComponent),
      },

      // Admissions
      {
        path: 'admissions',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./admissions/admissions').then((m) => m.AdmissionsComponent),
      },

      // The ward board (Tier 2 items 31/32 — occupants, census, isolation).
      // Deliberately NOT under bed-management: that route is admin CRUD and
      // guards to HOSPITAL_ADMIN/SUPER_ADMIN, whereas the board is a clinical
      // tool and its backend allows the whole ward team. Guarding it the same
      // way would make it unreachable for the charge nurse it exists for.
      {
        path: 'bed-board',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
          ],
        },
        loadComponent: () => import('./bed-board/bed-board').then((m) => m.BedBoardComponent),
      },

      // Bed management (P0 #4 — ward/bed CRUD + occupancy)
      {
        path: 'bed-management',
        canActivate: [RoleGuard],
        data: {
          // Global reads are supported; each write names its owning hospital.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          // ADMIN removed per role audit C1 — the bed backend rejects it.
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./bed-management/bed-management').then((m) => m.BedManagementComponent),
      },

      // Slot inventory administration (P2 #11 — visit types, session
      // templates, generation). Backend writes are HOSPITAL_ADMIN/SUPER_ADMIN
      // (no ROLE_ADMIN), so the route matches that exactly.
      {
        path: 'slot-admin',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./slot-admin/slot-admin').then((m) => m.SlotAdminComponent),
      },

      // Scheduled reports (P3 #25a) — roles mirror ReportController's
      // class-level @PreAuthorize exactly (HOSPITAL_ADMIN / SUPER_ADMIN).
      {
        path: 'reports',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./reports/reports').then((m) => m.ReportsComponent),
      },

      // Provisional platform rule: notes unsigned for more than 72 hours at the
      // acting hospital. Mirrors UnsignedNoteController's @PreAuthorize.
      {
        path: 'unsigned-notes',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./unsigned-notes/unsigned-notes-page').then((m) => m.UnsignedNotesPageComponent),
      },

      // Disease surveillance — top diagnoses per month. Mirrors
      // MorbidityDashboardController's @PreAuthorize exactly. The BACKEND
      // decides scope from the caller's authorities (own hospital vs
      // network), so this guard only controls who reaches the page.
      {
        path: 'morbidity',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./morbidity/morbidity').then((m) => m.MorbidityComponent),
      },

      // Discharge (approvals + summaries)
      {
        path: 'discharge',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./discharge/discharge').then((m) => m.DischargeComponent),
      },

      // Maternity (history board, OB/GYN referrals, ultrasound, birth plans,
      // prenatal scheduling, postpartum). RECEPTIONIST is included for the
      // prenatal-scheduling tab only; the other tabs are role-gated inside.
      {
        path: 'maternity',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./maternity/maternity').then((m) => m.MaternityComponent),
      },

      // The labour board: the roles that read labour episodes and partographs (GET /labor/board).
      // No reception, no administration: the board shows partograph values.
      {
        path: 'labour-board',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./labour-board/labour-board').then((m) => m.LabourBoardComponent),
      },

      // Prescriptions
      {
        path: 'prescriptions',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            // 2026-08-23 role audit: the backend list endpoint always
            // admitted midwives; the guard was the only rejecting layer.
            // (POST /prescriptions still excludes midwives at the controller.)
            'ROLE_MIDWIFE',
            'ROLE_PHARMACIST',
            // Tier 2 item 33: the pharmacist-verification button lives on this
            // page, and PHARMACY_VERIFIER is on the backend's endpoint — but
            // the guard rejected it, so the role that exists to do this job
            // could not reach the page it is done on.
            'ROLE_PHARMACY_VERIFIER',
            // ROLE_ADMIN is not here: neither backend read admits it (GET
            // /prescriptions and GET /prescriptions/{id}), and RoleExpansion
            // grants it nothing, so the page could only toast "failed to
            // load". Same fix as the lab-result entries (B16).
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./prescriptions/prescriptions').then((m) => m.PrescriptionsComponent),
      },

      // Nurse Station
      {
        path: 'nurse-station',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          // Role audit decision C5: the bedside nurse station is for
          // clinical staff — admins oversee via the patient tracker. The
          // /nurse/** backend always rejected HOSPITAL_ADMIN and ADMIN.
          roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./nurse-station/nurse-station').then((m) => m.NurseStationComponent),
      },

      // Inpatient eMAR — bedside five-rights barcode-scan loop (P1 #8)
      {
        path: 'emar',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./nurse-station/emar/emar.component').then((m) => m.EmarComponent),
      },

      // QA D2681: the ward store, read and drawn from by the ward's nurses.
      {
        path: 'ward-stock',
        canActivate: [RoleGuard],
        // Nurse only (no super-admin global view): the nurse's active hospital is the store's.
        data: { roles: ['ROLE_NURSE'] },
        loadComponent: () =>
          import('./nurse-station/ward-stock/ward-stock').then((m) => m.WardStockComponent),
      },

      // Patient Tracker Board (MVP 5)
      {
        path: 'patient-tracker',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./patient-tracker/patient-tracker.component').then(
            (m) => m.PatientTrackerComponent,
          ),
      },

      // Provider In-Basket (MVP 7)
      {
        path: 'in-basket',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_LAB_SCIENTIST',
            'ROLE_LAB_TECHNICIAN',
            'ROLE_LAB_MANAGER',
            'ROLE_LAB_DIRECTOR',
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_PHYSICIAN',
            'ROLE_SURGEON',
            'ROLE_HOSPITAL_ADMIN',
            // QA D1592: a newborn a delivery could not register waits here for reception.
            'ROLE_RECEPTIONIST',
            // Provisional rule 1 (2026-11-15): the pre-authorisation to obtain after an urgent imaging study.
            'ROLE_BILLING_SPECIALIST',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./in-basket/in-basket-page').then((m) => m.InBasketPageComponent),
      },

      // Imaging
      {
        path: 'imaging',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            // 2026-08-23 role audit: the backend admits midwives on imaging
            // order creation and listing — the guard was the outlier.
            'ROLE_MIDWIFE',
            'ROLE_RADIOLOGIST',
            // Policy rule 3 (2026-11-20, provisional): the imaging technician works the worklist
            // (check-in, the exam, its record and key images); no order, no report.
            'ROLE_IMAGING_TECHNICIAN',
            // User decision 2026-11-14: the hospital admin and the super-admin read Imagerie
            // (orders and released reports of their hospitals), read-only.
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./imaging/imaging').then((m) => m.ImagingComponent),
      },

      // Imaging PACS connection (V317): the hospital's DICOMweb address and
      // credentials for the in-app viewer. Hospital admin (own hospital) and
      // super-admin, as the backend's /hospitals/{id}/pacs-settings.
      {
        path: 'imaging-pacs-settings',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./imaging/pacs-settings/pacs-settings.component').then(
            (m) => m.PacsSettingsComponent,
          ),
      },

      // V356: « Règles cliniques et validation » — the provisional rule sets and this hospital's
      // sign-off of each. Same roles as its sidebar entry; the backend's READ_ROLES include them all.
      {
        path: 'clinical-rules',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_DOCTOR',
            'ROLE_SURGEON',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_PHARMACIST',
          ],
        },
        loadComponent: () =>
          import('./clinical-rules/clinical-rules.component').then((m) => m.ClinicalRulesComponent),
      },

      // QA D4102 (r81): the register of unresolved urgent alerts. The server keeps, among the doctors, the
      // médecin-chef only, and gives an administrator no patient.
      {
        path: 'urgent-alerts/incidents',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_DOCTOR', 'ROLE_PHYSICIAN', 'ROLE_SURGEON'],
        },
        loadComponent: () =>
          import('./urgent-alerts/urgent-incident-register.component').then(
            (m) => m.UrgentIncidentRegisterComponent,
          ),
      },

      // Consultations
      {
        path: 'consultations',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./consultations/consultations').then((m) => m.ConsultationsComponent),
      },

      // Treatment Plans
      {
        path: 'treatment-plans',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            // 2026-08-23 role audit: every backend treatment-plan endpoint
            // admits midwives — the guard was the outlier.
            'ROLE_MIDWIFE',
            // Role audit decision C4: writing treatment plans is the
            // physiotherapist's core duty — admitted end-to-end.
            'ROLE_PHYSIOTHERAPIST',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./treatment-plans/treatment-plans').then((m) => m.TreatmentPlansComponent),
      },

      // Referrals
      {
        path: 'referrals',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            // 2026-08-23 role audit: OB-GYN referrals are an explicit midwife
            // duty in the backend role model — the guard was the outlier.
            'ROLE_MIDWIFE',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./referrals/referrals').then((m) => m.ReferralsComponent),
      },

      // Audit Logs
      // MVP-5b: SUPER_ADMIN is rewritten to /super-admin/audit-logs;
      // HOSPITAL_ADMIN + ADMIN keep the legacy /audit-logs path.
      {
        path: 'audit-logs',
        canActivate: [superAdminPathRewriteGuard('/super-admin/audit-logs'), RoleGuard],
        data: {
          // Lab leadership added per role audit decision C6 — quality
          // managers and lab directors review audit trails (CAP/ISO 15189).
          // Mirrors AuditEventLogController.AUDIT_READ_ROLES.
          roles: [
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
            'ROLE_LAB_DIRECTOR',
            'ROLE_QUALITY_MANAGER',
          ],
        },
        loadComponent: () => import('./audit-logs/audit-logs').then((m) => m.AuditLogsComponent),
      },

      // Reception / Front Desk Cockpit
      {
        path: 'reception',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_RECEPTIONIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./reception/reception-cockpit/reception-cockpit.component').then(
            (m) => m.ReceptionCockpitComponent,
          ),
      },

      // EMPI candidate-match panel (roadmap row 25 follow-on).
      // Guard mirrors the backend EmpiProbabilisticController which
      // allows SUPER_ADMIN / HOSPITAL_ADMIN / RECEPTIONIST / NURSE /
      // DOCTOR (per the cell text + the @PreAuthorize on the
      // controller). Mismatching the guard would make the UI
      // unreachable for its intended users — row-32 KPI cards Copilot
      // lesson on PR #341.
      {
        path: 'reception/empi-candidates',
        // QA D987: not offered while the matcher is switched off (it answers 404).
        canActivate: [RoleGuard, empiEnabledGuard],
        data: {
          roles: [
            'ROLE_RECEPTIONIST',
            'ROLE_NURSE',
            'ROLE_DOCTOR',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./reception/empi-candidates-panel/empi-candidates-panel.component').then(
            (m) => m.EmpiCandidatesPanelComponent,
          ),
      },

      // Pharmacy Module
      {
        path: 'medication-catalog',
        canActivate: [RoleGuard],
        data: {
          // E9 #68: the store manager is on every MedicationCatalogController read;
          // the guard refused a role the API admits.
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_STORE_MANAGER',
            'ROLE_DOCTOR',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/medication-catalog').then((m) => m.MedicationCatalogComponent),
      },
      // Drug-interaction KB curation (P2 #14). Roles mirror the backend
      // READ_ROLES on /drug-interactions exactly; write controls are gated
      // in-component to WRITE_ROLES (SUPER_ADMIN: the list is shared by every hospital).
      {
        path: 'pharmacy/drug-interactions',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/drug-interactions').then((m) => m.DrugInteractionsComponent),
      },
      {
        path: 'pharmacy-registry',
        canActivate: [RoleGuard],
        data: {
          // E9 #68 / QA D39: the page reads and writes /pharmacy-registry
          // (PharmacyRegistryController), whose list admits the hospital admin
          // and whose create/update/delete are hospital-admin and super-admin only.
          roles: ['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./pharmacy/pharmacy-registry').then((m) => m.PharmacyRegistryComponent),
      },
      {
        path: 'pharmacy/inventory',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/inventory-dashboard').then((m) => m.InventoryDashboardComponent),
      },
      {
        path: 'pharmacy/goods-receipt',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/goods-receipt').then((m) => m.GoodsReceiptComponent),
      },
      {
        path: 'pharmacy/stock-adjustment',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/stock-adjustment').then((m) => m.StockAdjustmentComponent),
      },
      {
        // QA D4183 (r81): the physical stock counts, their confirmation and the balance
        // reconciliation; roles mirror the reads of pharmacy.StockCountController (the accountant
        // reads; each write is offered from action-permissions.ts).
        path: 'pharmacy/stock-count',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./pharmacy/stock-count').then((m) => m.StockCountComponent),
      },
      {
        // QA D4183 (r81): the consumption report; roles mirror StockCountController#consumption.
        path: 'pharmacy/consumption',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_INVENTORY_CLERK',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_ACCOUNTANT',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/stock-consumption').then((m) => m.StockConsumptionComponent),
      },
      {
        // QA D967: the controlled-drug register; roles mirror ControlledRegisterController.
        path: 'pharmacy/controlled-register',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_STORE_MANAGER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/controlled-register').then((m) => m.ControlledRegisterComponent),
      },
      {
        path: 'pharmacy/dispensing',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () => import('./pharmacy/dispensing').then((m) => m.DispensingComponent),
      },
      {
        path: 'pharmacy/stock-routing',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/stock-routing').then((m) => m.StockRoutingComponent),
      },
      {
        // P-05: deep-link variant — work-queue rows navigate here with the
        // prescription ID pre-filled so users never type or paste a UUID.
        path: 'pharmacy/stock-routing/:prescriptionId',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_PHARMACY_VERIFIER',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/stock-routing').then((m) => m.StockRoutingComponent),
      },
      {
        // P-09: pharmacist-led MTM (Medication Therapy Management) review.
        path: 'pharmacy/mtm',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_PHARMACIST', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () => import('./pharmacy/mtm-review').then((m) => m.MtmReviewComponent),
      },
      {
        // T-43/T-44: pharmacy checkout & French printable receipt
        path: 'pharmacy/checkout',
        canActivate: [RoleGuard],
        data: {
          // QA D5001 (r82): one hospital's page; a super-admin in global view picks one first.
          requiresHospitalScope: true,
          // ROLE_CASHIER was never seeded by any migration (E9 #68); the
          // caisse is BILLING_SPECIALIST / ACCOUNTANT work on this platform.
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/pharmacy-checkout').then((m) => m.PharmacyCheckoutComponent),
      },
      {
        // QA D2309: counter (OTC, walk-in) sale; mirrors POST /pharmacy-sales
        // (ClinicalActor.dispensesWithOwnRole PHARMACIST). R1754-03: a hospital administrator reads
        // the day's sales here and is not offered the sale form.
        path: 'pharmacy/counter-sale',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN'],
        },
        loadComponent: () => import('./pharmacy/counter-sale').then((m) => m.CounterSaleComponent),
      },
      {
        // T-50: pharmacy insurance claims management (AMU)
        path: 'pharmacy/claims',
        canActivate: [RoleGuard],
        data: {
          // The list follows the hospital the super-admin selected: the shell shows the scope chip
          // and honours ?hospitalId=; the all-hospitals view stays available.
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_CLAIMS_REVIEWER',
            // QA D2925 (r66): the accountant records the payer's answer to a claim.
            'ROLE_ACCOUNTANT',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/pharmacy-claims').then((m) => m.PharmacyClaimsComponent),
      },
      {
        // QA D2673 (r65): the pharmacy's daily reconciliation and its refunds (D2676).
        path: 'pharmacy/reconciliation',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_PHARMACIST', 'ROLE_HOSPITAL_ADMIN', 'ROLE_ACCOUNTANT'],
        },
        loadComponent: () =>
          import('./pharmacy/pharmacy-reconciliation').then(
            (m) => m.PharmacyReconciliationComponent,
          ),
      },
      {
        // Scorecard M6: the hospital's tax attachment, for its admin and for a super-admin acting there.
        // QA D6300 (r94): the policy is the acting hospital's (GET /billing/policy refuses a request
        // without one), so a super-admin in the global view picks the hospital first, as on the other
        // one-hospital billing pages.
        path: 'billing/tax-attachment',
        canActivate: [RoleGuard],
        data: { requiresHospitalScope: true, roles: ['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN'] },
        loadComponent: () =>
          import('./billing/tax-attachment/tax-attachment-settings.component').then(
            (m) => m.TaxAttachmentSettingsComponent,
          ),
      },
      {
        // Policy rule 6 (provisional, V345): « à facturer » asked for, approved by another person, and
        // the urgency overrides finance reviews. Mirrors DispenseBillingDeferralController's readers.
        path: 'pharmacy/billing-deferrals',
        canActivate: [RoleGuard],
        data: {
          roles: [
            'ROLE_PHARMACIST',
            'ROLE_BILLING_SPECIALIST',
            'ROLE_ACCOUNTANT',
            'ROLE_HOSPITAL_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./pharmacy/billing-deferrals').then((m) => m.BillingDeferralsComponent),
      },

      // QA r65 D2760 (owner's request): « Administration » is merged into
      // « Tableau de bord ». The page repeated the dashboard's counters and
      // linked to pages already in the sidebar, so it is gone; a bookmark to
      // /admin lands on the dashboard (which sends a super-admin on to the
      // Control Tower, as before).
      { path: 'admin', pathMatch: 'full', redirectTo: 'dashboard' },

      // Assignment administration. SecurityConfig hard-gates /assignments/**
      // to HOSPITAL_ADMIN + SUPER_ADMIN at the URL layer; the route mirrors it.
      {
        path: 'admin-assignments',
        canActivate: [RoleGuard],
        // Platform admin rules 2026-11-20, rule 1a: the organisation admin works
        // the assignments of its own organisation's hospitals (a reduced set of actions).
        data: { roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN', 'ROLE_ADMIN'] },
        loadComponent: () =>
          import('./admin-assignments/admin-assignments').then((m) => m.AdminAssignmentsComponent),
      },

      // Governance console (permission matrix, security policies, user
      // governance, credential health, baselines). SUPER_ADMIN only: most
      // backing endpoints are SUPER_ADMIN-only, and the flat security-policy
      // reads that would admit HOSPITAL_ADMIN are unscoped cross-tenant.
      // E8 #54: the break-the-glass review — mirrors BreakGlassController's
      // GET /audit and PATCH /{id}/review (HOSPITAL_ADMIN of the hospital, SUPER_ADMIN).
      {
        path: 'break-glass-review',
        canActivate: [RoleGuard],
        // QA r65 D2767: the register is one hospital's. Flagged, so a
        // super-admin in global view gets the hospital directory and the
        // scope chip here, instead of « Sélectionnez un hôpital » and no way
        // to select one.
        data: {
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
          requiresHospitalScope: true,
          hospitalNetworkTitleKey: 'NAV.BREAK_GLASS_REVIEW',
        },
        loadComponent: () =>
          import('./break-glass-review/break-glass-review').then(
            (m) => m.BreakGlassReviewComponent,
          ),
      },
      {
        path: 'admin-governance',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./admin-governance/admin-governance').then((m) => m.AdminGovernanceComponent),
      },

      // Super-Admin Control Tower (SUPER_ADMIN only)
      {
        path: 'super-admin',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./super-admin/super-admin').then((m) => m.SuperAdminComponent),
      },

      // Super-Admin provider facilities: private pharmacies and laboratories
      // (provider plan P1-T12). Mirrors SuperAdminProviderController's
      // hasAuthority('ROLE_SUPER_ADMIN'); 'new' precedes ':id'.
      {
        path: 'super-admin/providers',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/providers/provider-list/provider-list').then(
            (m) => m.ProviderListComponent,
          ),
      },
      {
        path: 'super-admin/providers/new',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/providers/provider-form/provider-form').then(
            (m) => m.ProviderFormComponent,
          ),
      },
      {
        path: 'super-admin/providers/:id',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/providers/provider-detail/provider-detail').then(
            (m) => m.ProviderDetailComponent,
          ),
      },
      {
        path: 'super-admin/providers/:id/resubmit',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/providers/provider-form/provider-form').then(
            (m) => m.ProviderFormComponent,
          ),
      },

      // Provider shell (provider plan P1-T13, AC-12). The backend admits
      // /provider/** from live assignments at the facility, never from a
      // token role, so FacilityTypeGuard asks GET /provider/settings the same
      // question instead of RoleGuard: staff and audit are the facility
      // PROVIDER_ADMIN's only.
      {
        path: 'provider',
        canActivate: [FacilityTypeGuard],
        data: { facilityTypes: ['PHARMACY', 'LABORATORY'] },
        loadComponent: () =>
          import('./provider/provider-home/provider-home').then((m) => m.ProviderHomeComponent),
      },
      {
        path: 'provider/profile',
        canActivate: [FacilityTypeGuard],
        data: { facilityTypes: ['PHARMACY', 'LABORATORY'] },
        loadComponent: () =>
          import('./provider/provider-profile/provider-profile').then(
            (m) => m.ProviderProfileComponent,
          ),
      },
      {
        path: 'provider/staff',
        canActivate: [FacilityTypeGuard],
        data: { facilityTypes: ['PHARMACY', 'LABORATORY'], providerAdmin: true },
        loadComponent: () =>
          import('./provider/provider-staff/provider-staff').then((m) => m.ProviderStaffComponent),
      },
      {
        path: 'provider/audit',
        canActivate: [FacilityTypeGuard],
        data: { facilityTypes: ['PHARMACY', 'LABORATORY'], providerAdmin: true },
        loadComponent: () =>
          import('./provider/provider-audit/provider-audit').then((m) => m.ProviderAuditComponent),
      },

      // Super-Admin Integration Health Console (MVP-3 — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/integrations',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/integration-health/integration-health').then(
            (m) => m.IntegrationHealthComponent,
          ),
      },

      // Super-Admin Integration Message Log + DLQ + Replay
      // (MVP-c3 — Tier 2 #5 in docs/platform-management-gaps-vs-epic.md)
      {
        path: 'super-admin/integration-messages',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/integration-messages/integration-messages').then(
            (m) => m.IntegrationMessagesComponent,
          ),
      },

      // The watch agents: live state of pharmacy and billing, confirmed issues (docs/watch-agents.md)
      {
        path: 'super-admin/watch',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./super-admin/watch/watch').then((m) => m.WatchComponent),
      },

      // Super-Admin Cross-Tenant Audit Search (MVP-8 — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/audit-search',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/audit-search/audit-search').then(
            (m) => m.SuperAdminAuditSearchComponent,
          ),
      },

      // Super-Admin Emergency Global Controls (MVP-7 — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/emergency',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/emergency/emergency').then((m) => m.EmergencyComponent),
      },

      // Super-Admin Subscription / Plan Management (MVP-6 — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/subscriptions',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/subscriptions/subscriptions').then((m) => m.SubscriptionsComponent),
      },

      // Per-tenant cost / chargeback panel (roadmap row 44 follow-on).
      // Mirrors the @PreAuthorize(SUPER_ADMIN) on ChargebackReportController.
      {
        path: 'super-admin/cost',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/cost-panel/cost-panel.component').then((m) => m.CostPanelComponent),
      },

      // Super-Admin Data Residency / Region Tagging (MVP-9 — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/data-residency',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/data-residency/data-residency').then(
            (m) => m.DataResidencyComponent,
          ),
      },

      // Super-Admin Data Residency Policy editor (MVP-9c — see docs/super-admin-gaps.md)
      {
        path: 'super-admin/data-residency/policy',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin/data-residency-policy/data-residency-policy').then(
            (m) => m.DataResidencyPolicyComponent,
          ),
      },

      // MVP-5b — namespaced aliases for the four legacy super-admin
      // surfaces. Loads the same components as the top-level routes;
      // the legacy paths (/feature-flags, /analytics, /audit-logs,
      // /platform) carry a superAdminPathRewriteGuard that bounces a
      // SUPER_ADMIN here while leaving other roles on the legacy URL.
      {
        path: 'super-admin/feature-flags',
        // Hidden for now (core/feature-flags-ui.ts): the address lands on the dashboard.
        canActivate: [featureFlagsUiGuard, RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./feature-flags/feature-flags').then((m) => m.FeatureFlagsComponent),
      },
      // Key rotation (docs/runbooks/key-rotation.md): scan the key ring, re-encrypt under the
      // active key. Super-admin only; no legacy top-level path.
      {
        path: 'super-admin/key-ring',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./super-admin-key-ring/key-ring').then((m) => m.KeyRingComponent),
      },
      {
        path: 'super-admin/analytics',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./analytics/analytics').then((m) => m.AnalyticsComponent),
      },
      {
        path: 'super-admin/audit-logs',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./audit-logs/audit-logs').then((m) => m.AuditLogsComponent),
      },
      {
        path: 'super-admin/platform',
        // Hidden for now (core/platform-registry-ui.ts): the address lands on the dashboard.
        canActivate: [platformRegistryUiGuard, RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./platform/platform').then((m) => m.PlatformComponent),
      },

      // Patient education (resource library + assignment/progress).
      // Writes are SUPER_ADMIN/DOCTOR/NURSE on the backend; MIDWIFE is
      // read-only (library browsing); HOSPITAL_ADMIN has no access.
      {
        path: 'patient-education',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./patient-education/patient-education').then((m) => m.PatientEducationComponent),
      },

      // Medication-history timeline + external pharmacy-fill recording.
      // Roles mirror the backend timeline gate exactly (no MIDWIFE, no admins).
      {
        path: 'medication-history',
        canActivate: [RoleGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_PHARMACIST', 'ROLE_LAB_SCIENTIST'],
        },
        loadComponent: () =>
          import('./medication-history/medication-history').then(
            (m) => m.MedicationHistoryComponent,
          ),
      },

      // Multi-hospital registrations admin (reception-facing). Writes are
      // RECEPTIONIST/HOSPITAL_ADMIN; other clinical roles read.
      {
        path: 'registrations',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
          roles: [
            'ROLE_RECEPTIONIST',
            'ROLE_HOSPITAL_ADMIN',
            'ROLE_DOCTOR',
            'ROLE_NURSE',
            'ROLE_MIDWIFE',
            'ROLE_SUPER_ADMIN',
          ],
        },
        loadComponent: () =>
          import('./registrations/registrations').then((m) => m.RegistrationsComponent),
      },

      // Procedure orders (order → consent → schedule → complete/cancel).
      {
        path: 'procedure-orders',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./procedure-orders/procedure-orders').then((m) => m.ProcedureOrdersComponent),
      },

      // Refill approval queue (provider-facing — pairs with patient portal refills)
      {
        path: 'refills',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_PHARMACIST'] },
        loadComponent: () =>
          import('./refills/refill-approval-list.component').then(
            (m) => m.RefillApprovalListComponent,
          ),
      },

      // CPOE order-set authoring (admin)
      {
        path: 'admin/order-sets',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          hospitalNetworkTitleKey: 'ORDER_SETS.ADMIN_TITLE',
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./admin/order-sets/order-set-list.component').then(
            (m) => m.OrderSetListComponent,
          ),
      },
      {
        path: 'admin/order-sets/:id',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./admin/order-sets/order-set-edit.component').then(
            (m) => m.OrderSetEditComponent,
          ),
      },

      // ADT auto-create intake config (roadmap row 24 admin UI)
      // SUPER_ADMIN only — matches @PreAuthorize on
      // AdtIntakeProviderConfigController.
      {
        path: 'admin/adt-intake-configs',
        canActivate: [RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./admin/adt-intake-config/adt-intake-config.component').then(
            (m) => m.AdtIntakeConfigComponent,
          ),
      },

      // DHIS2 ADX export administration (per-hospital config + mappings + manual trigger)
      {
        path: 'admin/integrations/dhis2',
        canActivate: [RoleGuard],
        data: {
          requiresHospitalScope: true,
          roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
        },
        loadComponent: () =>
          import('./admin/integrations/dhis2-admin-page/dhis2-admin-page.component').then(
            (m) => m.Dhis2AdminPageComponent,
          ),
      },

      // Feature Flags Management
      // MVP-5b: legacy /feature-flags is superseded by /super-admin/feature-flags.
      // SUPER_ADMIN gets a transparent rewrite (so bookmarks still work) and
      // the alias below loads the same component.
      {
        path: 'feature-flags',
        canActivate: [
          featureFlagsUiGuard,
          superAdminPathRewriteGuard('/super-admin/feature-flags'),
          RoleGuard,
        ],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () =>
          import('./feature-flags/feature-flags').then((m) => m.FeatureFlagsComponent),
      },

      // Platform Analytics
      // MVP-5b: legacy /analytics is superseded by /super-admin/analytics
      // for SUPER_ADMIN. Same rewrite + alias pattern as /feature-flags.
      {
        path: 'analytics',
        canActivate: [superAdminPathRewriteGuard('/super-admin/analytics'), RoleGuard],
        data: { roles: ['ROLE_SUPER_ADMIN'] },
        loadComponent: () => import('./analytics/analytics').then((m) => m.AnalyticsComponent),
      },

      // Digital Signatures
      {
        path: 'digital-signatures',
        canActivate: [RoleGuard, hospitalScopeFromUrlGuard],
        data: {
          roles: ['ROLE_DOCTOR', 'ROLE_HOSPITAL_ADMIN', 'ROLE_SUPER_ADMIN'],
          requiresHospitalScope: true,
          supportsGlobalHospitalView: true,
        },
        loadComponent: () =>
          import('./digital-signatures/digital-signatures').then(
            (m) => m.DigitalSignaturesComponent,
          ),
      },

      // Error pages inside shell
      {
        path: 'error/403',
        loadComponent: () => import('./errors/error-403').then((m) => m.Error403Component),
      },
      {
        path: 'error/404',
        loadComponent: () => import('./errors/error-404').then((m) => m.Error404Component),
      },
    ],
  },

  // Catch-all. QA D2802 (r65): signed in, an unknown address opens the « page
  // introuvable » page inside the shell. QA D6402 (r94): signed out, the public
  // « page introuvable » page opens at that address (it used to go to /login without a
  // word), with a link to the sign-in page and no return address:
  // errors/unknown-address.guard.ts.
  {
    path: '**',
    canActivate: [unknownAddressGuard],
    loadComponent: () => import('./errors/public-not-found').then((m) => m.PublicNotFoundComponent),
  },
];
