/**
 * QA D4269: what a patient may do alone on their own portal account, by age, as the server decides it
 * (`portalRights` on GET /me/patient/profile). The server refuses the same actions; this only lets a screen
 * hide or disable them and say why.
 */
export type PortalAgeBand = 'UNDER_13' | 'AGE_13_14' | 'AGE_15_17' | 'ADULT';

export interface PortalRights {
  band: PortalAgeBand;
  grantFamilyAccess: boolean;
  revokeFamilyAccess: boolean;
  closeSharing: boolean;
  reopenSharing: boolean;
  withdrawContactConsent: boolean;
  giveContactConsent: boolean;
  /**
   * QA D6502: any other write on the portal (an appointment, a document, a request, a message, a payment...).
   * False under 15: the account reads the record and manages only its own security and display preferences.
   */
  writeOwnRecord?: boolean;
}

/** Static key maps, not concatenation: the i18n gates scan string literals. */
const NOTICE_KEYS: Readonly<
  Record<'family' | 'sharing', Readonly<Record<PortalAgeBand, string | null>>>
> = {
  family: {
    UNDER_13: 'MINOR_RIGHTS.UNDER_13',
    AGE_13_14: 'MINOR_RIGHTS.AGE_13_14',
    AGE_15_17: 'MINOR_RIGHTS.FAMILY_15_17',
    ADULT: null,
  },
  sharing: {
    UNDER_13: 'MINOR_RIGHTS.UNDER_13',
    AGE_13_14: 'MINOR_RIGHTS.AGE_13_14',
    AGE_15_17: 'MINOR_RIGHTS.SHARING_15_17',
    ADULT: null,
  },
};

/** The explanation a minor reads on a screen, or null for an adult and while the rights are unknown. */
export function minorNoticeKey(
  rights: PortalRights | null | undefined,
  screen: 'family' | 'sharing',
): string | null {
  return rights ? (NOTICE_KEYS[screen][rights.band] ?? null) : null;
}

/**
 * QA D6502 / D6403: the account is read-only (under 15). Read from `writeOwnRecord`, or from the band when an
 * older server does not send it. Unknown rights are not read-only: the server refuses what the age does not allow.
 */
export function isPortalReadOnly(rights: PortalRights | null | undefined): boolean {
  if (!rights) {
    return false;
  }
  if (typeof rights.writeOwnRecord === 'boolean') {
    return !rights.writeOwnRecord;
  }
  return rights.band === 'UNDER_13' || rights.band === 'AGE_13_14';
}

/** The read-only banner shown on every portal page, by band; null when the account is not read-only. */
export function readOnlyBannerKey(rights: PortalRights | null | undefined): string | null {
  if (!isPortalReadOnly(rights)) {
    return null;
  }
  return rights?.band === 'UNDER_13'
    ? 'MINOR_RIGHTS.READ_ONLY_BANNER_UNDER_13'
    : 'MINOR_RIGHTS.READ_ONLY_BANNER';
}
