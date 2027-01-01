/**
 * QA D6007, D6300 (r94), class guard: a sidebar entry offered to a role whose page then answers
 * 403 on load. For every sidebar entry of `shell.ts` that names its `roles`, this table lists the
 * requests its page sends on load for every one of those roles (calls the page itself gates on a
 * role check are left out). `NavEntryEndpointRolesGuardTest` (hospital-core) resolves each to the
 * controller method that serves it and fails when its `@PreAuthorize` refuses a role the entry is
 * offered to, or when an entry with `roles` is missing here.
 */
export const NAV_ENTRY_LOAD_ENDPOINTS: Readonly<Record<string, readonly string[]>> = {
  '/patients': ['GET /patients'],
  '/appointments': ['GET /appointments'],
  '/staff': ['GET /staff'],
  '/scheduling': ['GET /staff/scheduling/shifts'],
  '/on-call': ['GET /on-call'],
  '/departments': ['GET /departments'],
  '/encounters': ['GET /encounters'],
  '/admissions': ['GET /admissions'],
  '/bed-board': ['GET /bed-board'],
  '/bed-management': ['GET /wards'],
  '/slot-admin': ['GET /visit-types'],
  '/reports': ['GET /reports'],
  '/unsigned-notes': ['GET /unsigned-notes/overdue'],
  '/morbidity': ['GET /morbidity/top-diagnoses'],
  '/medication-history': [],
  '/procedure-orders': ['GET /procedure-orders/hospital/{}'],
  '/registrations': ['GET /registrations'],
  '/discharge': ['GET /discharge-approvals/hospital/{}'],
  '/patient-education': ['GET /patient-education/resources'],
  '/registries': ['GET /programs/{}/registry', 'GET /programs/{}/registry/counts'],
  '/panels': [],
  '/roi': ['GET /roi-requests'],
  '/maternity': [],
  '/labour-board': ['GET /labor/board'],
  '/prescriptions': ['GET /prescriptions'],
  '/refills': ['GET /refills'],
  '/nurse-station': ['GET /nurse/vitals/due', 'GET /nurse/medications/mar'],
  '/emar': ['GET /nurse/medications/mar'],
  '/ward-stock': ['GET /pharmacy/ward-stock/stores'],
  '/patient-tracker': ['GET /patient-tracker'],
  '/in-basket': ['GET /in-basket', 'GET /in-basket/summary'],
  '/imaging': ['GET /imaging/orders'],
  '/consultations': ['GET /consultations', 'GET /consultations/stats'],
  '/treatment-plans': ['GET /treatment-plans'],
  '/referrals': ['GET /referrals'],
  '/billing': ['POST /billing-invoices/search'],
  '/billing/tarifs': ['GET /billing/price-list'],
  '/billing/organismes': ['GET /billing/payers'],
  '/billing/parts-assureurs': ['GET /billing-invoices/payer-shares', 'GET /billing/payers'],
  '/billing/bordereaux': ['GET /billing-invoices/insurer-claims/batches', 'GET /billing/payers'],
  '/billing/tax-attachment': ['GET /billing/policy'],
  '/lab': ['GET /lab-orders', 'GET /lab-test-definitions'],
  '/lab-results': ['GET /lab-results', 'GET /lab-orders'],
  '/hospitals': ['GET /hospitals'],
  '/admin/integrations/dhis2': ['GET /admin/integrations/dhis2/facility'],
  '/patient-notifications': [
    'GET /patient-notification-deliveries',
    'GET /patient-notification-deliveries/activation-problems',
  ],
  '/urgent-alerts/incidents': ['GET /urgent-alerts/incidents'],
  '/break-glass-review': ['GET /break-glass/audit'],
  '/pharmacy-registry': ['GET /pharmacy-registry'],
  '/pharmacy/controlled-register': ['GET /pharmacy-registry'],
  '/pharmacy/dispensing': ['GET /pharmacy-registry', 'GET /pharmacy/dispense/work-queue'],
  '/pharmacy/stock-routing': ['GET /pharmacy/dispense/work-queue'],
};

/**
 * Entries whose endpoint admits a role at the controller and then narrows it in the service on a
 * fact the token does not carry. The sidebar must ask the server before offering such an entry:
 * route to the code in `shell.ts` that gates it (the Java test checks the code is there).
 */
export const NAV_ENTRY_SERVER_NARROWED: Readonly<Record<string, string>> = {
  // QA D6007: among the doctors, the médecin-chef named by the hospital's escalation ladder only.
  '/urgent-alerts/incidents': 'this.urgentRegister.canRead()',
};
