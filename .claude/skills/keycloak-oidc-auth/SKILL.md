---
name: keycloak-oidc-auth
description: Use when touching authentication (JwtTokenProvider, KeycloakHospitalContextFilter, OIDC resource server, MFA enrollment, idle-session tracking, RS256 signing) or operating on the Keycloak realm config (env-sync, partial-import, KC-4 user migration, Phase C cutover). Triggers on changes under security.auth, security.oidc, controller/AuthController, keycloak/, or scripts/keycloak*.
---

# Keycloak OIDC + auth

HMS auth is in the middle of a multi-phase migration from
self-issued JWTs to Keycloak-issued OIDC tokens. The current Phase 6
posture: RS256-signed internal JWTs AND Keycloak OIDC both work; Phase
C cutover (row 8) flips `OIDC_REQUIRED=true` to disable the legacy
issuer.

## Two token paths today

When `app.auth.oidc.issuer-uri` is set (e.g.
`https://keycloak.example.com/realms/hms`), HMS accepts BOTH:

- **Internal JWTs** (no `iss` claim) → `JwtAuthenticationFilter` →
  `JwtTokenProvider` validates.
- **Keycloak-issued JWTs** (`iss` matches `issuer-uri`) →
  `IssuerAwareBearerTokenResolver` routes to Spring Security's
  oauth2-resource-server stack.

`OIDC_AUDIENCE` (optional) enables strict `aud` claim validation.

`app.auth.oidc.required` (env `OIDC_REQUIRED`, default `false`) is the
soak flag for Phase C cutover. When `true`, the legacy issuer
endpoints (`POST /api/auth/login`, `POST /api/auth/token/refresh`) are
disabled — already-issued internal tokens validate until they expire.
Once Grafana confirms zero legacy traffic, Phase 7 removes the issuer
entirely.

## RS256 signing (Phase 6)

`JWT_PRIVATE_KEY` + `JWT_PUBLIC_KEY` (PEM) enable RS256. When unset,
the app falls back to HMAC-SHA256 with `JWT_SECRET`. **Production
must run RS256** — verified at startup by `JwtSecretValidator`. Key
rotation: `JWT_PREVIOUS_PUBLIC_KEY` accepts old-key signatures during
the overlap window.

Token TTL:

- Access token: `JWT_ACCESS_MS=900000` (15 min).
- Refresh token: `JWT_REFRESH_MS=172800000` (48 h).
- Refresh delivered as `HttpOnly` cookie with
  `app.auth.refresh-cookie.same-site=Strict`,
  `app.auth.refresh-cookie.secure=true` (only `false` for plain-HTTP
  local dev).

## MFA enforcement

`app.mfa.required-roles` controls which roles MUST enroll TOTP:

```
ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_DOCTOR, ROLE_PHARMACIST, ROLE_FINANCE, ROLE_PROVIDER_ADMIN
```

Override via `MFA_REQUIRED_ROLES` env (prod does: any role added to the
default must be added to the prod env var too).

**Provider users (external pharmacies and labs, AC-13)** are gated on live
assignments, not on that list, by `security/provider/ProviderMfaGate`: the
proof is `otp` in the token's `amr` claim on BOTH paths. Keycloak emits it
through the `amr` mapper on `hms-profile` and the Authenticator References of
the `hms browser` flow; the legacy issuer stamps `amr: ["pwd","otp"]` only on
the tokens `POST /auth/mfa/verify` mints (and on an impersonation token after
a TOTP step-up), with `otp_at`, the time of the code; a refresh carries both
unchanged, and the proof lapses 48 h after `otp_at`
(`app.mfa.second-factor-max-age-seconds`, = the realm's Authenticator
Reference max age), so both paths re-challenge on the same clock. Without it, the session bootstrap
reports `mfaEnrollmentRequired` and the confinement filter answers 403
`mfa.enrollment.required` outside the sign-in and MFA enrolment handlers
(`CommonProviderConfinement.SECOND_FACTOR_EXEMPT_RULES`; the rest of `/auth`,
the ws ticket included, needs the factor). Never mint a token with a
second-factor time on any other path.

**A session's roles are fixed at sign-in.** A sign-in path mints only from a
`SessionRoles.Granted` set: `SessionRoles.atSignIn` (the password login, the
only caller) or `SessionRoles.stillHeld(carried, held)` (MFA verify, refresh:
the roles the challenge / refresh token carries, less any removed since, never
one the account gained). An empty set opens no session (login and MFA verify:
403 `auth.login.noActiveRole`; refresh: 401, cookie cleared), and
`JwtTokenProvider` mints exactly the descriptor's roles (no assignment lookup).
A refresh whose roles, widened by `RoleExpansion` (SURGEON/PHYSICIAN count as
DOCTOR), hit `app.mfa.required-roles` (or a provider user's) needs a current
second factor in the refresh token. `app.auth.refresh-not-before`
(`AUTH_REFRESH_NOT_BEFORE`, ISO instant) refuses every older refresh token.
`SessionRoleScopeGuardTest` holds all of this.
What describes or extends a session describes the SESSION, never the account:
the session bootstrap's roles and flags come from the session's rows, its
`staffId` / `staffRoleCode` (and the sign-in answer's staff id) only through
`SessionStaffRecord`; a ws-ticket carries the session's roles and the hospital
the issuing request acts at (`WsTicketService.Session`), and the socket acts
through those roles at that hospital (`WsTicketScope`); a support session is
minted with ONE role of the target, chosen as at sign-in
(`GET /super-admin/impersonation/roles`, the start request's `role`).
`SessionDescriptorGuardTest` holds this.
`app.auth.session-max-lifetime` (`AUTH_SESSION_MAX_LIFETIME`, `PT12H`) ends a
session that long after sign-in; a session whose role set is exactly
`ROLE_PATIENT` uses `app.auth.patient-session-max-lifetime`
(`AUTH_PATIENT_SESSION_MAX_LIFETIME`, `P30D`). The refresh token carries
`auth_time` on (a token without it counts from its `iat`).
`SessionLifetime.live` takes only the `Presented` session
`JwtTokenProvider.presentedSession` reads from a verified token, and yields
the `Live` the continuing refresh mint needs (`SessionLifetimeGuardTest`).
Login and refresh answers carry `sessionEndsAt` (epoch ms).
A refresh token used again after the 30 s grace ends its whole session (`sid`).

Enrollment lives on
`UserMfaEnrollment` (TOTP secret encrypted via `TotpSecretEncryptor` —
different converter from `EncryptedStringConverter`). Backup-code use
emits `AuditEventType.MFA_BACKUP_USED`.

## Idle session tracking (row 7, shipped)

`app.auth.idle-tracking.enabled` (env `AUTH_IDLE_TRACKING_ENABLED`) +
`app.auth.idle-window=PT15M` reject requests after 15 min idle by
checking last-activity in Redis. `app.auth.idle-tracking.fail-open`
(default `true`) controls behaviour when Redis is unavailable —
**fail-open in dev, fail-closed in prod** is the recommended
deployment posture. Machine-role bypass:
`app.auth.idle-tracking.machine-roles` (FHIR / HL7 / CDS / DHIS2 /
partner-webhook service users).

## Hospital context resolution

Both filters build `HospitalContextHolder` from the SAME live
computation, `ActingScopeResolver.liveContext` (the caller's active
assignments), then apply `X-Hospital-Id` (refused with 403 when the
caller may not name it), the tenant lifecycle gate (423) and the
super-admin authority reconciliation (`SuperAdminAuthorities`: a
`ROLE_SUPER_ADMIN` the assignment table does not back is dropped with
what it inherited). The token's `hospital_id`, `role_assignments`,
`primaryHospitalId` and `isSuperAdmin` claims are UI hints at most.

On Keycloak the local account is the `appUserId` claim (mapped from the
`app_user_id` attribute) and nothing else; the account must carry the
token's username or email. A token without it gets no hospital scope
(`NO_LOCAL_USER`). Run `npm run backfill:app-user-id -- --check` in
`scripts/keycloak-migration` before any deploy that relies on it.
**Worker threads (MLLP, schedulers, Kafka consumers) have no filter** —
they must resolve the hospital from the message envelope and set the
context explicitly if they need tenant-scoped repository finds.

## Env-sync discipline

The Keycloak realm config drifts across `dev` / `prod` if the
discipline isn't enforced. Three load-bearing artefacts:

- `keycloak/realm-export.json` — the canonical export, source of truth
  for client redirect URIs + web origins.
- `scripts/keycloak/env-sync-verify.sh` — repo-wide checks R1-R4
  (branch divergence, redirect-URI coverage, frontend env-file
  consistency) + per-env public P1-P4 + authenticated A1-A3 (live
  realm clients diff, role count, dev.* policy compliance).
- `docs/runbooks/keycloak-env-sync-audit-2026-05-12.md` +
  `keycloak-env-sync-remediation.md` — the operational playbook.

Run the verify script before touching any realm config:

```bash
./scripts/keycloak/env-sync-verify.sh --full --env=dev
```

## Dev user policy

`keycloak/README.md` per-env policy table:

- `dev.admin` — forbidden on all hosted environments. Super-admin
  bootstraps via repo-published password against `master` realm only.
- `dev.doctor` + `dev.patient` — allowed on hosted dev only as test
  fixtures. Machine-enforced via `env-sync-verify.sh` A3 check.

## KC-4 user migration

Pre-shipped runbooks for migrating HMS DB users into the Keycloak
realm:

- `scripts/keycloak-migration/` — Python migration tooling
- `docs/runbooks/keycloak-migration-runbook.md` — full procedure
- `docs/runbooks/keycloak-cutover-runbook.md` — production cutover
- `docs/runbooks/keycloak-cutover-sequence.md` — conductor playbook
  chaining row 18 → 19 → 8(dev soak) → 8(prod) with soak gates
  (rolled out on PR #352; the former uat environment was retired
  2026-08 — dev is now the soak surface).

The hosted-env (row 18) and prod (row 19) migrations are still pending;
they require real-env access and a documented soak window.

## Preflight harness (`scripts/keycloak/preflight.sh`)

Wraps every precondition in the migration + cutover runbooks into
a single command. **Required env vars** (the script fails fast
without them):

- `HMS_KC_ENV` — `dev` / `prod`
- `OIDC_ISSUER_URI` — e.g. `https://keycloak.dev.example.com/realms/hms`

Optional:

- `HMS_KC_ADMIN_TOKEN` — fires the A1-A3 authenticated checks
  via `env-sync-verify.sh --full`.
- `HMS_BACKEND_BASE_URL` — fires the actuator-health probe.
- `HMS_KC_SMOKE_INBOX_USER` — placeholder for the IMAP roundtrip
  (manual today).

Runbooks must include both required vars on the example
invocation:

```bash
HMS_KC_ENV=dev \
OIDC_ISSUER_URI=https://keycloak.dev.example.com/realms/hms \
  ./scripts/keycloak/preflight.sh
```

Caught on `docs/runbooks/keycloak-cutover-sequence.md` in PR #352
review.

## Backend context-path: `/api/`

`server.servlet.context-path=/api` is set application-wide. Every
backend URL — including actuator endpoints — sits under
`/api/...`:

- Health probe: `${HMS_BACKEND_BASE_URL}/api/actuator/health`
  (NOT `/actuator/health`)
- Auth endpoints: `/api/auth/login`, `/api/auth/token/refresh`
- FHIR: `/api/fhir/*`
- Super-admin: `/api/super-admin/*`

Smoke scripts and preflight harnesses that probe the bare path
get 404 against the documented base URL. Caught on
`scripts/keycloak/preflight.sh` in PR #352 review.

## Reference files

- `hospital-core/src/main/java/com/example/hms/security/JwtTokenProvider.java`
- `hospital-core/src/main/java/com/example/hms/security/auth/`
- `hospital-core/src/main/java/com/example/hms/security/oidc/KeycloakHospitalContextFilter.java`
- `hospital-core/src/main/java/com/example/hms/security/oidc/KeycloakHospitalContextResolver.java`
- `hospital-core/src/main/java/com/example/hms/security/crypto/TotpSecretEncryptor.java`
- `hospital-core/src/main/java/com/example/hms/security/RateLimitFilter.java`
- `hospital-core/src/main/java/com/example/hms/controller/AuthController.java`
- `hospital-core/src/main/java/com/example/hms/bootstrap/JwtSecretValidator.java`
- `keycloak/realm-export.json`
- `keycloak/README.md`
- `scripts/keycloak/env-sync-verify.sh`
- `docs/runbooks/keycloak-cutover-runbook.md`
- `docs/keycloak-implementation-gaps.md` — per-env OIDC_REQUIRED intent table
