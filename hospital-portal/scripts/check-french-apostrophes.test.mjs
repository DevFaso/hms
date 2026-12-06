import assert from 'node:assert/strict';
import test from 'node:test';
import { straightApostropheKeys } from './check-french-apostrophes.mjs';

test('the French UI guard sees nested prose, including escaped apostrophes', () => {
  assert.deepEqual(
    straightApostropheKeys({ A: { BAD: "L'hôpital", ESCAPED: "L''hôpital", GOOD: 'L’hôpital' } }),
    ['A.BAD', 'A.ESCAPED'],
  );
});

test('ICU quoted metacharacters do not count as prose apostrophes', () => {
  assert.deepEqual(straightApostropheKeys({ SYNTAX: "'{'name'}' : '#'" }), []);
});
