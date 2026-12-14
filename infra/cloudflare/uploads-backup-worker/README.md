# Uploads backup Worker

Copies every new object of the uploads bucket (Cloudflare R2) into the backup
bucket (90-day bucket lock) within seconds, from R2 event notifications.
The GitHub job `.github/workflows/uploads-backup-copy.yml` stays as the daily
safety net and the full check (`docs/runbooks/disaster-recovery.md` § 4.1).

- **Two paths, one code base.** The **hourly Cron Trigger** (`17 * * * *`) is the
  free-plan path: it lists both buckets and copies whatever the backup lacks
  (RPO <= 1 h, no Workers Paid needed). The **event notification + queue** is
  optional and gives seconds; buy Workers Paid only if that matters.
- **No access keys.** Both buckets are Worker bindings.
- **Never deletes, never overwrites.** An object already in the backup is
  skipped; different content under an existing key is counted as `changed`,
  logged and left alone.
- **No object key in any log.** Keys can carry a patient's words; the Worker
  logs counts only.

## Free plan: hourly cron (the path in use)

Dashboard steps to deploy this code (Workers & Pages):

1. **Workers & Pages** -> `uploads-backup-worker` -> **Edit code** -> replace
   with the whole of `src/index.js` -> **Deploy**.
2. **Settings** -> **Triggers** -> **Cron Triggers** -> **Add** -> `17 * * * *`.
3. Verify: **Logs** (observability on) shows `uploads-backup-sweep {...}` once
   an hour; or upload a test file on dev and see `copied` >= 1 in the next
   run, then the object in the backup bucket within the hour.

Designed for the free-plan limits: 50 subrequests per invocation (the sweep
spends at most 45: one per list page of up to 1000 keys per bucket, two per
copy: read source, write backup) and 10 ms CPU (bodies are streamed, not read).
It keeps no state: a run that stops on its budget (`stoppedOnBudget: 1`) is
resumed by the next hour, because what it copied is no longer missing. Roughly
20 new objects per hour fit when the buckets are small; a larger backlog
drains over several hours, and the GitHub copy job stays the full check. The
scan restarts from the first key each run, so with tens of thousands of
objects the queue path (Workers Paid) or a higher `CRON_MAX_OPERATIONS`
variable (paid plans allow 1000) is advised.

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
`changed` (different size under the same key: logged, never overwritten),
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
