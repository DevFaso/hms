import { readFileSync } from 'node:fs';
import { frenchJargonProblems } from './lib/french-jargon.mjs';

export function checkFrenchJargon() {
  const resource = JSON.parse(
    readFileSync(new URL('../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
  );
  const problems = frenchJargonProblems(resource);
  if (problems.length) console.error(problems.join('\n'));
  else console.log('French jargon: no raw enum token or developer phrase in French labels');
  return problems.length === 0;
}

if (process.argv[1]?.replaceAll('\\', '/').endsWith('/check-french-jargon.mjs')) {
  if (!checkFrenchJargon()) process.exitCode = 1;
}
