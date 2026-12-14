// Run: node --test infra/cloudflare/uploads-backup-worker/test/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker, { backupOne, retryDelaySeconds, sweep } from '../src/index.js';

function md5(text) {
  return new TextEncoder().encode(text.padEnd(16, '#')).buffer;
}

function object(key, text, extra = {}) {
  return {
    key,
    size: text.length,
    etag: 'etag-' + text,
    body: text,
    checksums: { md5: md5(text) },
    httpMetadata: { contentType: 'application/pdf' },
    customMetadata: { origin: 'test' },
    ...extra,
  };
}

function bucket(initial = {}) {
  const store = new Map(Object.entries(initial));
  return {
    store,
    puts: [],
    async get(key, options) {
      const found = store.get(key) ?? null;
      const wanted = options?.onlyIf?.etagMatches;
      if (found && wanted && found.etag !== wanted) {
        const { body, ...metadataOnly } = found; // R2 returns the object without its body
        return metadataOnly;
      }
      return found;
    },
    async head(key) {
      const found = store.get(key) ?? null;
      if (!found) return null;
      const { body, ...metadataOnly } = found;
      return metadataOnly;
    },
    async put(key, body, options) {
      this.puts.push({ key, body, options });
      store.set(key, { key, body, size: String(body).length, checksums: { md5: options.md5 } });
    },
  };
}

const event = (key, action = 'PutObject') => ({ object: { key }, action });

test('a new upload is copied with its metadata and MD5', async () => {
  const env = { UPLOADS: bucket({ a: object('a', 'scan') }), BACKUP: bucket() };
  assert.equal(await backupOne(env, event('a')), 'copied');
  assert.equal(env.BACKUP.puts.length, 1);
  assert.deepEqual(env.BACKUP.puts[0].options.httpMetadata, { contentType: 'application/pdf' });
  assert.deepEqual(env.BACKUP.puts[0].options.customMetadata, { origin: 'test' });
  assert.deepEqual(env.BACKUP.puts[0].options.md5, md5('scan'));
});

test('an object already backed up with the same content is not written again, and no download opens', async () => {
  const uploads = bucket({ a: object('a', 'scan') });
  let downloads = 0;
  const get = uploads.get.bind(uploads);
  uploads.get = async (...args) => { downloads++; return get(...args); };
  const env = { UPLOADS: uploads, BACKUP: bucket({ a: object('a', 'scan') }) };
  assert.equal(await backupOne(env, event('a')), 'present');
  assert.equal(env.BACKUP.puts.length, 0);
  assert.equal(downloads, 0);
});

test('different content under an existing key is reported, never overwritten', async () => {
  const env = { UPLOADS: bucket({ a: object('a', 'new!') }), BACKUP: bucket({ a: object('a', 'old!') }) };
  assert.equal(await backupOne(env, event('a')), 'changed');
  assert.equal(env.BACKUP.puts.length, 0);
});

test('a multipart object of the same size is unverified, not present', async () => {
  const src = object('a', 'scan', { checksums: {}, etag: 'multipart-2' });
  const env = { UPLOADS: bucket({ a: src }), BACKUP: bucket({ a: object('a', 'nope') }) };
  assert.equal(await backupOne(env, event('a', 'CompleteMultipartUpload')), 'unverified');
  assert.equal(env.BACKUP.puts.length, 0);
});

test('the version the event announced is copied; a replaced one is left to its own event', async () => {
  const env = { UPLOADS: bucket({ a: object('a', 'v2') }), BACKUP: bucket() };
  const announced = { object: { key: 'a', eTag: 'etag-v1' }, action: 'PutObject' };
  assert.equal(await backupOne(env, announced), 'superseded');
  assert.equal(env.BACKUP.puts.length, 0);
  const current = { object: { key: 'a', eTag: 'etag-v2' }, action: 'PutObject' };
  assert.equal(await backupOne(env, current), 'copied');
});

test('retries back off from one minute to fifteen', () => {
  assert.deepEqual([1, 2, 3, 4, 5, 10].map(retryDelaySeconds), [60, 120, 240, 480, 900, 900]);
  assert.equal(retryDelaySeconds(undefined), 60);
});

test('deletes, unknown events and vanished objects write nothing', async () => {
  const env = { UPLOADS: bucket(), BACKUP: bucket() };
  assert.equal(await backupOne(env, event('a', 'DeleteObject')), 'ignored');
  assert.equal(await backupOne(env, {}), 'ignored');
  assert.equal(await backupOne(env, event('gone')), 'gone');
  assert.equal(env.BACKUP.puts.length, 0);
});

test('the queue acks successes, retries failures and never logs an object key', async () => {
  const backup = bucket();
  backup.put = async () => {
    throw new Error('R2 write failed for secret-patient-key');
  };
  const env = {
    UPLOADS: bucket({ ok: object('ok', 'x'), 'secret-patient-key': object('secret-patient-key', 'y') }),
    BACKUP: backup,
  };
  env.BACKUP.head = async () => null;
  const okEnv = { UPLOADS: env.UPLOADS, BACKUP: bucket({ ok: object('ok', 'x') }) };
  const acked = [];
  const retried = [];
  const delays = [];
  const message = (key) => ({
    body: event(key),
    attempts: 2,
    ack: () => acked.push(key),
    retry: (options) => {
      retried.push(key);
      delays.push(options?.delaySeconds);
    },
  });
  const logs = [];
  const original = { log: console.log, error: console.error };
  console.log = (...a) => logs.push(a.join(' '));
  console.error = (...a) => logs.push(a.join(' '));
  try {
    await worker.queue({ messages: [message('ok')] }, okEnv);
    await worker.queue({ messages: [message('secret-patient-key')] }, env);
  } finally {
    console.log = original.log;
    console.error = original.error;
  }
  assert.deepEqual(acked, ['ok']);
  assert.deepEqual(retried, ['secret-patient-key']);
  assert.deepEqual(delays, [120]);
  assert.ok(logs.every((line) => !line.includes('secret-patient-key')), 'a log line named an object key');
  assert.ok(logs.every((line) => !line.includes('Error') && !line.includes('R2 write failed')), 'a log line carried error text');
});

// ---- hourly sweep (free-plan path) ----

/** A bucket whose list() pages like R2 (here 2 keys a page) and counts every call. */
function listable(initial = {}, pageSize = 2) {
  const b = bucket(initial);
  b.ops = 0;
  for (const name of ['get', 'head', 'put']) {
    const f = b[name].bind(b);
    b[name] = async (...a) => { b.ops++; return f(...a); };
  }
  b.list = async ({ limit, cursor, startAfter } = {}) => {
    b.ops++;
    const keys = [...b.store.keys()].sort().filter((k) => !startAfter || k > startAfter);
    const start = cursor ? Number(cursor) : 0;
    const size = Math.min(limit ?? 1000, pageSize);
    const slice = keys.slice(start, start + size);
    const more = start + size < keys.length;
    return {
      objects: slice.map((k) => { const { body, ...meta } = b.store.get(k); return meta; }),
      truncated: more,
      cursor: more ? String(start + size) : undefined,
    };
  };
  return b;
}

async function quiet(fn) {
  const original = { log: console.log, error: console.error };
  const lines = [];
  console.log = (...a) => lines.push(a.join(' '));
  console.error = (...a) => lines.push(a.join(' '));
  try {
    return { result: await fn(), lines };
  } finally {
    console.log = original.log;
    console.error = original.error;
  }
}

const files = (keys) => Object.fromEntries(keys.map((k) => [k, object(k, 'v-' + k)]));

test('sweep copies only the objects missing from the backup, across pages', async () => {
  const env = {
    UPLOADS: listable(files(['a', 'b', 'c', 'd', 'e'])),
    BACKUP: listable(files(['a', 'c', 'e'])),
  };
  const { result } = await quiet(() => sweep(env));
  assert.deepEqual(env.BACKUP.puts.map((p) => p.key), ['b', 'd']);
  assert.equal(result.copied, 2);
  assert.equal(result.present, 3);
  assert.equal(result.scanned, 5);
});

test('sweep never overwrites or deletes an existing backup object, even a different one', async () => {
  const env = {
    UPLOADS: listable({ a: object('a', 'new!') }),
    BACKUP: listable({ a: object('a', 'old') }),
  };
  const { result, lines } = await quiet(() => sweep(env));
  assert.equal(env.BACKUP.puts.length, 0);
  assert.equal(result.changed, 1);
  assert.ok(lines.some((l) => l.includes('changed')));
});

test('sweep resumes: a run that stops on its budget leaves the rest for the next run', async () => {
  const keys = ['k1', 'k2', 'k3', 'k4', 'k5', 'k6'];
  const env = { UPLOADS: listable(files(keys)), BACKUP: listable(), CRON_MAX_OPERATIONS: '8' };
  const first = (await quiet(() => sweep(env))).result;
  assert.equal(first.stoppedOnBudget, 1);
  assert.ok(first.copied > 0 && first.copied < keys.length);
  let guard = 0;
  while (env.BACKUP.store.size < keys.length && guard++ < 10) {
    await quiet(() => sweep(env));
  }
  assert.equal(env.BACKUP.store.size, keys.length);
  // each object was written exactly once across all runs
  assert.deepEqual(env.BACKUP.puts.map((p) => p.key).sort(), keys);
});

test('sweep bounds its work per run and logs counts only, never a key', async () => {
  const keys = Array.from({ length: 500 }, (_, i) => 'secret-patient-' + String(i).padStart(3, '0'));
  const env = { UPLOADS: listable(files(keys), 1000), BACKUP: listable({}, 1000) };
  const { result, lines } = await quiet(() => sweep(env));
  const ops = env.UPLOADS.ops + env.BACKUP.ops;
  assert.ok(ops <= 800, 'binding calls ' + ops);
  assert.equal(result.stoppedOnBudget, 1);
  assert.ok(lines.length > 0 && lines.every((l) => !l.includes('secret-patient')));
});

test('a failed copy is counted and the sweep carries on', async () => {
  const env = { UPLOADS: listable(files(['a', 'b'])), BACKUP: listable() };
  const put = env.BACKUP.put;
  env.BACKUP.put = async (key, ...rest) => {
    if (key === 'a') throw new Error('boom a');
    return put(key, ...rest);
  };
  const { result } = await quiet(() => sweep(env));
  assert.equal(result.failed, 1);
  assert.ok(env.BACKUP.store.has('b'));
});

function kv() {
  const data = new Map();
  return { data, async get(k) { return data.get(k) ?? null; }, async put(k, v) { data.set(k, v); }, async delete(k) { data.delete(k); } };
}

test('sweep resumes after the saved checkpoint instead of rescanning from the first key', async () => {
  const keys = ['k1', 'k2', 'k3', 'k4', 'k5', 'k6'];
  const SWEEP_STATE = kv();
  const env = { UPLOADS: listable(files(keys), 1000), BACKUP: listable({}, 1000), SWEEP_STATE, CRON_MAX_OPERATIONS: '11' };
  await quiet(() => sweep(env)); // 2 for KV, 1+1 lists, 2 per copy: three copies
  assert.deepEqual(env.BACKUP.puts.map((p) => p.key), ['k1', 'k2', 'k3']);
  assert.equal(SWEEP_STATE.data.get('sweep-checkpoint'), 'k3');
  env.CRON_MAX_OPERATIONS = '800';
  const { result } = await quiet(() => sweep(env));
  // only k4..k6 were copied (nothing earlier was re-copied), then it wrapped over k1..k3
  assert.deepEqual(env.BACKUP.puts.map((p) => p.key), ['k1', 'k2', 'k3', 'k4', 'k5', 'k6']);
  assert.equal(result.wrapped, 1);
  assert.equal(result.scanned, 6);
});

test('sweep wraps around: at the end it covers the keys before the checkpoint, then clears it', async () => {
  const SWEEP_STATE = kv();
  SWEEP_STATE.data.set('sweep-checkpoint', 'k3');
  // k1 was never backed up (e.g. its copy failed earlier); k4 and k5 are new
  const env = { UPLOADS: listable(files(['k1', 'k2', 'k3', 'k4', 'k5']), 1000), BACKUP: listable(files(['k2', 'k3']), 1000), SWEEP_STATE };
  const { result } = await quiet(() => sweep(env));
  assert.equal(result.wrapped, 1);
  assert.deepEqual(env.BACKUP.puts.map((p) => p.key), ['k4', 'k5', 'k1']);
  assert.equal(SWEEP_STATE.data.has('sweep-checkpoint'), false);
});

test('a backlog of 1,000 missing objects drains within 6 runs, each within the default budget', async () => {
  const keys = Array.from({ length: 1000 }, (_, i) => 'k' + String(i).padStart(4, '0'));
  const env = { UPLOADS: listable(files(keys), 1000), BACKUP: listable({}, 1000), SWEEP_STATE: kv() };
  let runs = 0;
  while (env.BACKUP.store.size < keys.length && runs < 6) {
    runs++;
    const before = env.UPLOADS.ops + env.BACKUP.ops;
    await quiet(() => sweep(env));
    const used = env.UPLOADS.ops + env.BACKUP.ops - before;
    assert.ok(used <= 800, 'run used ' + used + ' calls');
  }
  assert.equal(env.BACKUP.store.size, keys.length);
  assert.ok(runs >= 3 && runs <= 6, 'runs ' + runs);
  assert.equal(env.BACKUP.puts.length, keys.length); // none written twice
});
