import { readFileSync } from 'node:fs';
import { frenchSentenceCaseProblems } from './lib/french-sentence-case.mjs';

export function checkFrenchSentenceCase() {
  const json = (path) => JSON.parse(readFileSync(new URL(path, import.meta.url), 'utf8'));
  const problems = frenchSentenceCaseProblems(
    json('../src/assets/i18n/fr.json'),
    json('./french-sentence-case.json'),
  );
  if (problems.length) console.error(problems.join('\n'));
  else
    console.log('French sentence case: titles, labels and prose preserve their established casing');
  return problems.length === 0;
}

if (process.argv[1]?.replaceAll('\\', '/').endsWith('/check-french-sentence-case.mjs')) {
  if (!checkFrenchSentenceCase()) process.exitCode = 1;
}
