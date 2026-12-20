// Review of #1729 (Rex Medium): a builder's `hospital-portal/node_modules`
// symlink, pointing at its own temporary directory, was committed. `.gitignore`
// had only `node_modules/`, which matches a directory but not a symlink (a file
// to git). A checkout without symlink support then has a plain file where the
// dependency directory belongs, and `npm install` cannot create it.
//
// Class: a symlink tracked in the repository. None belongs there: each one
// points at a path on the machine that committed it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';

/** The paths `git ls-files -s` output lists with the symlink mode (120000). */
export function trackedSymlinks(lsFilesStage) {
  return lsFilesStage
    .split('\n')
    .filter((line) => line.startsWith('120000 '))
    .map((line) => line.split('\t')[1]);
}

test('no symlink is tracked in the repository', () => {
  let listing;
  try {
    listing = execFileSync('git', ['ls-files', '-s'], { encoding: 'utf8', maxBuffer: 64 << 20 });
  } catch {
    // Not a git checkout (a packaged source tree): nothing is tracked.
    return;
  }
  assert.deepEqual(trackedSymlinks(listing), []);
});

test('self-test: a symlink entry is found, a file entry is not', () => {
  const listing = [
    '120000 d304b958ace1a1149373eb564b8ff45d929ae55e 0\thospital-portal/node_modules',
    '100644 e69de29bb2d1d6434b8b29ae775ad8c2e48c5391 0\thospital-portal/package.json',
  ].join('\n');
  assert.deepEqual(trackedSymlinks(listing), ['hospital-portal/node_modules']);
});
