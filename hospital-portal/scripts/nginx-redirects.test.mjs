// Guards the redirects the portal's web server emits (hospital-portal/nginx.conf).
//
// QA D5000 (r82): nginx rewrites a relative `return 301 /super-admin/…` into an
// absolute URL made of its own scheme and listen port. The container listens on
// plain HTTP on an internal port behind the TLS proxy, so the visitor was sent
// to http://<host>:8080/… and got no page at all. Every redirect must stay
// relative (absolute_redirect off) and must never name a scheme, a host or a
// port of its own.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const nginx = readFileSync('nginx.conf', 'utf8').replace(/#.*$/gm, '');

/** The body of every `server { … }` block. */
function servers(config) {
  const blocks = [];
  const opener = /\bserver\s*\{/g;
  while (opener.exec(config)) {
    let depth = 1;
    let i = opener.lastIndex;
    while (depth > 0 && i < config.length) {
      if (config[i] === '{') depth++;
      else if (config[i] === '}') depth--;
      i++;
    }
    blocks.push(config.slice(opener.lastIndex, i - 1));
  }
  return blocks;
}

/** Directives that sit directly in the block, not inside a nested location. */
function topLevel(body) {
  let depth = 0;
  let out = '';
  for (const ch of body) {
    if (ch === '{') depth++;
    if (depth === 0) out += ch;
    if (ch === '}') depth--;
  }
  return out;
}

test('every server block keeps the redirects relative', () => {
  const blocks = servers(nginx);
  assert.ok(blocks.length >= 1, 'expected at least one server block');
  for (const body of blocks) {
    const own = topLevel(body);
    assert.match(
      own,
      /\babsolute_redirect\s+off\s*;/,
      'each server block must set `absolute_redirect off;`',
    );
    assert.match(
      own,
      /\bport_in_redirect\s+off\s*;/,
      'each server block must set `port_in_redirect off;`',
    );
  }
});

test('no redirect names its own scheme, host or port', () => {
  const redirects = [...nginx.matchAll(/\breturn\s+(30[1278])\s+([^;]+);/g)];
  assert.ok(redirects.length > 0, 'expected the legacy super-admin redirects');
  for (const [, code, target] of redirects) {
    const url = target.trim().replace(/^"|"$/g, '');
    assert.ok(url.startsWith('/'), `return ${code} ${url} must be a path, not an absolute URL`);
    assert.ok(
      !/\$(server_port|scheme|host|server_name)\b/.test(url),
      `return ${code} ${url} must not build its own origin`,
    );
  }
  for (const [, flag] of nginx.matchAll(/\brewrite\s+\S+\s+(\S+)\s+(?:permanent|redirect)\s*;/g)) {
    assert.ok(flag.startsWith('/'), `rewrite target ${flag} must be a path`);
  }
});
