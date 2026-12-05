# e-Keneya threat model

Status: living document. First version 2026-12-05. Review it at least once a
year, and whenever a new trust boundary appears (a new external integration, a
new data store, a new client app or a new hosting provider).

Method: a data-flow diagram (DFD) of the deployed system, then STRIDE
(Spoofing, Tampering, Repudiation, Information disclosure, Denial of service,
Elevation of privilege) per trust boundary. This document records the threats
and the controls that answer them. Open risks, their owners and their
treatment are tracked in the risk register, which is kept outside this public
repository.

## 1. Scope

In scope: the hospital portal (Angular), the API (`hospital-core`, Spring
Boot), the identity server (Keycloak), the two PostgreSQL databases, Redis,
the upload malware scanner (ClamAV), object storage (Cloudflare R2), the two
patient mobile apps, observability (Grafana Cloud), and the external messaging
and integration channels (e-mail relay, SMS gateways, partner pharmacy SMS
replies, HL7 v2 over MLLP, FHIR R4 / SMART on FHIR, outbound webhooks).

Out of scope: the hosting providers' own infrastructure (covered by their
attestations, see `docs/compliance/phi-inventory.md`), hospital workstations
and networks, and the users' phones.

## 2. Data-flow diagram

```mermaid
flowchart LR
  subgraph Internet["Internet (untrusted)"]
    Staff["Staff browser"]
    Patient["Patient apps (Android / iOS)"]
    Partner["SMS gateway (partner pharmacy replies)"]
    Ext["FHIR / SMART clients, webhook receivers"]
  end

  subgraph Edge["Edge (Cloudflare)"]
    CF["TLS termination, WAF, DDoS protection"]
  end

  subgraph Railway["Hosting (Railway, private network)"]
    Portal["Portal (nginx + Angular)"]
    API["API (hospital-core)"]
    KC["Identity server (Keycloak)"]
    DB[("Application PostgreSQL")]
    KCDB[("Keycloak PostgreSQL")]
    Redis[("Redis: sessions, revocation, rate limits")]
    AV["ClamAV (upload scanning)"]
  end

  subgraph Providers["Third-party processors"]
    R2[("Cloudflare R2: uploads, backups")]
    Graf["Grafana Cloud: metrics, traces, front-end telemetry"]
    Mail["SMTP relay"]
    SMS["SMS gateways"]
  end

  Staff -->|HTTPS| CF
  Patient -->|HTTPS| CF
  Partner -->|HTTPS, signed body| CF
  Ext -->|HTTPS| CF
  CF --> Portal
  CF --> API
  Portal -->|private network| API
  API --> DB
  API --> Redis
  API --> AV
  KC --> KCDB
  API -->|HTTPS| R2
  API -->|HTTPS| Graf
  Staff -.->|HTTPS, scrubbed telemetry| Graf
  API -->|SMTP + STARTTLS| Mail
  API -->|HTTPS| SMS
  API -->|HTTPS, signed| Ext
```

Trust boundaries:

| # | Boundary | Crossed by |
|---|---|---|
| TB1 | Internet → edge | every client request |
| TB2 | Edge → hosting | portal and API traffic |
| TB3 | API → data stores | SQL, Redis, ClamAV over the private network |
| TB4 | API → third-party processors | uploads, telemetry, mail, SMS |
| TB5 | External system → API (machine to machine) | partner SMS replies, HL7 MLLP, FHIR / SMART, inbound integrations |
| TB6 | Tenant ↔ tenant (logical) | every query: one hospital must never read another's data |

## 3. Assets

| Asset | Where | Why it matters |
|---|---|---|
| Patient health information (PHI): identity, encounters, notes, results, prescriptions, images | application DB, R2 | confidentiality and integrity of care; legal duty (Burkina Faso law on personal data) |
| Credentials and second factors | application DB (hashes, encrypted TOTP secrets), Keycloak DB | account takeover |
| Session and refresh tokens | clients, Redis | impersonation |
| Signing and encryption keys | hosting variables | see `key-management.md` |
| Audit trail | application DB | accountability, non-repudiation |
| Availability of the service | all | care cannot wait |

## 4. STRIDE by boundary

### TB1 / TB2: Internet → edge → hosting

| Threat | Category | Controls |
|---|---|---|
| Credential stuffing, password guessing | S | rate limits and lockout on sign-in, MFA mandatory for privileged roles, generic error messages |
| Session theft | S, I | HTTPS only with HSTS, short access tokens, refresh rotation, idle and absolute session limits, server-side revocation in Redis |
| Cross-site scripting, clickjacking | T, E | strict Content-Security-Policy with hashed inline scripts, `frame-ancestors 'none'`, Angular output encoding |
| Cross-site request forgery | T | CSRF token (double-submit cookie) on cookie-authenticated requests; the refresh cookie is HttpOnly; bearer tokens travel in headers |
| Downgrade or interception in transit | I | TLS at the edge and at the origin; minimum protocol version is set on the edge zone |
| Volumetric or application-level denial of service | D | edge DDoS protection, per-client rate limits, bounded request sizes |
| Exposed developer tooling | I | API documentation and Swagger UI disabled in production; actuator limited to health, info and metrics, details only for super-admins |

### TB3: API → data stores

| Threat | Category | Controls |
|---|---|---|
| Interception between services | I | services talk over the host's private network; data-store passwords are per environment |
| SQL injection | T, I | JPA / parameterised queries only; no string-built SQL from user input |
| Over-privileged database account | E | the application runs as a non-DDL user; migrations run under a separate account |
| Theft of disks or backups | I | encryption at rest by the host (evidence in the compliance file); field-level encryption for the most sensitive columns |
| Data loss | D | point-in-time recovery and daily volume backups, an immutable copy of uploads, restore drills (`docs/runbooks/disaster-recovery.md`) |

### TB4: API → third-party processors

| Threat | Category | Controls |
|---|---|---|
| PHI leaking into telemetry | I | logs and traces avoid PHI; front-end telemetry is scrubbed before sending |
| PHI leaking into SMS or e-mail | I | message disclosure inventory (`message-disclosure-inventory.md`); sensitive items never sent by SMS |
| Interception of mail | I | mail is submitted with STARTTLS required and the relay's certificate checked |
| Malicious upload | T, E | every upload is scanned before it is stored; content types are checked |
| Processor compromise | I | least-privilege, per-bucket credentials; processors listed in the PHI inventory |

### TB5: external systems → API

| Threat | Category | Controls |
|---|---|---|
| Forged partner pharmacy reply | S, T | body signed with HMAC-SHA256 and a timestamp; a replayed request is refused; the sender number must match the pharmacy; fail-closed when no secret is configured |
| Forged or replayed HL7 message | S, T | MLLP listener off by default; when enabled, sender allowlist and message-id de-duplication |
| Abuse of FHIR / SMART access | E, I | scoped tokens, the same tenant and role checks as the portal |
| Outbound webhook spoofing (towards receivers) | S | every delivery signed (`WebhookSigner`), receivers check the timestamp |

### TB6: tenant ↔ tenant

| Threat | Category | Controls |
|---|---|---|
| Reading another hospital's records | I, E | hospital context resolved server-side from the signed session (`tenant-resolution.md`); repository-level scoping; guard tests over the code base |
| Privileged support access misused | E, R | support impersonation is limited to platform administrators, needs a stated reason, and is audited |

### Cross-cutting: repudiation

| Threat | Category | Controls |
|---|---|---|
| A user denies a clinical or financial action | R | write actions are audited with actor, hospital, assignment and time; the audit service writes in its own transaction so an audit row survives a failed business transaction |

## 5. Assumptions

- The hosting providers meet their published security commitments (SOC 2 Type II
  or equivalent); their reports are obtained on request and filed privately.
- Hospital staff devices are managed by the hospital.
- Clinical rules are signed off by named clinicians before use with real
  patients (`docs/qa/regles-cliniques-provisoires.md`).

## 6. Maintenance

- Owner: the platform owner. Reviewer: the security lead.
- Update this document in the same pull request as any change that adds a
  boundary in section 2.
- Open risks found while reviewing go to the private risk register, not here.
