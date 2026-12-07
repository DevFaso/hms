import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
const read = (path) => readFileSync(new URL('../../src/app/' + path, import.meta.url), 'utf8');
test('hospital overview and lifecycle keep separate role gates', () => {
  const routes = read('app.routes.ts');
  assert.match(routes, /path: 'hospitals\/:id\/overview',[\s\S]*?roles: \['ROLE_HOSPITAL_ADMIN'\]/);
  assert.match(routes, /path: 'hospitals\/:id',[\s\S]*?roles: \['ROLE_SUPER_ADMIN'\]/);
});
test('hospital reading view cannot acquire lifecycle or mutation controls', () => {
  const source = read('hospitals/hospital-overview.ts');
  assert.match(source, /this\.hospitals\.getById\(id\)/);
  assert.doesNotMatch(
    source,
    /HospitalLifecycle|\.(?:create|update|delete|suspend|archive|purge)\(/,
  );
  assert.doesNotMatch(
    read('hospitals/hospital-overview.html'),
    /<(?:form|input|select|textarea)\b/,
  );
});
