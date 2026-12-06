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
  'Standard Security Password Policy': 'ADMIN_GOV.DEFAULT_NAME.PASSWORD_POLICY',
  'Basic password requirements for private practice': 'ADMIN_GOV.DEFAULT_NAME.DESC_PASSWORD_POLICY',
  'Default Password Policy': 'ADMIN_GOV.DEFAULT_NAME.PASSWORD_POLICY',
  'Password Minimum Length': 'ADMIN_GOV.DEFAULT_NAME.PASSWORD_MIN_LENGTH',
  'Default Session Management Policy': 'ADMIN_GOV.DEFAULT_NAME.SESSION_MANAGEMENT',
  'Session Timeout': 'ADMIN_GOV.DEFAULT_NAME.SESSION_TIMEOUT',
  'Default Role Management Policy': 'ADMIN_GOV.DEFAULT_NAME.ROLE_MANAGEMENT',
  // QA r82 (« English labels » seen again): the descriptions the platform wrote beside
  // those names, and the rules of the rule-set templates (SecurityRuleGovernanceServiceImpl).
  'Default organization for hospitals without specific organization assignment':
    'ADMIN_GOV.DEFAULT_NAME.DESC_DEFAULT_ORG',
  'Default access control rules for healthcare organizations':
    'ADMIN_GOV.DEFAULT_NAME.DESC_ACCESS_CONTROL',
  'Controls access to patient data based on role':
    'ADMIN_GOV.DEFAULT_NAME.DESC_PATIENT_DATA_ACCESS',
  'Controls access to administrative endpoints':
    'ADMIN_GOV.DEFAULT_NAME.DESC_ADMIN_ENDPOINT_ACCESS',
  'Default data protection and privacy rules': 'ADMIN_GOV.DEFAULT_NAME.DESC_DATA_PROTECTION',
  'Default audit logging requirements': 'ADMIN_GOV.DEFAULT_NAME.DESC_AUDIT_LOGGING',
  'Audit all sensitive medical operations': 'ADMIN_GOV.DEFAULT_NAME.DESC_AUDIT_SENSITIVE',
  'Default password strength requirements': 'ADMIN_GOV.DEFAULT_NAME.DESC_PASSWORD_POLICY',
  'Minimum password length requirement': 'ADMIN_GOV.DEFAULT_NAME.DESC_PASSWORD_MIN_LENGTH',
  'Default session management and timeout rules': 'ADMIN_GOV.DEFAULT_NAME.DESC_SESSION_MANAGEMENT',
  'Session timeout in minutes': 'ADMIN_GOV.DEFAULT_NAME.DESC_SESSION_TIMEOUT',
  'Default role assignment and management rules': 'ADMIN_GOV.DEFAULT_NAME.DESC_ROLE_MANAGEMENT',
  'Role segregation': 'ADMIN_GOV.DEFAULT_NAME.TPL_ROLE_SEGREGATION',
  'Operational least privilege': 'ADMIN_GOV.DEFAULT_NAME.TPL_LEAST_PRIVILEGE',
  'VPN enforced access': 'ADMIN_GOV.DEFAULT_NAME.TPL_VPN',
  'Geo-fenced sessions': 'ADMIN_GOV.DEFAULT_NAME.TPL_GEOFENCE',
  'Device patch compliance': 'ADMIN_GOV.DEFAULT_NAME.TPL_DEVICE_PATCH',
  'Quarantine non-compliant': 'ADMIN_GOV.DEFAULT_NAME.TPL_QUARANTINE',
  'Adaptive MFA': 'ADMIN_GOV.DEFAULT_NAME.TPL_ADAPTIVE_MFA',
  'Credential rotation': 'ADMIN_GOV.DEFAULT_NAME.TPL_CREDENTIAL_ROTATION',
};

/** The translation key of a platform-written name, or null for a name a person typed. */
export function governanceNameKey(name: string | null | undefined): string | null {
  return GOVERNANCE_DEFAULT_NAMES[(name ?? '').trim()] ?? null;
}

/** Whether a person typed this name (shown as typed, with its code) or the platform wrote it. */
export function isPlatformWritten(name: string | null | undefined): boolean {
  return governanceNameKey(name) !== null;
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
