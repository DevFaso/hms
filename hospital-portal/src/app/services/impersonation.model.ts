export interface ImpersonationStartRequest {
  targetUserId: string;
  reason: string;
  /**
   * The ONE role of the target the session acts through, chosen as the
   * target chooses at sign-in (one of `GET /super-admin/impersonation/roles`).
   * Required by the server when the target holds several roles.
   */
  role?: string;
}

/** `GET /super-admin/impersonation/roles`: the roles a support session may act through. */
export interface ImpersonationRolesResponse {
  roles: string[];
}

export interface ImpersonationStartResponse {
  accessToken: string;
  expiresAt: string;
  impersonatorUserId: string;
  impersonatorUsername: string;
  targetUserId: string;
  targetUsername: string;
  /** The target's role the session acts through (absent from an older server). */
  role?: string;
}

export interface ImpersonationActiveResponse {
  impersonating: boolean;
  impersonatorUserId?: string | null;
  impersonatorUsername?: string | null;
  targetUserId?: string | null;
  targetUsername?: string | null;
  /**
   * MVP-4b — backend ISO-8601 expiry timestamp for the active
   * impersonation token. Optional because the legacy /active endpoint
   * returns a boolean-only payload before MVP-4b backend change lands;
   * the frontend keeps the start-time expiry locally if this is null.
   */
  expiresAt?: string | null;
}
