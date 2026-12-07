import { readFileSync } from 'node:fs';

export function straightApostropheKeys(messages) {
  const problems = [];
  function visit(object, prefix = '') {
    for (const [name, value] of Object.entries(object)) {
      const key = prefix ? `${prefix}.${name}` : name;
      if (value && typeof value === 'object') visit(value, key);
      else if (typeof value === 'string' && value.replace(/'[{}#]'/g, '').includes("'")) {
        problems.push(key);
      }
    }
  }
  visit(messages);
  return problems;
}

export function checkFrenchApostrophes() {
  const messages = JSON.parse(
    readFileSync(new URL('../src/assets/i18n/fr.json', import.meta.url), 'utf8'),
  );
  const problems = straightApostropheKeys(messages);
  if (problems.length) console.error(`Straight apostrophes in French UI:\n${problems.join('\n')}`);
  return problems.length === 0;
}
