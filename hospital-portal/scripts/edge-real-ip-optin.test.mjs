// QA D4800 (review F2): the portal takes the edge's X-Real-IP as the client's
// address only when the service opts in (PORTAL_TRUST_EDGE_REAL_IP=true). The
// default image proxies exactly as before: nginx.conf itself never trusts a
// forwarded header, and the start command places the real-IP file only on "true".
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const strip = (text) => text.replace(/#.*$/gm, '');
const nginx = strip(readFileSync('nginx.conf', 'utf8'));
const optIn = strip(readFileSync('nginx/edge-real-ip.conf', 'utf8'));
const dockerfile = readFileSync('Dockerfile', 'utf8');

test('nginx.conf trusts no forwarded header by itself', () => {
  assert.doesNotMatch(nginx, /real_ip_header|set_real_ip_from/);
  assert.match(nginx, /include \/etc\/nginx\/edge-real-ip\.d\/\*\.conf;/);
});

test('the opt-in file trusts only our own hop ranges', () => {
  assert.match(optIn, /real_ip_header X-Real-IP;/);
  const from = [...optIn.matchAll(/set_real_ip_from\s+(\S+);/g)].map((m) => m[1]).sort();
  assert.deepEqual(from, [
    '10.0.0.0/8',
    '100.64.0.0/10',
    '172.16.0.0/12',
    '192.168.0.0/16',
    'fc00::/7',
  ]);
});

test('the start command enables it only on PORTAL_TRUST_EDGE_REAL_IP=true, and clears it otherwise', () => {
  const cmd = dockerfile.slice(dockerfile.lastIndexOf('CMD'));
  assert.match(cmd, /rm -f \/etc\/nginx\/edge-real-ip\.d\/\*\.conf/);
  assert.match(
    cmd,
    /if \[ \\"\$\{PORTAL_TRUST_EDGE_REAL_IP:-false\}\\" = true \]; then cp \/etc\/nginx\/edge-real-ip\.conf\.optin \/etc\/nginx\/edge-real-ip\.d\//,
  );
  assert.ok(
    cmd.indexOf('rm -f /etc/nginx/edge-real-ip.d') < cmd.indexOf('PORTAL_TRUST_EDGE_REAL_IP'),
    'cleared before the opt-in is read',
  );
});
