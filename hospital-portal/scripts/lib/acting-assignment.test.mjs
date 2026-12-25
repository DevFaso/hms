// R118 M-1 guard (the class): a form that reads GET /me/assignments by itself.
//
// The lab order form read the caller's assignments once when the page opened. One failed read,
// or a form opened before the answer arrived, left it with no assignment: every submit was
// refused (« L'ID de l'affectation est obligatoire ») until the page was reloaded, and the typed
// form went with the reload. The lab result form, the test catalogue and the discharge page had
// the same one-shot read.
//
// The assignment a write is sent with comes from ActingAssignmentService
// (src/app/shared/acting-assignment), which never remembers a failure (the next submit reads
// again), hands a late answer to the open form, and takes the assignment of the hospital the
// form writes at. This reads every source of the
// app: `getAssignments(` may be called only by that service and by the pages listed below, which
// show the list or use it for something else than the id of a write.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const appDir = join(here, '..', '..', 'src', 'app');

/** Callers that do not take the id of a write from the list, and why. */
const NOT_A_WRITE_ID = {
  'services/profile.service.ts': 'declares the read',
  'shared/acting-assignment/acting-assignment.service.ts': 'the one reader for a write',
  'profile/profile.ts': 'shows the user their own assignments',
  'departments/department-list.ts':
    'last-resort lookup of the hospital to list departments for, not an assignment id',
};

function sources(dir) {
  const found = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) found.push(...sources(path));
    else if (entry.name.endsWith('.ts') && !entry.name.endsWith('.spec.ts')) found.push(path);
  }
  return found;
}

test('R118 M-1: only the acting-assignment service reads the assignments for a write', () => {
  const callers = sources(appDir)
    .filter((path) => /\bgetAssignments\s*\(/.test(readFileSync(path, 'utf8')))
    .map((path) => relative(appDir, path).replaceAll('\\', '/'))
    .sort();
  const unlisted = callers.filter((path) => !(path in NOT_A_WRITE_ID));
  assert.deepEqual(
    unlisted,
    [],
    'these read GET /me/assignments by themselves: take the id from ActingAssignmentService ' +
      '(a one-shot read leaves the form refused until a reload), or list the file with its reason',
  );
  const stale = Object.keys(NOT_A_WRITE_ID).filter((path) => !callers.includes(path));
  assert.deepEqual(stale, [], 'listed files that no longer call getAssignments: remove them');
});
