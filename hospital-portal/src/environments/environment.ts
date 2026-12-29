import type { EnvironmentName } from './environment-name';

export const environment = {
  production: false,
  // Drives the `app.environment` tag on Faro telemetry. Must NOT be derived from
  // the `production` boolean — UAT can ship as a production-mode Angular build
  // (minified, no source maps) while still wanting the `uat` telemetry tag.
  name: 'local' satisfies EnvironmentName,
  apiUrl: '/api',
  apiBase: '/api',
  gaTrackingId: '',
  // Optional store links for the sign-in page. Both badges always render; a URL turns its badge
  // into a link, otherwise it is a non-link « Bientôt » label.
  appStoreUrl: '',
  playStoreUrl: '',
  // Public support address shown under the sign-in page's brand panel.
  supportEmail: 'support@e-keneya.com',
  // Offline phase 1: the service worker that lets the application open with no network
  // (public/offline-sw.js). Off under `ng serve`: the dev server's files have no content hash, and a worker left by an earlier build is removed.
  offlineShell: false,
  faroCollectorUrl: '',
  // KC-2b: Keycloak / OIDC PKCE login. When enabled, the portal redirects
  // to `oidc.issuer` instead of POSTing to /api/auth/login. Default OFF so
  // local builds keep using the legacy form-based login until a developer
  // opts in by running `docker compose --profile keycloak up`.
  oidc: {
    enabled: false,
    issuer: 'http://localhost:8081/realms/hms',
    clientId: 'hms-portal',
    redirectUri: 'http://localhost:4200/login',
    postLogoutRedirectUri: 'http://localhost:4200/login',
    // No `offline_access` — refresh tokens are intentionally avoided in the
    // SPA. Silent refresh via the OIDC iframe + short-lived access tokens.
    scope: 'openid profile email roles hms-claims',
  },
};
