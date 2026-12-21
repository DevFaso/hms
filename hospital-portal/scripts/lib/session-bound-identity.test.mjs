// Sign-out cancels a pending impersonation start.
//
// Class: code that installs who is signed in (a token, the stored profile,
// a held original session) from an answer that arrives later. The answer
// belongs to the session that asked for it: once that session has ended,
// it installs nothing.
//
// Rule: every source file that calls setToken / setUserProfile /
// holdOriginalSession is listed here, once:
//  - BOUND: its asynchronous installs are cut at the end of the session, by
//    `takeUntil(... sessionEnded$)` or `takeUntil(... identityEnded$)`;
//  - OWNER_CHECKED: it writes the stored profile only while that profile is
//    still the account it read (the marker names the check);
//  - SIGN_IN: it is the sign-in itself, or runs before any session exists,
//    with the reason.
// A new file that installs identity fails the build until it is listed.
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { componentSources } from './component-sources.mjs';

const BOUND = [
  'src/app/core/session-scope.service.ts',
  'src/app/interceptors/error.interceptor.ts',
  'src/app/lock-screen/lock-screen.ts',
  'src/app/services/impersonation.service.ts',
];

const OWNER_CHECKED = {
  'src/app/profile/profile.ts': 'updateStoredProfile(',
};

const SIGN_IN = {
  'src/app/auth/oidc-auth.service.ts':
    'the single sign-on redirect: the answer is the sign-in itself, no earlier session to end',
  'src/app/auth/session-restore.ts':
    'the restore at application start, awaited before any page opens: no session exists yet to end',
  'src/app/login/login.ts': 'the sign-in form: the answer is the sign-in itself',
  'src/app/mfa/mfa-challenge.ts':
    'the second sign-in step: the answer completes the sign-in itself',
  'src/app/mfa/mfa-enroll.ts':
    'the enrolment step of the sign-in: the answer completes the sign-in',
};

/** The calls that install identity, outside AuthService (which defines them). */
export function installsIdentity(text) {
  return /\.(?:setToken|setUserProfile|holdOriginalSession)\s*\(/.test(text);
}

/** Whether the file cuts an asynchronous answer at the end of the session. */
export function boundToSession(text) {
  return /takeUntil\(\s*[\w.$]*(?:sessionEnded\$|identityEnded\$)\s*\)/.test(text);
}

test('every install of a token or profile from a later answer belongs to the session that asked', () => {
  const listed = new Set([...BOUND, ...Object.keys(OWNER_CHECKED), ...Object.keys(SIGN_IN)]);
  const unlisted = [];
  const unbound = [];
  const seen = new Set();
  for (const { file, text } of componentSources()) {
    if (file === 'src/app/auth/auth.service.ts' || !installsIdentity(text)) continue;
    seen.add(file);
    if (!listed.has(file)) unlisted.push(file);
    else if (BOUND.includes(file) && !boundToSession(text)) unbound.push(file);
    else if (file in OWNER_CHECKED && !text.includes(OWNER_CHECKED[file])) unbound.push(file);
  }
  assert.deepEqual(
    unlisted,
    [],
    'installs a token or profile: cut its answer at the end of the session (takeUntil sessionEnded$/identityEnded$) and list it in BOUND, or list it with the reason',
  );
  assert.deepEqual(unbound, [], 'listed as bound, but no longer cut at the end of the session');
  const stale = [...listed].filter((f) => !seen.has(f));
  assert.deepEqual(stale, [], 'listed but no longer installs a token or profile: remove it');
  for (const [file, why] of Object.entries(SIGN_IN)) {
    assert.ok(why.trim().length >= 20, `${file}: say why no session can end before its answer`);
  }
});

test('self-test: an install and the session binding are recognised', () => {
  assert.ok(installsIdentity('this.auth.setToken(t);'));
  assert.ok(installsIdentity('auth.setUserProfile({ ...p });'));
  assert.ok(!installsIdentity('this.auth.getUserProfile();'));
  assert.ok(boundToSession('.pipe(takeUntil(this.sessionEnd.sessionEnded$), tap(() => 1))'));
  assert.ok(boundToSession('takeUntil(auth.sessionEnded$)'));
  assert.ok(boundToSession('takeUntil(this.sessionEnd.identityEnded$)'));
  assert.ok(!boundToSession('takeUntil(this.destroyed$)'));
});
