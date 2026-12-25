// Review of #1837 (QA r118, Y-1): an SSO user who had switched to their other
// hospital was sent back to the hospital picker on every reload. The reload
// applies a claims-only profile (no hospital list) before the server answers,
// and the scope read "not in the list" as "no longer permitted" and forgot the
// choice.
//
// Class: a stand-in for the server's answer (the stored profile, a profile
// built from token or identity-provider claims) is treated as the answer.
//
// Rule:
//  - SessionScopeService.applyStoredProfile is the one stand-in path, and it
//    says so (`'provisional'`);
//  - nobody outside SessionScopeService calls applyScope, except the callers
//    listed here with what makes their list the server's own word.
// A new caller fails the build until it is listed with its reason.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

const SCOPE = 'src/app/core/session-scope.service.ts';

/** Callers of applyScope outside the service → why their list is authoritative. */
const AUTHORITATIVE_CALLERS = {
  'src/app/login/login.ts': 'the sign-in response the server just gave, when the bootstrap failed',
  'src/app/mfa/mfa-challenge.ts':
    'the MFA response the server just gave, when the bootstrap failed',
  'src/app/services/impersonation.service.ts':
    'empties the scope on purpose when a support session starts: no hospital until the server answers',
};

const sources = componentSources();
const scopeSource = (sources.find((s) => s.file === SCOPE)?.text ?? '').replaceAll('\r\n', '\n');

test('the stored profile is applied as a stand-in, never as the server answer', () => {
  const body = scopeSource.slice(scopeSource.indexOf('applyStoredProfile(): void {'));
  const method = body.slice(0, body.indexOf('\n  }\n'));
  assert.ok(method.length > 0, 'applyStoredProfile was found');
  assert.match(method, /this\.applyScope\([^;]*'provisional'\s*,?\s*\);/s);
});

test('only an authoritative answer forgets the chosen hospital', () => {
  const scope = scopeSource.slice(scopeSource.indexOf('  applyScope('));
  assert.match(
    scope,
    /if \(chosen && !listed && answer === 'authoritative'\) \{[^}]*forgetChosenHospital\(\)/s,
  );
});

test('every applyScope caller outside the service is listed with its reason', () => {
  const callers = sources.filter((s) => s.file !== SCOPE && /\.applyScope\(/.test(s.text));
  assert.ok(sources.length > 100, 'the portal sources were found');
  assert.deepEqual(callers.map((s) => s.file).sort(), Object.keys(AUTHORITATIVE_CALLERS).sort());
  for (const { file, text } of callers) {
    assert.doesNotMatch(
      text,
      /\.applyScope\([^;]*'provisional'/s,
      `${file}: a stand-in goes through SessionScopeService.applyStoredProfile`,
    );
  }
});
