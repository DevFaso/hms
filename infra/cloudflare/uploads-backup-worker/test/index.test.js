// Run: node --test infra/cloudflare/uploads-backup-worker/test/
import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker, { backupOne } from '../src/index.js';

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
    async get(key) {
      return store.get(key) ?? null;
    },
    async head(key) {
      return store.get(key) ?? null;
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

test('an object already backed up with the same content is not written again', async () => {
  const env = { UPLOADS: bucket({ a: object('a', 'scan') }), BACKUP: bucket({ a: object('a', 'scan') }) };
  assert.equal(await backupOne(env, event('a')), 'present');
  assert.equal(env.BACKUP.puts.length, 0);
});

test('different content under an existing key is reported, never overwritten', async () => {
  const env = { UPLOADS: bucket({ a: object('a', 'new!') }), BACKUP: bucket({ a: object('a', 'old!') }) };
  assert.equal(await backupOne(env, event('a')), 'changed');
  assert.equal(env.BACKUP.puts.length, 0);
});

test('a multipart object of the same size is treated as already present', async () => {
  const src = object('a', 'scan', { checksums: {}, etag: 'multipart-2' });
  const env = { UPLOADS: bucket({ a: src }), BACKUP: bucket({ a: object('a', 'scan') }) };
  assert.equal(await backupOne(env, event('a', 'CompleteMultipartUpload')), 'present');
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
  const message = (key) => ({ body: event(key), ack: () => acked.push(key), retry: () => retried.push(key) });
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
  assert.ok(logs.every((line) => !line.includes('secret-patient-key')), 'a log line named an object key');
});
