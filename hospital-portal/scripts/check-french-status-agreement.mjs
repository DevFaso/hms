import { readFileSync } from 'node:fs';
import { frenchStatusAgreementProblems, statusProperties } from './lib/french-status-agreement.mjs';

export function checkFrenchStatusAgreement() {
  const json = (url) => JSON.parse(readFileSync(new URL(url, import.meta.url), 'utf8'));
  const policy = json('./french-status-agreement.json');
  const resource = json('../src/assets/i18n/fr.json');
  const server = {};
  for (const family of policy.families) {
    if (family.server) {
      const file = family.server.file;
      server[file] = statusProperties(
        readFileSync(
          new URL(`../../hospital-core/src/main/resources/i18n/${file}`, import.meta.url),
          'utf8',
        ),
      );
    }
  }
  const problems = frenchStatusAgreementProblems(resource, policy, server);
  if (problems.length) console.error(problems.join('\n'));
  else console.log('French agreement: status families, server mirrors and inclusive forms agree');
  return problems.length === 0;
}

if (process.argv[1]?.replaceAll('\\', '/').endsWith('/check-french-status-agreement.mjs')) {
  if (!checkFrenchStatusAgreement()) process.exitCode = 1;
}
