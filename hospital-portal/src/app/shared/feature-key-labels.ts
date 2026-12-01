/**
 * QA D4071 (r81): the platform's feature keys with the name a person reads. One list for the
 * feature-flag console and the subscription plans, so a key reads the same on both. A key the
 * list does not know is shown as it is stored.
 */
export const FEATURE_KEY_CATALOG: Readonly<Record<string, { title: string; description: string }>> =
  {
    'ff.platform.billing': {
      title: 'FLAGS.CATALOG.BILLING_TITLE',
      description: 'FLAGS.CATALOG.BILLING_DESCRIPTION',
    },
    'ff.platform.ehr': {
      title: 'FLAGS.CATALOG.EHR_TITLE',
      description: 'FLAGS.CATALOG.EHR_DESCRIPTION',
    },
    'ff.platform.inventory': {
      title: 'FLAGS.CATALOG.INVENTORY_TITLE',
      description: 'FLAGS.CATALOG.INVENTORY_DESCRIPTION',
    },
    // QA D4700 (r82): the modules a plan sells (PlanModuleCatalogue on the server). Not feature flags.
    admissions: {
      title: 'SUBSCRIPTIONS.MODULE.ADMISSIONS_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.ADMISSIONS_DESCRIPTION',
    },
    billing: {
      title: 'SUBSCRIPTIONS.MODULE.BILLING_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.BILLING_DESCRIPTION',
    },
    'blood-bank': {
      title: 'SUBSCRIPTIONS.MODULE.BLOOD_BANK_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.BLOOD_BANK_DESCRIPTION',
    },
    emergency: {
      title: 'SUBSCRIPTIONS.MODULE.EMERGENCY_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.EMERGENCY_DESCRIPTION',
    },
    imaging: {
      title: 'SUBSCRIPTIONS.MODULE.IMAGING_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.IMAGING_DESCRIPTION',
    },
    lab: {
      title: 'SUBSCRIPTIONS.MODULE.LAB_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.LAB_DESCRIPTION',
    },
    maternity: {
      title: 'SUBSCRIPTIONS.MODULE.MATERNITY_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.MATERNITY_DESCRIPTION',
    },
    microbiology: {
      title: 'SUBSCRIPTIONS.MODULE.MICROBIOLOGY_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.MICROBIOLOGY_DESCRIPTION',
    },
    'patient-portal': {
      title: 'SUBSCRIPTIONS.MODULE.PATIENT_PORTAL_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.PATIENT_PORTAL_DESCRIPTION',
    },
    pharmacy: {
      title: 'SUBSCRIPTIONS.MODULE.PHARMACY_TITLE',
      description: 'SUBSCRIPTIONS.MODULE.PHARMACY_DESCRIPTION',
    },
  };

/** The translation key of a feature key's name, or null when the key has none. */
export function featureKeyTitleKey(key: string | null | undefined): string | null {
  return FEATURE_KEY_CATALOG[(key ?? '').trim().toLowerCase()]?.title ?? null;
}

/** A stored comma-separated key list as trimmed keys, blanks dropped. */
export function splitFeatureKeys(raw: string | null | undefined): string[] {
  return (raw ?? '')
    .split(',')
    .map((key) => key.trim())
    .filter((key) => key.length > 0);
}
