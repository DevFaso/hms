// Run: node --test infra/cloudflare/uploads-backup-worker/test/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker, { backupOne, retryDelaySeconds } from '../src/index.js';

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
