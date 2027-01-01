// Review of #1729 (F1): the offer to save a blocked PDF lived in a root
// service, outside the router outlet, and survived the sign-out: the next
// person at a shared workstation was offered the previous patient's document
// on the sign-in page.
//
// Class: a root service (`providedIn: 'root'`) keeps patient data (an offer,
// a cache, a last-opened document, a draft, an open question, a message)
// past the end of the session.
//
// Rule: every root service that keeps state (a signal, a BehaviorSubject or
// ReplaySubject, a Map or Set, a reassignable `… | null` or optional field)
// is listed here, once:
//  - PATIENT_DATA: it holds patient data, and subscribes to `sessionEnded$`
//    (AuthService / core/session-end.service.ts) to let it go;
//  - NO_PATIENT_DATA: what it holds, and why that is nothing of a patient, or
//    who clears it at the end of the session.
// A new stateful root service fails the build until it is listed.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';
import {
  raisesIdentityChange,
  statefulRootServices,
  subscribesToSessionEnd,
} from './session-end-reset.mjs';

/** Root services that hold patient data: each must subscribe to sessionEnded$. */
const PATIENT_DATA = {
  'src/app/nurse-station/nurse-station-lists-memory.service.ts#NurseStationListsMemory':
    'the vitals-due list and the patient board as last answered (patient names), for a return with no connection',
  'src/app/shared/blocked-pdf/blocked-pdf.service.ts#BlockedPdfService':
    'the PDF (a prescription, a wristband, an image) the reader may save',
  'src/app/shared/confirm-dialog/confirm.service.ts#ConfirmService':
    'the open question, attached to <body>, which can name a patient',
  'src/app/core/toast.service.ts#ToastService': 'messages that can name a patient',
  'src/app/services/urgent-alerts.service.ts#UrgentAlertsService':
    "the reader's urgent alerts (patient names) and the marks keyed by patient",
  'src/app/urgent-alerts/urgent-register-access.service.ts#UrgentRegisterAccessService':
    'whether this reader may read the register of urgent alerts',
  'src/app/patient-portal/minor-read-only.service.ts#MinorReadOnlyService':
    "a minor patient's own rights in the portal",
  'src/app/pharmacy/queue-claim-coordinator.service.ts#QueueClaimCoordinatorService':
    'the dispensing page on screen, which shows a patient and an order',
  'src/app/offline/offline-vitals-queue.service.ts#OfflineVitalsQueueService':
    'the vital signs entered without a connection that wait on this device (patient names, readings), readable only while their owner is signed in',
  'src/app/offline/offline-capture-key.service.ts#OfflineCaptureKeyService':
    "the signed-in account's key for what the device keeps while it waits",
};

/**
 * Root services that replace the person on screen without a sign-out: each
 * raises SessionEndService.changeIdentity() so the services above let the
 * previous person's data go, and resets itself on sessionEnded$.
 */
const IDENTITY_SOURCES = {
  'src/app/services/impersonation.service.ts#ImpersonationService':
    "a support session: the target account's name and its countdown; start and stop switch the profile",
};

/** Root services that keep state but nothing of a patient: what, and why. */
const NO_PATIENT_DATA = {
  'src/app/maternity/late-answers.ts#MaternityChanges':
    'the maternity views now on screen that listen for a save (functions, removed when their view is destroyed); a save passes through and is not kept',
  'src/app/auth/auth.service.ts#AuthService':
    'the session itself (token, profile): logout() and endLocalSession() raise sessionEnded$ and clear it in clearLocalState()',
  'src/app/core/role-context.service.ts#RoleContextService':
    'the acting roles and hospital ids; AuthService.clearLocalState() calls clearSession()',
  'src/app/auth/oidc-auth.service.ts#OidcAuthService':
    'identity-provider flags (ready, signed in), no record',
  'src/app/core/acting-capabilities.service.ts#ActingCapabilitiesService':
    "the acting user's capabilities, re-read for each scope",
  'src/app/core/api-timeout.service.ts#ApiTimeoutService':
    'which kind of request timed out; AuthService.endSession() resets it',
  'src/app/core/chunk-recovery.service.ts#ChunkRecoveryService':
    "a failed script's URL and the offline flag",
  'src/app/core/connectivity.service.ts#ConnectivityService': 'the network state',
  'src/app/core/enum-label.service.ts#EnumLabelService': 'translated labels of codes',
  'src/app/core/feature-flags.service.ts#FeatureFlagsService': "the deployment's feature flags",
  'src/app/core/hospital-scope-gate.service.ts#HospitalScopeGateService':
    "the route's hospital-scope requirement and the scoped hospital id",
  'src/app/core/idle.service.ts#IdleService': 'the idle lock and its timer',
  'src/app/core/nav-access.service.ts#NavAccessService':
    'the routes the side menu offers; the shell clears it',
  'src/app/core/patient-search-notice.service.ts#PatientSearchNoticeService':
    'two flags on how the server read a search, never the search text',
  'src/app/core/permission.service.ts#PermissionService':
    "the acting user's permissions; the shell clears them",
  'src/app/core/provider-context.service.ts#ProviderContextService':
    "the acting provider's own settings",
  'src/app/pharmacy/offline-dispense-queue.service.ts#OfflineDispenseQueueService':
    'in memory, the number of queued dispenses and the replay in progress; the dispenses themselves are kept in IndexedDB on purpose, so a medication already handed over is not lost at sign-out (owner decision open in #1729)',
  'src/app/reception/empi-status.service.ts#EmpiStatusService': 'whether the EMPI module is on',
  'src/app/services/clinical-rules.service.ts#ClinicalRulesService':
    "the hospital's clinical rule configuration",
  'src/app/services/downtime.service.ts#DowntimeService': 'the planned-downtime status',
  'src/app/services/emergency-broadcast.service.ts#EmergencyBroadcastService':
    'the facility-wide emergency broadcast, the same for every reader; the shell disconnects it',
  'src/app/services/hospital.service.ts#HospitalService':
    "the scope picker's first page of hospitals",
  'src/app/services/notification.service.ts#NotificationService':
    'the socket only: notifications pass through Subjects and are not kept; the shell disconnects it',
  'src/app/services/patient-tracker-ws.service.ts#PatientTrackerWsService':
    'the socket and the hospital id only, reference-counted by the pages that read it',
  'src/app/shared/hospital-day.service.ts#HospitalDayService': "the hospital's current day",
  'src/app/shared/hospital-names/global-view-hospital-names.service.ts#GlobalViewHospitalNamesService':
    'hospital names for the global view',
  'src/app/shared/hospital-time-zone.service.ts#HospitalTimeZoneService':
    "the hospital's time zone",
  'src/app/shared/i18n/boot-first-translate-loader.ts#BootFirstTranslateLoader':
    'translation files being loaded',
  'src/app/shared/local-day.service.ts#LocalDayService': "the browser's current day",
};

test('every stateful root service is listed; each one holding patient data lets it go at the end of the session', () => {
  const seen = new Set();
  const unlisted = [];
  const notSubscribed = [];
  for (const { file, text } of componentSources()) {
    for (const service of statefulRootServices(text)) {
      const key = `${file}#${service.name}`;
      seen.add(key);
      if (key in IDENTITY_SOURCES) {
        // It replaces the profile: it must raise the change for everyone else, and reset itself on sign-out.
        if (
          !raisesIdentityChange(service.body) ||
          !/\bsessionEnded\$\s*\.\s*subscribe\s*\(/.test(service.body)
        )
          notSubscribed.push(`${file}:${service.line} ${service.name} (identity source)`);
      } else if (key in PATIENT_DATA) {
        if (!subscribesToSessionEnd(service.body))
          notSubscribed.push(`${file}:${service.line} ${service.name}`);
      } else if (!(key in NO_PATIENT_DATA)) {
        unlisted.push(`${file}:${service.line} ${service.name} (${service.fields.join(', ')})`);
      }
    }
  }
  assert.deepEqual(
    notSubscribed,
    [],
    'holds patient data: subscribe to identityEnded$ (core/session-end.service.ts) and let it go; an identity source raises changeIdentity()',
  );
  assert.deepEqual(
    unlisted,
    [],
    'a root service that keeps state: if it can hold anything of a patient, add it to PATIENT_DATA and subscribe to sessionEnded$; otherwise add it to NO_PATIENT_DATA with what it holds',
  );
  const stale = [
    ...Object.keys(PATIENT_DATA),
    ...Object.keys(IDENTITY_SOURCES),
    ...Object.keys(NO_PATIENT_DATA),
  ].filter((k) => !seen.has(k));
  assert.deepEqual(stale, [], 'listed but no longer a stateful root service: remove it');
  for (const [key, why] of Object.entries({
    ...PATIENT_DATA,
    ...IDENTITY_SOURCES,
    ...NO_PATIENT_DATA,
  })) {
    assert.ok(why.trim().length >= 10, `${key}: say what it holds`);
  }
});

test('self-test: state is found, a subscription is recognised, comments are not code', () => {
  const service = (body) => `@Injectable({ providedIn: 'root' })\nexport class Offer {\n${body}\n}`;
  const found = (body) => statefulRootServices(service(body)).map((s) => s.fields);

  assert.deepEqual(found('readonly blocked = signal<Pdf | null>(null);'), [['blocked']]);
  assert.deepEqual(found('private readonly cache = new Map<string, Doc>();'), [['cache']]);
  assert.deepEqual(found('private last: Doc | null = null;'), [['last']]);
  assert.deepEqual(found('private draft?: { text: string };'), [['draft']]);
  assert.deepEqual(found('private readonly ended$ = new BehaviorSubject<number>(0);'), [
    ['ended$'],
  ]);
  // Not state: an injected dependency, a constant, a derived value, a method.
  assert.deepEqual(
    found(
      'private readonly http = inject(HttpClient);\nprivate readonly url = "/x";\nreadonly n = computed(() => 1);\nopen(): Doc | null { return null; }',
    ),
    [],
  );
  // Not a root service.
  assert.deepEqual(
    statefulRootServices('@Injectable()\nexport class Local { x = signal(1); }'),
    [],
  );

  const body = (text) => statefulRootServices(service(`readonly x = signal(1);\n${text}`))[0].body;
  assert.ok(
    subscribesToSessionEnd(
      body('constructor() { this.auth.identityEnded$.subscribe(() => this.x.set(0)); }'),
    ),
  );
  assert.ok(
    subscribesToSessionEnd(body('constructor() { this.auth.identityEnded$?.subscribe(() => 0); }')),
  );
  assert.ok(!subscribesToSessionEnd(body('// this.auth.identityEnded$.subscribe(() => 0);')));
  // Review of #1729: the sign-out alone misses a support session switching identity.
  assert.ok(
    !subscribesToSessionEnd(body('constructor() { this.auth.sessionEnded$.subscribe(() => 0); }')),
  );
  assert.ok(raisesIdentityChange(body('stop() { this.sessionEnd.changeIdentity(); }')));
  assert.ok(!raisesIdentityChange(body('// nothing')));
  assert.ok(!subscribesToSessionEnd(body("readonly note = 'identityEnded$.subscribe(';")));
});
