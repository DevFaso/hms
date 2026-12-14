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
 * Copies one object. Returns 'copied', 'present', 'changed', 'unverified', 'superseded',
 * 'gone' or 'ignored'. Throws on a transient failure so the queue retries the message.
 */
export async function backupOne(env, event, { knownMissing = false } = {}) {
  const key = event?.object?.key;
  if (!key || (event.action !== undefined && !COPY_ACTIONS.has(event.action))) {
    return 'ignored';
  }
  // Check the backup first, from metadata only, so a replayed event opens no download.
  const etag = event.object.eTag;
  const onlyIf = etag ? { onlyIf: { etagMatches: etag } } : undefined;
  // knownMissing: the cron scan just listed the backup and the key is not there, so the
  // head call is skipped to save a subrequest (a racing writer is refused by the lock).
  const existing = knownMissing ? null : await env.BACKUP.head(key);
  if (existing !== null) {
    const current = await env.UPLOADS.head(key);
    return current === null ? 'present' : compare(existing, current);
  }
  // Read the version this event announced, not whatever is under the key now.
  const source = await env.UPLOADS.get(key, onlyIf);
  if (source === null) {
    // Deleted before delivery: nothing is left to copy (the daily job cannot see it either).
    return 'gone';
  }
  if (!source.body) {
    // The key now holds a newer version; that version's own event backs it up. The
    // application never reuses a key (each upload's key carries a random UUID).
    return 'superseded';
  }
  const options = {
    httpMetadata: source.httpMetadata,
    customMetadata: source.customMetadata,
  };
  if (source.checksums?.md5) {
    // R2 refuses the write if the bytes do not match the source's MD5.
    options.md5 = source.checksums.md5;
  }
  // Uploads are capped at 10 MB by the application (spring.servlet.multipart.max-file-size),
  // far below R2's single-write limit, so one put is enough. If two deliveries race, the
  // bucket lock refuses the second write; its retry then finds the object and skips it.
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

function compare(backup, source) {
  if (backup.size !== source.size) {
    return 'changed';
  }
  const md5a = backup.checksums?.md5;
  const md5b = source.checksums?.md5;
  if (md5a && md5b) {
    return equalBytes(md5a, md5b) ? 'present' : 'changed';
  }
  // A multipart upload has no MD5; equal sizes prove nothing. Counted and logged for the
  // daily job, whose rclone --checksum check compares the content.
  return 'unverified';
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

export function retryDelaySeconds(attempts) {
  const n = Math.max(1, Number(attempts) || 1);
  // Capped at 15 minutes: once R2 is back, the next attempt comes well inside the 1-hour RPO.
  return Math.min(60 * 2 ** (n - 1), 900);
}

/** Free plan: 50 subrequests per invocation; stay under it (R2 binding calls are counted conservatively). */
export const DEFAULT_MAX_OPERATIONS = 45;
const PAGE_SIZE = 1000;

/** Lists a bucket page by page, in key order, counting each list call against the budget. */
function lister(bucket, budget) {
  let cursor;
  let done = false;
  let buffer = [];
  let index = 0;
  return {
    /** The next object, or null at the end of the bucket. Throws 'budget' when out of operations. */
    async next() {
      while (index >= buffer.length) {
        if (done) return null;
        if (budget.left < 1) throw new Error('budget');
        budget.left--;
        const page = await bucket.list({ limit: PAGE_SIZE, cursor });
        buffer = page.objects;
        index = 0;
        cursor = page.cursor;
        done = !page.truncated;
      }
      return buffer[index++];
    },
    peek() {
      return index < buffer.length ? buffer[index] : undefined;
    },
    unread() {
      index--;
    },
  };
}

/**
 * Hourly sweep for the free plan (no event notifications needed). Walks both buckets in key
 * order, copies what the backup lacks, never overwrites or deletes. Keeps no state: a run that
 * stops on its budget is resumed by the next one, because what it copied is no longer missing.
 * Returns the counts it logged.
 */
export async function sweep(env) {
  const budget = { left: Number(env.CRON_MAX_OPERATIONS) > 0 ? Number(env.CRON_MAX_OPERATIONS) : DEFAULT_MAX_OPERATIONS };
  const counts = { scanned: 0, copied: 0, present: 0, changed: 0, superseded: 0, gone: 0, failed: 0, stoppedOnBudget: 0 };
  const uploads = lister(env.UPLOADS, budget);
  const backup = lister(env.BACKUP, budget);
  try {
    for (let obj = await uploads.next(); obj !== null; obj = await uploads.next()) {
      counts.scanned++;
      let other = await backup.next();
      while (other !== null && other.key < obj.key) {
        other = await backup.next();
      }
      if (other !== null && other.key === obj.key) {
        // Already backed up. Listing gives size and ETag: a different size is a changed object.
        if (other.size !== obj.size) counts.changed++;
        else counts.present++;
        continue;
      }
      if (other !== null) backup.unread();
      if (budget.left < 2) {
        counts.stoppedOnBudget = 1;
        break;
      }
      budget.left -= 2; // one read of the source, one write to the backup
      try {
        const outcome = await backupOne(env, { object: { key: obj.key, eTag: obj.etag }, action: 'PutObject' }, { knownMissing: true });
        counts[outcome] = (counts[outcome] ?? 0) + 1;
      } catch {
        counts.failed++; // text not logged: it can quote the key
      }
    }
  } catch (error) {
    if (error?.message !== 'budget') throw error;
    counts.stoppedOnBudget = 1;
  }
  console.log('uploads-backup-sweep', JSON.stringify(counts));
  if (counts.failed > 0) console.error('uploads-backup-sweep: copies failed, the next run retries', counts.failed);
  if (counts.changed > 0) console.error('uploads-backup-sweep: objects changed under an existing key', counts.changed);
  return counts;
}

export default {
  async scheduled(controller, env) {
    await sweep(env);
  },

  async queue(batch, env) {
    const counts = { copied: 0, present: 0, changed: 0, unverified: 0, superseded: 0, gone: 0, ignored: 0, retried: 0 };
    // Streams are piped, not buffered, so copying a batch in parallel keeps memory flat.
    const outcomes = await Promise.allSettled(batch.messages.map((message) => backupOne(env, message.body)));
    outcomes.forEach((outcome, i) => {
      const message = batch.messages[i];
      if (outcome.status === 'fulfilled') {
        counts[outcome.value]++;
        message.ack();
      } else {
        counts.retried++;
        // Back off 1, 2, 4 … minutes up to 15, so a short R2 outage cannot use up the
        // retries. Nothing from the error is logged: its text can quote the key.
        message.retry({ delaySeconds: retryDelaySeconds(message.attempts) });
      }
    });
    console.log('uploads-backup', JSON.stringify(counts));
    if (counts.retried > 0) {
      console.error('uploads-backup: copies failed and will be retried', counts.retried);
    }
    if (counts.changed > 0) {
      // Visible in Workers logs; the daily copy job also fails on this case.
      console.error('uploads-backup: objects changed under an existing key', counts.changed);
    }
  },
};
