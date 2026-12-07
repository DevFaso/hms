/** The tabs of the patient record (PatientDetailComponent). */
export type PatientRecordTab =
  | 'overview'
  | 'administration'
  | 'medical'
  | 'chart'
  | 'chart-review'
  | 'coverage'
  | 'med-history'
  | 'vitals'
  | 'growth'
  | 'fluid-balance'
  | 'micro'
  | 'encounters'
  | 'appointments'
  | 'directives'
  | 'documents'
  | 'nursing-notes';

/** Where a record tab's entries are created, and by whom. */
export interface RecordTabCreate {
  /**
   * The active roles offered the create action in the tab: the server's create gate
   * (its @PreAuthorize), minus a role the portal form is not open to (said in `note`).
   */
  roles: readonly string[];
  /** The `data-testid` of the create button or link, rendered in the tab. */
  testId: string;
  /** Why a role the server admits is not in `roles`, when one is left out. */
  note?: string;
}

/**
 * QA D6008: every record tab that lists entries a care role writes offers that
 * role the create action in the tab itself. The vitals and care-notes tabs said
 * « none recorded » with no way to record one, while Intake/Output and
 * Directives had theirs, so the nurse had to leave the record to find the form.
 *
 * Every tab is declared (the Record type makes a new tab a compile error until
 * it is): `null` when the tab lists nothing a role creates there, with the
 * reason. `record-tab-create.spec.ts` renders each declared tab for each role
 * and fails when the create action is missing.
 */
export const RECORD_TAB_CREATE: Record<PatientRecordTab, RecordTabCreate | null> = {
  vitals: {
    // POST /nurse/patients/{id}/vitals and /patients/{id}/vitals: NURSE, MIDWIFE, DOCTOR (own role).
    roles: ['ROLE_NURSE', 'ROLE_MIDWIFE'],
    testId: 'record-vitals',
    note:
      'The vitals form is the nurse station one (route open to nurses and midwives); ' +
      'a doctor records vitals at triage or in the encounter, not from this tab.',
  },
  'nursing-notes': {
    // POST /nurse/patients/{id}/care-note: NURSE, MIDWIFE, DOCTOR (own role).
    roles: ['ROLE_NURSE', 'ROLE_MIDWIFE'],
    testId: 'record-care-note',
    note: 'The care-note form is the nurse station one (route open to nurses and midwives).',
  },
  'fluid-balance': {
    // POST /patients/{id}/intake-output: NURSE, MIDWIFE, DOCTOR (own role).
    roles: ['ROLE_NURSE', 'ROLE_MIDWIFE', 'ROLE_DOCTOR'],
    testId: 'record-entry',
  },
  directives: {
    // POST /advance-directives/patient/{id}: DOCTOR, NURSE, MIDWIFE (own role).
    roles: ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_MIDWIFE'],
    testId: 'directive-add',
  },
  // Summary and administrative views: no list of care entries created here.
  overview: null,
  administration: null,
  // The medical tab's own sections (allergies, problems, immunizations) carry their edit
  // actions inside MedicalHistoryTabComponent, gated per section.
  medical: null,
  'med-history': null,
  // Read views assembled from other records.
  chart: null,
  'chart-review': null,
  // Computed from the weights and heights recorded with the vitals.
  growth: null,
  // Cultures are resulted in the laboratory module, not from the record.
  micro: null,
  // Opened from the encounter and appointment screens (their own forms and rules).
  encounters: null,
  appointments: null,
  // Uploads and coverage have their own gated actions in their components.
  documents: null,
  coverage: null,
};

/** The query the nurse station reads to open a form for one patient, then come back. */
export type NurseStationRecordAction = 'vitals' | 'care-note';
