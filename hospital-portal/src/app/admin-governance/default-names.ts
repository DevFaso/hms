import { Pipe, PipeTransform, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

/**
 * QA D4318 (r81): the policies and rules the platform creates for every organization are
 * stored under their English names (« Default Password Policy »), and Gouvernance showed
 * them as stored on a French screen. A name the platform wrote is read in the reader's
 * language; a name a person typed is shown as typed.
 */
export const GOVERNANCE_DEFAULT_NAMES: Readonly<Record<string, string>> = {
  'Default Healthcare Organization': 'ADMIN_GOV.DEFAULT_NAME.DEFAULT_ORG',
  'Default Access Control Policy': 'ADMIN_GOV.DEFAULT_NAME.ACCESS_CONTROL',
  'Patient Data Access Rule': 'ADMIN_GOV.DEFAULT_NAME.PATIENT_DATA_ACCESS',
  'Admin Endpoint Access Rule': 'ADMIN_GOV.DEFAULT_NAME.ADMIN_ENDPOINT_ACCESS',
  'Default Data Protection Policy': 'ADMIN_GOV.DEFAULT_NAME.DATA_PROTECTION',
  'Default Audit Logging Policy': 'ADMIN_GOV.DEFAULT_NAME.AUDIT_LOGGING',
  'Audit Sensitive Operations': 'ADMIN_GOV.DEFAULT_NAME.AUDIT_SENSITIVE',
  'Default Password Policy': 'ADMIN_GOV.DEFAULT_NAME.PASSWORD_POLICY',
  'Password Minimum Length': 'ADMIN_GOV.DEFAULT_NAME.PASSWORD_MIN_LENGTH',
  'Default Session Management Policy': 'ADMIN_GOV.DEFAULT_NAME.SESSION_MANAGEMENT',
  'Session Timeout': 'ADMIN_GOV.DEFAULT_NAME.SESSION_TIMEOUT',
  'Default Role Management Policy': 'ADMIN_GOV.DEFAULT_NAME.ROLE_MANAGEMENT',
};

/**
 * QA D4318 (r82): the descriptions the platform wrote with those policies and rules
 * (« Default access control rules for healthcare organizations ») are read the same way.
 */
export const GOVERNANCE_DEFAULT_DESCRIPTIONS: Readonly<Record<string, string>> = {
  'Default organization for hospitals without specific organization assignment':
    'ADMIN_GOV.DEFAULT_DESCRIPTION.DEFAULT_ORG',
  'Default access control rules for healthcare organizations':
    'ADMIN_GOV.DEFAULT_DESCRIPTION.ACCESS_CONTROL',
  'Controls access to patient data based on role':
    'ADMIN_GOV.DEFAULT_DESCRIPTION.PATIENT_DATA_ACCESS',
  'Controls access to administrative endpoints':
    'ADMIN_GOV.DEFAULT_DESCRIPTION.ADMIN_ENDPOINT_ACCESS',
  'Default data protection and privacy rules': 'ADMIN_GOV.DEFAULT_DESCRIPTION.DATA_PROTECTION',
  'Default audit logging requirements': 'ADMIN_GOV.DEFAULT_DESCRIPTION.AUDIT_LOGGING',
  'Audit all sensitive medical operations': 'ADMIN_GOV.DEFAULT_DESCRIPTION.AUDIT_SENSITIVE',
  'Default password strength requirements': 'ADMIN_GOV.DEFAULT_DESCRIPTION.PASSWORD_POLICY',
  'Minimum password length requirement': 'ADMIN_GOV.DEFAULT_DESCRIPTION.PASSWORD_MIN_LENGTH',
  'Default session management and timeout rules':
    'ADMIN_GOV.DEFAULT_DESCRIPTION.SESSION_MANAGEMENT',
  'Session timeout in minutes': 'ADMIN_GOV.DEFAULT_DESCRIPTION.SESSION_TIMEOUT',
  'Default role assignment and management rules': 'ADMIN_GOV.DEFAULT_DESCRIPTION.ROLE_MANAGEMENT',
};

/**
 * QA D4318 (r82): the codes the platform gave those policies and rules. They are for the
 * system (« DEFAULT_ACCESS_CONTROL »); the screen names the policy in words instead.
 */
export const GOVERNANCE_DEFAULT_CODES: ReadonlySet<string> = new Set([
  'DEFAULT_ACCESS_CONTROL',
  'DEFAULT_DATA_PROTECTION',
  'DEFAULT_AUDIT_LOGGING',
  'DEFAULT_PASSWORD_POLICY',
  'DEFAULT_SESSION_MANAGEMENT',
  'DEFAULT_ROLE_MANAGEMENT',
  'PATIENT_DATA_ACCESS_RULE',
  'ADMIN_ENDPOINT_ACCESS_RULE',
  'AUDIT_SENSITIVE_OPERATIONS_RULE',
  'PASSWORD_MIN_LENGTH_RULE',
  'SESSION_TIMEOUT_RULE',
]);

/** True for a code the platform wrote, which the screen does not show. */
export function isPlatformGovernanceCode(code: string | null | undefined): boolean {
  return GOVERNANCE_DEFAULT_CODES.has((code ?? '').trim().toUpperCase());
}

/** The translation key of a platform-written name or description, or null for text a person typed. */
export function governanceNameKey(name: string | null | undefined): string | null {
  const text = (name ?? '').trim();
  return GOVERNANCE_DEFAULT_NAMES[text] ?? GOVERNANCE_DEFAULT_DESCRIPTIONS[text] ?? null;
}

/** `{{ policy.name | govName }}`. Impure, like the translate pipe: it follows a language switch. */
@Pipe({ name: 'govName', standalone: true, pure: false })
export class GovernanceNamePipe implements PipeTransform {
  private readonly translate = inject(TranslateService);

  transform(name: string | null | undefined): string {
    const key = governanceNameKey(name);
    return key ? this.translate.instant(key) : (name ?? '');
  }
}
