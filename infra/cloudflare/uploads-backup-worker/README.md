# Uploads backup Worker

Copies every new object of the uploads bucket (Cloudflare R2) into the backup
bucket (90-day bucket lock) within seconds, from R2 event notifications.
The GitHub job `.github/workflows/uploads-backup-copy.yml` stays as the daily
safety net and the full check (`docs/runbooks/disaster-recovery.md` § 4.1).

- **Two paths, one code base.** The **Cron Trigger every 10 minutes** (`*/10 * * * *`) is the
  free-plan path: it lists both buckets and copies whatever the backup lacks
  (RPO <= 1 h, no Workers Paid needed). The **event notification + queue** is
  optional and gives seconds; buy Workers Paid only if that matters.
- **No access keys.** Both buckets are Worker bindings.
- **Never deletes, never overwrites.** An object already in the backup is
  skipped; different content under an existing key is counted as `changed`,
  logged and left alone.
- **No object key in any log.** Keys can carry a patient's words; the Worker
  logs counts only.

## Free plan: cron every 10 minutes (the path in use)

Dashboard steps to deploy this code (Workers & Pages):

1. **Workers & Pages** -> `uploads-backup-worker` -> **Edit code** -> replace
   with the whole of `src/index.js` -> **Deploy**.
2. **Settings** -> **Triggers** -> **Cron Triggers** -> **Add** -> `*/10 * * * *`.
3. Verify: **Logs** (observability on) shows `uploads-backup-sweep {...}` every
   10 minutes; or upload a test file on dev and see `copied` >= 1 in the next
   run, then the object in the backup bucket within the hour.

Limits relied on (https://developers.cloudflare.com/workers/platform/limits/,
checked 2026-12-13): subrequests per invocation are 50 external but 1,000 to
Cloudflare services on the free plan, and R2 and KV binding calls are services;
CPU is 10 ms per Cron Trigger invocation on free (streamed copies and list calls
wait on I/O, which is not CPU); wall time is 15 min; 6 simultaneous
connections (copies run one at a time). The sweep spends at most 800 binding
calls per run (20 % margin): one per list page of up to 1000 keys per bucket,
two per copy (read source, write backup), two for the checkpoint.

A checkpoint (the last key handled) is kept in the KV binding `SWEEP_STATE`:
each run resumes after it, wraps around at the end of the bucket and covers the
part before where it began, then clears it. A run that stops on its budget
(`stoppedOnBudget: 1`) is resumed 10 minutes later. KV free-plan writes (one
per run, 144 a day) are far under its daily limit. The key stored is the object key, in
your own account, never in a log. Without the binding the sweep still works but
rescans from the first key each run. The GitHub copy job stays the full check.

Drain rate: one run copies about 398 objects (800 calls, 2 each, minus list
pages and the checkpoint), so six runs an hour drain about 2,390 new objects an
hour. A burst above that waits for the following runs: it is never lost (the
GitHub copy job stays the full check), but the 1-hour RPO holds only up to
that rate. Cron Triggers per account: 5 on free, 1,000 on paid (same limits doc).

Dashboard: **Storage & databases -> KV -> Create namespace** `uploads-backup-state`;
then the Worker -> **Settings -> Bindings -> Add -> KV namespace**, variable name
`SWEEP_STATE`, that namespace. Optional variable `CRON_MAX_OPERATIONS` (paid plans).

## Set up the event notification (optional, Workers Paid; seconds instead of an hour)

1. **Queues** → create `uploads-backup-events` and `uploads-backup-dlq`.
2. **R2** → the uploads bucket → Settings → **Event notifications** → add:
   queue `uploads-backup-events`, event types *object create* only
   (PutObject, CopyObject, CompleteMultipartUpload). No prefix filter.
3. **Workers** → create `uploads-backup-worker` → paste `src/index.js` →
   Deploy. Settings:
   - Bindings → R2 bucket `UPLOADS` = the uploads bucket, `BACKUP` = the
     backup bucket;
   - Triggers → Queue consumer `uploads-backup-events`, batch size 10,
     batch timeout 5 s, max retries 10, retry delay 60 s, dead-letter queue
     `uploads-backup-dlq`;
   - Domains & routes: no route, `workers.dev` off (it has no HTTP handler);
   - Observability: logs on.
4. Check: upload one test file through the app on **dev only** first if dev
   uses its own buckets; on prod, watch the Worker logs for a line
   `uploads-backup {"copied":1,...}` after the next real upload, and the next
   daily copy-job run reports 0 missing.

## Test

```
cd infra/cloudflare/uploads-backup-worker
npm test
```

## Operate

The sweep line `uploads-backup-sweep` carries `scanned`, `copied`, `present`,
`wrapped`, `changed` (different size under the same key: logged, never overwritten),
`failed`, `stoppedOnBudget`.

Counts in each batch line: `copied`, `present` (already backed up, same MD5),
`changed`, `unverified` (same size but no MD5 to compare: multipart uploads),
`superseded` (the key was replaced before delivery; the newer version's own
event copies it), `gone` (deleted before delivery), `ignored`, `retried`.

- Uploads are capped at 10 MB by the application, so a single R2 write is
  enough (R2's single-write limit is far higher). Raise this if that cap changes.

- `retried` in the logs: transient R2 errors. Retries back off 1, 2, 4 …
  minutes up to 15, 10 times (about 1 h 45 min), then the message goes to
  `uploads-backup-dlq` and the daily job copies the object.
- `unverified` > 0: same size, no common hash. rclone may also fall back to size for these, so they stay unresolved until compared by content (`rclone check --download` on those keys).
- Keys are never reused: each upload's key carries a random UUID (`FileUploadService`), so `superseded` should stay at 0; `gone` means the application deleted the file before its backup.
- `changed` > 0: an uploads object was overwritten under the same key. The
  backup keeps the original. Investigate as for the copy job.
- To stop it: remove the queue consumer trigger (or the event notification).
