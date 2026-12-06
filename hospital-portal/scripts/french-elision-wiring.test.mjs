import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('every French translate interpolation uses the shared pipe and parser', () => {
  const config = readFileSync(new URL('../src/app/app.config.ts', import.meta.url), 'utf8');
  const parser = readFileSync(
    new URL('../src/app/shared/i18n/french-translate-parser.ts', import.meta.url),
    'utf8',
  );
  assert.match(config, /parser:\s*provideTranslateParser\(FrenchTranslateParser\)/);
  assert.match(parser, /new FrenchPhrasePipe\(/);
  assert.match(parser, /this\.phrases\.transform\(/);
});
