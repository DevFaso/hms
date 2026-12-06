import { readFileSync } from 'node:fs';
import { glossaryProblems } from './lib/french-glossary.mjs';

export function checkFrenchGlossary() {
  const messages = JSON.parse(
    readFileSync(new URL('../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
  );
  const { rules } = JSON.parse(
    readFileSync(new URL('./french-glossary.json', import.meta.url), 'utf8'),
  );
  const problems = glossaryProblems(messages, rules);
  if (problems.length) console.error(`French glossary violations:\n${problems.join('\n')}`);
  return problems.length === 0;
}
