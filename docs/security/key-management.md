# Key and secret management policy

Status: policy, first version 2026-12-05. Applies to every environment (local,
dev, prod). Procedures that are specific to one key live in the runbooks named
below; this document sets the rules they follow.

## 1. Principles

1. **No secret in the repository.** Keys, passwords and tokens are read from
   environment variables. Production has no fallback value for any of them: the
   application refuses to start when one is missing or too weak
   (`JwtSecretValidator` and the startup guards).
2. **One secret, one purpose, one environment.** A value is never shared between
   dev and prod, nor reused for two purposes (for example signing and
   encryption).
3. **Least exposure.** Secrets are set in the hosting provider's variable store
   only. They are never printed, pasted into tickets, chat, pull requests or
   logs. Scripts read them into the shell from the provider and never echo
   them.
4. **Strong generation.** Symmetric keys are 256-bit random values from a
   cryptographically secure generator, in the format each key expects:
   `APP_ENCRYPTION_KEY` is Base64 (`openssl rand -base64 32`);
   `APP_INDEX_KEY` is Base64 too, and a different value;
   `TOTP_ENCRYPTION_KEY` is 64 hexadecimal characters (`openssl rand -hex 32`),
   and the backend refuses to start with any other format. Passwords
   for services are at least 32 random characters.
5. **Approved algorithms only.** AES-256-GCM for data encryption, HMAC-SHA256
   for signatures, webhook bodies and the blind index of identifiers, HS256 or RS256 for session tokens,
   bcrypt for user passwords, TLS 1.2 or later in transit.
6. **Rotation is planned, tested on dev first, and recorded.**

## 2. Inventory

Variable names only; values live in the hosting provider.

| Key / secret | Variable | Purpose | Rotation trigger | Rotation impact |
|---|---|---|---|---|
| Session token signing key | `JWT_SECRET` (or the RS256 key pair) | signs access and refresh tokens | yearly; on suspected exposure; when a holder leaves | every session ends; users sign in again |
| Field-encryption key | `APP_ENCRYPTION_KEY` | AES-256-GCM encryption of sensitive columns | on suspected exposure; per the key-ring procedure | existing rows must stay readable: rotate only with the key-ring procedure, never by replacing the value |
| TOTP secret encryption key | `TOTP_ENCRYPTION_KEY` | encrypts users' second-factor secrets | on suspected exposure | same rule as the field-encryption key |
| Blind-index key | `APP_INDEX_KEY` (ring: `APP_INDEX_KEYS`, `APP_INDEX_ACTIVE_KEY_ID`) | HMAC-SHA256 of normalised identifiers (e-mail, phone, record and policy numbers): the keyed, one-way index that stands in for an encrypted identifier in lookups and unique constraints. Encrypts nothing. A key of its own: never the field-encryption key, never derived from it; the backend refuses to start when the two are equal | on suspected exposure | lookups and uniqueness depend on it: rotate only with the index-key procedure of the key-rotation runbook (stage, activate, rebuild the index, retire). Lost, nothing is decrypted or lost, but search and sign-in by e-mail or phone stop until the index is rebuilt under a new key |
| Tenant archive key-encryption key | `HMS_TENANT_ARCHIVE_KEK` | wraps the keys of tenant export archives | on suspected exposure | archives made before rotation need the old key |
| Database passwords | `SPRING_DATASOURCE_PASSWORD`, `LIQUIBASE_PASSWORD`, `KC_DB_PASSWORD` | application, migration and identity-server database accounts | yearly; when a holder leaves | short restart |
| Cache password | `REDIS_PASSWORD` | Redis authentication | yearly | sessions held in Redis may end |
| Object storage credentials | `S3_ACCESS_KEY_ID`, `S3_SECRET_ACCESS_KEY` | uploads bucket, scoped to that bucket | yearly | none if the new token is created before the old one is revoked |
| Mail relay credentials | `MAIL_USER`, `MAIL_PASS` | outgoing e-mail | yearly; on provider notice | none |
| SMS gateway credentials | `IKODDI_API_KEY`, `ORANGE_SMS_CLIENT_ID`, `ORANGE_SMS_CLIENT_SECRET` | outgoing SMS | yearly; on provider notice | none |
| Partner webhook secret | `PHARMACY_PARTNER_WEBHOOK_SECRET` | HMAC of inbound partner replies | yearly; when a gateway is replaced | gateways must switch at the same time |
| Outbound webhook secrets | stored per endpoint in the database, shown once | HMAC of outbound deliveries | on receiver request | receiver updates its copy |
| Telemetry tokens | `GRAFANA_OTLP_AUTH_HEADER`, `OTEL_EXPORTER_OTLP_HEADERS` | metrics and traces export | yearly | telemetry gap until updated |
| Identity-server bootstrap admin | `KC_BOOTSTRAP_ADMIN_*` | first sign-in to Keycloak only | after first use | none |
| One-off bootstrap tokens | `PP_BOOTSTRAP_TOKEN` | one-time setup | remove after use | none |

Any new key or secret is added to this table in the pull request that
introduces it.

## 3. Roles

- **Key custodian:** the platform owner. Only the custodian (or a delegate named
  in writing) can read or change production secrets.
- **Second person:** any production rotation of a signing or encryption key is
  announced to a second person beforehand and recorded afterwards.
- Access to the hosting provider's production environment is limited to the
  custodian and requires a second factor on the provider account.

## 4. Rotation procedure (general)

1. Generate the new value on a trusted machine; do not store it in a file that
   is synced or backed up in clear.
2. Rotate on **dev** first and run the affected flows (sign-in, a read of an
   encrypted record, an upload, an SMS or e-mail as relevant).
3. Rotate on prod in a quiet window. For keys that protect stored data, follow
   the key-ring procedure so old data stays readable; never overwrite the value
   in place.
4. Revoke the old credential at the provider once the new one works.
5. Record the rotation: date, key name, who, why, and the check that was run.

## 5. Suspected exposure

Treat it as a security incident (`docs/runbooks/incident-response.md`):
revoke or rotate the exposed secret first, then assess what it protected,
then notify as the incident runbook requires.

## 6. Records

Rotation records and the custodian list are kept outside this public
repository, with the other security records.
