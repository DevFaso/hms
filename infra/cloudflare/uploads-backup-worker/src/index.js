/**
 * Uploads backup Worker.
 *
 * R2 sends an event notification to a Cloudflare Queue each time an object is
 * written to the uploads bucket. This Worker consumes that queue and copies the
 * object into the backup bucket (the one with the 90-day bucket lock), so a new
 * upload reaches the backup within seconds instead of waiting for the GitHub
 * copy job (docs/runbooks/disaster-recovery.md § 4.1), which stays as the daily
 * safety net.
 *
 * Both buckets are Worker bindings (UPLOADS, BACKUP): no access key exists.
 *
 * Rules, the same as the copy job:
 * - never delete and never overwrite in the backup bucket (the lock refuses both);
 * - an object already in the backup with the same content is skipped;
 * - an object already in the backup with DIFFERENT content is reported as
 *   "changed" and left alone, so the original stays recoverable;
 * - logs carry counts only, never an object key: keys can carry a patient's words.
 */

/** @typedef {{ object?: { key?: string }, action?: string, bucket?: string }} R2Event */

const COPY_ACTIONS = new Set(['PutObject', 'CopyObject', 'CompleteMultipartUpload']);

/**
 * Copies one object. Returns 'copied', 'present', 'changed', 'gone' or 'ignored'.
 * Throws on a transient failure so the queue retries the message.
 */
export async function backupOne(env, event) {
  const key = event?.object?.key;
  if (!key || (event.action !== undefined && !COPY_ACTIONS.has(event.action))) {
    return 'ignored';
  }
  const source = await env.UPLOADS.get(key);
  if (source === null) {
    // Deleted before we got to it; the daily copy job reports any real gap.
    return 'gone';
  }
  const existing = await env.BACKUP.head(key);
  if (existing !== null) {
    return sameContent(existing, source) ? 'present' : 'changed';
  }
  const options = {
    httpMetadata: source.httpMetadata,
    customMetadata: source.customMetadata,
  };
  if (source.checksums?.md5) {
    // R2 refuses the write if the bytes do not match the source's MD5.
    options.md5 = source.checksums.md5;
  }
  await env.BACKUP.put(key, knownLength(source), options);
  return 'copied';
}

/** R2 accepts a stream only when its length is known; pin it to the source's size. */
function knownLength(source) {
  if (typeof FixedLengthStream !== 'function') {
    return source.body;
  }
  const { readable, writable } = new FixedLengthStream(source.size);
  source.body.pipeTo(writable).catch(() => {});
  return readable;
}

function sameContent(a, b) {
  if (a.size !== b.size) {
    return false;
  }
  const md5a = a.checksums?.md5;
  const md5b = b.checksums?.md5;
  if (md5a && md5b) {
    return equalBytes(md5a, md5b);
  }
  // A multipart upload has no MD5 and its etag differs from the single-part copy's,
  // so equal sizes are the best this side can tell; the daily job compares checksums.
  return true;
}

function equalBytes(x, y) {
  const a = new Uint8Array(x);
  const b = new Uint8Array(y);
  if (a.length !== b.length) {
    return false;
  }
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) {
      return false;
    }
  }
  return true;
}

export default {
  async queue(batch, env) {
    const counts = { copied: 0, present: 0, changed: 0, gone: 0, ignored: 0, retried: 0 };
    // Streams are piped, not buffered, so copying a batch in parallel keeps memory flat.
    const outcomes = await Promise.allSettled(batch.messages.map((message) => backupOne(env, message.body)));
    outcomes.forEach((outcome, i) => {
      const message = batch.messages[i];
      if (outcome.status === 'fulfilled') {
        counts[outcome.value]++;
        message.ack();
      } else {
        counts.retried++;
        // The error text can quote the key; log its type only.
        console.error('uploads-backup: copy failed, will retry', outcome.reason?.name);
        message.retry();
      }
    });
    console.log('uploads-backup', JSON.stringify(counts));
    if (counts.changed > 0) {
      // Visible in Workers logs; the daily copy job also fails on this case.
      console.error('uploads-backup: objects changed under an existing key', counts.changed);
    }
  },
};
