/** Mirrors WatchOverviewDTO / WatchFindingDTO (GET /super-admin/watch). */
export type WatchAgentName =
  'PHARMACY' | 'BILLING' | 'PRESCRIBING' | 'LAB' | 'STAYS' | 'BLOOD_BANK' | 'SIGN_IN' | 'MESSAGES';
export type WatchFunctionName =
  | 'DISPENSING'
  | 'STOCK'
  | 'PHARMACY_SALES'
  | 'INVOICES'
  | 'CASH_DESK'
  | 'INSURER_CLAIMS'
  | 'PRESCRIPTIONS'
  | 'REFILLS'
  | 'MEDICINE_CHECKS'
  | 'LAB_ORDERS'
  | 'LAB_RESULTS'
  | 'LAB_BENCH'
  | 'ADMISSIONS'
  | 'DISCHARGES'
  | 'TRANSFERS'
  | 'BLOOD_STOCK'
  | 'BLOOD_REQUESTS'
  | 'TRANSFUSIONS'
  | 'SIGNING_IN'
  | 'SECOND_STEP'
  | 'ACCOUNT_ACCESS';
export type WatchState = 'WORKING' | 'CHECKING' | 'ISSUE' | 'NOT_USED';
export type WatchSeverity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';
export type WatchFindingStatus = 'REPORTED' | 'CHECKING' | 'CONFIRMED' | 'DISMISSED' | 'RESOLVED';
export type WatchRule =
  | 'SERVER_ERROR'
  | 'DATABASE_REFUSAL'
  | 'SLOW_RESPONSE'
  | 'DISPENSE_WITHOUT_STOCK_MOVEMENT'
  | 'DUPLICATE_PAYMENT'
  | 'CHECK_FAILED'
  | 'SIGNED_WITHOUT_SIGNATURE'
  | 'CRITICAL_RESULT_WITHOUT_ALERT'
  | 'CLOSED_STAY_HOLDS_BED'
  | 'TRANSFUSION_WITHOUT_SAFEGUARD'
  | 'LOCKOUT_BURST';

export interface WatchFunctionState {
  agent: WatchAgentName;
  function: WatchFunctionName;
  state: WatchState;
  usesToday: number;
}

export interface WatchFinding {
  id: string;
  findingNumber: number | null;
  agent: WatchAgentName;
  function: WatchFunctionName;
  rule: WatchRule;
  severity: WatchSeverity;
  status: WatchFindingStatus;
  httpMethod: string | null;
  route: string | null;
  responseCode: number | null;
  referenceId: string | null;
  occurrences: number;
  checks: number;
  firstSeenAt: string;
  lastSeenAt: string;
  decidedAt: string | null;
  fixedInPullRequest: number | null;
}

/**
 * The name of a WatchDataCheck on the server: a rule the saved records must always keep. Any name, so a check added on
 * the server needs no change here: only its sentence under WATCH.DATA_CHECK, which the server's guard test requires.
 */
export type WatchDataCheckName = string;
/**
 * NOT_RUN, FAILED and OFF all mean that nothing is known of the records: never shown as « nothing found ». OFF is a
 * check of something that is switched off on this server, which is why it is not read. NOTED is what an information
 * check lists: records that are not wrong, shown with their ids and never counted as wrong.
 */
export type WatchDataCheckStateName = 'NOT_RUN' | 'FAILED' | 'OFF' | 'CLEAN' | 'FOUND' | 'NOTED';

/** The records of one hospital that break a rule: ids only. */
export interface WatchDataCheckHospital {
  hospitalId: string | null;
  count: number;
  recordIds: string[];
}

/** Mirrors WatchDataCheckDTO. */
export interface WatchDataCheckState {
  check: WatchDataCheckName;
  agent: WatchAgentName;
  state: WatchDataCheckStateName;
  ranAt: string | null;
  /** As many as are listed: 50 at most. With `more`, there are others. */
  found: number;
  more: boolean;
  hospitals: WatchDataCheckHospital[];
}

export interface WatchOverview {
  enabled: boolean;
  since: string | null;
  functions: WatchFunctionState[];
  findings: WatchFinding[];
  /** Absent from a server that predates the data checks. */
  dataChecks?: WatchDataCheckState[];
}
