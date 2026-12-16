// QA Low 2026-12-16 (« Accès au portail patient »): « Renvoyer l'activation » stayed enabled
// during the server's five-minute cooldown, so the desk clicked into a refusal it could not see
// coming. The card now disables the button and counts down. Its cooldown mirrors the server's
// (`DESK_RESEND_COOLDOWN`, itself « as long as the public one », `AuthController.RESEND_COOLDOWN`):
// this guard fails when either side changes alone, and when a desk re-send button of an
// invitation is not disabled while the cooldown runs.
//
// Not instances: the anonymous re-sends (login « Renvoyer l'activation », /verify) answer the same
// whatever the server did (no account enumeration) and take any typed contact, so the page cannot
// know a cooldown runs for that contact.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const portal = fileURLToPath(new URL('../../', import.meta.url));
const core = fileURLToPath(
  new URL('../../../hospital-core/src/main/java/com/example/hms/', import.meta.url),
);
const CARD = `${portal}src/app/patients/portal-activation/patient-portal-activation.component.ts`;

/** Minutes of `NAME = java.time.Duration.ofMinutes(N)` (or `Duration.ofMinutes(N)`) in a Java source. */
export function javaCooldownMinutes(source, name) {
  const m = new RegExp(
    String.raw`\b${name}\s*=\s*(?:java\.time\.)?Duration\.ofMinutes\((\d+)\)`,
  ).exec(source);
  return m ? Number(m[1]) : null;
}

/** Minutes of `export const RESEND_COOLDOWN_MS = N * 60_000` in the card. */
export function portalCooldownMinutes(source) {
  const m = /export const RESEND_COOLDOWN_MS = (\d+) \* 60_000;/.exec(source);
  return m ? Number(m[1]) : null;
}

/** The re-send button's `[disabled]` binding, or null. */
export function resendDisabledBinding(source) {
  const at = source.indexOf('data-testid="portal-activation-resend"');
  if (at < 0) return null;
  // The button's own attributes: up to its click handler (a binding may hold a `>`).
  const end = source.indexOf('(click)', at);
  const attributes = source.slice(at, end < 0 ? undefined : end);
  return /\[disabled\]="([^"]*)"/.exec(attributes)?.[1] ?? null;
}

test('the scan reads both sides and the button binding', () => {
  assert.equal(
    javaCooldownMinutes(
      'static final java.time.Duration DESK_RESEND_COOLDOWN = java.time.Duration.ofMinutes(5);',
      'DESK_RESEND_COOLDOWN',
    ),
    5,
  );
  assert.equal(portalCooldownMinutes('export const RESEND_COOLDOWN_MS = 5 * 60_000;'), 5);
  assert.equal(
    resendDisabledBinding('<button data-testid="portal-activation-resend" [disabled]="busy()">'),
    'busy()',
  );
});

test('the activation card waits exactly as long as the server, with the button disabled meanwhile', () => {
  const desk = javaCooldownMinutes(
    readFileSync(`${core}service/UserRoleHospitalAssignmentServiceImpl.java`, 'utf8'),
    'DESK_RESEND_COOLDOWN',
  );
  const pub = javaCooldownMinutes(
    readFileSync(`${core}controller/AuthController.java`, 'utf8'),
    'RESEND_COOLDOWN',
  );
  const card = readFileSync(CARD, 'utf8');
  assert.ok(desk, 'DESK_RESEND_COOLDOWN not found');
  assert.equal(desk, pub, 'the desk and the public re-send wait the same');
  assert.equal(
    portalCooldownMinutes(card),
    desk,
    'RESEND_COOLDOWN_MS mirrors DESK_RESEND_COOLDOWN',
  );
  assert.match(resendDisabledBinding(card) ?? '', /cooldownLeftMs\(\)\s*>\s*0/);
});
