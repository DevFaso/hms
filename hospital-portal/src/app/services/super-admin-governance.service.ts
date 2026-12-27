import { HttpContext, HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_TIMEOUT_PROFILE } from '../core/api-request-timeout';

/*
 * Super-admin governance — /super-admin/users and /super-admin/credentials.
 * Every endpoint is SUPER_ADMIN-only via method @PreAuthorize (no SecurityConfig
 * matcher). Bare DTOs/Lists. The import takes CSV as a JSON string field
 * (csvContent) — not multipart.
 */

/* ── Users ── */

export interface UserBulkImportRequest {
  csvContent: string;
  defaultHospitalId?: string;
  forcePasswordChange?: boolean;
  sendInviteEmails?: boolean;
  delimiter?: string;
}

export interface UserImportResult {
  rowNumber: number;
  identifier?: string;
  success: boolean;
  message?: string;
  userId?: string;
}

export interface UserBulkImportResponse {
  processed: number;
  imported: number;
  failed: number;
  results: UserImportResult[];
}

export interface ForcePasswordResetRequest {
  userIds?: string[];
  emails?: string[];
  usernames?: string[];
  sendEmail?: boolean;
  reason?: string;
}

export interface ResetResult {
  userId?: string;
  email?: string;
  success: boolean;
  message?: string;
}

export interface ForcePasswordResetResponse {
  requested: number;
  succeeded: number;
  results: ResetResult[];
}

/** QA r82 D4710: RESET_PENDING = a password change pending before the rotation date; FORCE_REQUIRED = the rotation date has come. */
export type PasswordRotationStatus = 'HEALTHY' | 'WARNING' | 'RESET_PENDING' | 'FORCE_REQUIRED';

export interface PasswordRotationRow {
  userId: string;
  username?: string;
  email?: string;
  firstName?: string;
  lastName?: string;
  forcePasswordChange: boolean;
  passwordChangedAt?: string;
  rotationDueOn?: string;
  warningStartsOn?: string;
  passwordAgeDays: number;
  daysUntilDue: number;
  status: PasswordRotationStatus;
}

/* ── Credential health ── */

export type MfaMethodType =
  'TOTP' | 'SMS' | 'EMAIL' | 'PUSH' | 'APP_PUSH' | 'SECURITY_KEY' | 'BACKUP_CODE';
export type RecoveryContactType = 'EMAIL' | 'PHONE' | 'SECURITY_KEY' | 'PERSONAL_CONTACT' | 'OTHER';

export interface MfaEnrollment {
  method: MfaMethodType;
  channel?: string;
  enabled: boolean;
  primaryFactor: boolean;
  enrolledAt?: string;
  lastVerifiedAt?: string;
}

export interface RecoveryContact {
  id?: string;
  contactType: RecoveryContactType;
  contactValue: string;
  verified: boolean;
  verifiedAt?: string;
  primaryContact: boolean;
  notes?: string;
}

export interface CredentialHealth {
  userId: string;
  username?: string;
  email?: string;
  active: boolean;
  forcePasswordChange: boolean;
  forceUsernameChange: boolean;
  lastLoginAt?: string;
  mfaEnrolledCount: number;
  verifiedMfaCount: number;
  hasPrimaryMfa: boolean;
  recoveryContactCount: number;
  verifiedRecoveryContacts: number;
  hasPrimaryRecoveryContact: boolean;
  mfaEnrollments: MfaEnrollment[];
  recoveryContacts: RecoveryContact[];
}

@Injectable({ providedIn: 'root' })
export class SuperAdminGovernanceService {
  private readonly http = inject(HttpClient);

  /* ── Users ── */

  importUsers(req: UserBulkImportRequest): Observable<UserBulkImportResponse> {
    return this.http.post<UserBulkImportResponse>('/super-admin/users/import', req, {
      context: new HttpContext().set(API_TIMEOUT_PROFILE, 'upload'),
    });
  }

  forcePasswordReset(req: ForcePasswordResetRequest): Observable<ForcePasswordResetResponse> {
    return this.http.post<ForcePasswordResetResponse>(
      '/super-admin/users/force-password-reset',
      req,
    );
  }

  passwordRotation(): Observable<PasswordRotationRow[]> {
    return this.http.get<PasswordRotationRow[]>('/super-admin/users/password-rotation');
  }

  /* ── Credential health ── */

  credentialHealth(): Observable<CredentialHealth[]> {
    return this.http.get<CredentialHealth[]>('/super-admin/credentials/health');
  }
}
