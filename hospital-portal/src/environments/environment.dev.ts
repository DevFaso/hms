import type { EnvironmentName } from './environment-name';

export const environment = {
  production: false,
  name: 'dev' satisfies EnvironmentName,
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
  // (public/offline-sw.js). On for the hosted builds.
  offlineShell: true,
  faroCollectorUrl: '',
  // Hosted dev tier (Railway, served at https://dev.e-keneya.com).
  // Targets the per-env Railway Keycloak provisioned per
  // keycloak/prod/README.md. Local laptop dev (`ng serve`) uses
  // environment.ts which still points at localhost:8081 for the
  // docker-compose Keycloak profile.
  //
  // `enabled` stays false until the hosted-dev cutover (P-2 / Phase 2.8.B
  // in docs/keycloak-implementation-gaps.md). Flip after the realm import
  // includes dev.e-keneya.com redirect URIs and a soak window on dev
  // confirms login + token refresh end to end.
  oidc: {
    enabled: false,
    issuer: 'https://hms-keycloak-dev-dev.up.railway.app/realms/hms',
    clientId: 'hms-portal',
    redirectUri: 'https://dev.e-keneya.com/login',
    postLogoutRedirectUri: 'https://dev.e-keneya.com/login',
    scope: 'openid profile email roles hms-claims',
  },
};
