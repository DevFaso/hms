import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const screens = [
  'hospital-portal/src/app/dashboard',
  'hospital-portal/src/app/patient-portal',
  'hospital-portal/src/app/encounters/visit-summary-sections',
  'patient-android-app/app/src/main/java/com/bitnesttechs/hms/patient/features',
  'patient-ios-app/MediHubPatient/Features',
];

test('patient screens use the shared regimen instead of reading the raw dosage', () => {
  const violations = [];
  for (const dir of screens) {
    const folder = join(root, dir);
    for (const file of readdirSync(folder, { recursive: true })) {
      if (!/\.(?:ts|html|kt|swift)$/.test(file) || file.endsWith('.spec.ts')) continue;
      const source = readFileSync(join(folder, file), 'utf8').replaceAll('R.string.dosage', '');
      if (/\.dosage\b|\[['"]dosage['"]\]/.test(source)) violations.push(join(dir, file));
    }
  }
  assert.deepEqual(violations, []);
});
