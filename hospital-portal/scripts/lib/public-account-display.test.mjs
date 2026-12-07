import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { test } from 'node:test';
const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');
test('both public resend forms use the same body-only contact contract', () => {
  for (const path of ['login/login.ts', 'verify-email/verify-email.ts']) {
    const source = read('src/app/' + path);
    assert.match(source, /activationContactBody\(/);
    assert.doesNotMatch(source, /resend-verification\?/);
  }
  const template = read('src/app/verify-email/verify-email.html');
  assert.match(template, /LOGIN.EMAIL_OR_PHONE/);
  assert.doesNotMatch(template, /type="email"/);
});
test('activation uses the real brand and recovery links stay in one column', () => {
  assert.match(read('src/app/onboarding/role-welcome/role-welcome.html'), /<app-brand-mark/);
  assert.doesNotMatch(read('src/app/onboarding/role-welcome/role-welcome.html'), /rw-logo-badge/);
  assert.match(
    read('src/app/login/login.scss'),
    /\.forgot-links\s*\{[^}]*grid-template-columns: minmax\(0, 1fr\)/s,
  );
});
