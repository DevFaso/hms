# ClamAV: malware scan of uploads

Every file a user uploads is scanned with ClamAV before the application keeps
or reads it. The backend talks to a `clamd` daemon over TCP (the `INSTREAM`
command); this page is how to run that daemon on Railway and how the backend
behaves around it. The upload path itself (content check, limits, quarantine
table) is in [upload-malware-scanning.md](upload-malware-scanning.md).

## How the backend uses it

| Setting (env) | Default | Meaning |
|---|---|---|
| `app.upload.scan.clamav.host` (`CLAMAV_HOST`) | blank | The clamd host. Blank: no scanning, one `WARN` at start-up |
| `app.upload.scan.clamav.port` (`CLAMAV_PORT`) | `3310` | The clamd TCP port |
| `app.upload.scan.clamav.timeout-ms` (`CLAMAV_TIMEOUT_MS`) | `10000` | Deadline of one whole scan: address lookup, connection, sending the file and the answer. Past it the upload gets the 503 |
| `app.upload.scan.clamav.stream-max-length` (`CLAMAV_STREAM_MAX_LENGTH`) | `25MB` | Longest stream sent; keep it at or below clamd's `StreamMaxLength` (25M by default) |

With `CLAMAV_HOST` set:

- Every file of every upload endpoint is scanned in `UploadAdmissionInterceptor`
  (through `UploadScanGate`) **before** the handler runs, so a refused file is
  never stored, parsed or linked. `UploadMalwareScanCoverageGuardTest` fails
  the build if an upload endpoint is added that the scan does not see.
- **Infected**: 400, "This file was refused by the security check." (EN/FR/ES).
  An audit row `SECURITY_ALERT_TRIGGERED` ("Upload refused by the malware
  scan") records the upload kind, the size and a SHA-256 of the file name, never
  the file, its name or the signature. The signature name is in the backend log
  (`[UPLOAD] clamd refused ...`).
- **clamd unreachable, too slow, or an error reply**: 503 with `Retry-After: 30`,
  "The security check of files is unavailable right now. Nothing was saved...".
  The upload **fails closed**: nothing is kept.
- **Longer than the stream limit**: 400, "This file is too large for the
  security check." (cannot happen with today's 10 MB upload limit and the
  default 25 MB stream limit).
- **What "clean" means.** clamd answers `OK` for a file it scanned up to its
  own limits and no further: archives nested deeper than `MaxRecursion`, more
  files than `MaxFiles`, members larger than `MaxFileSize`, or more than
  `MaxScanSize` of unpacked data are passed over in silence, not reported (the
  defaults since ClamAV 0.103 are generous for the 10 MB uploads accepted
  here). Setting `AlertExceedsMax yes` in `clamd.conf` turns those into a
  `Heuristics.Limits.Exceeded` detection, which the backend then refuses like
  any other; that refuses some legitimate large archives, so it is a choice to
  make per environment, not a default.
- The stored copy is settled again by `UploadLedger.record` without a second
  scan (same SHA-256 in the same request). A file that reached the store some
  other way is scanned there and removed when it is not clean.

Without `CLAMAV_HOST` uploads behave as before: nothing is scanned, the
records carry the engine `none`.

### Health

`GET /api/actuator/health/clamav` (super-admin, or the details of
`/api/actuator/health` when signed in as one):

- `UP` with `version`, clamd's version line: `ClamAV 1.4.x/<db version>/<db date>`.
  The date is the age of the signatures: if it stops moving, freshclam is stuck.
- `UNKNOWN` with `reachable=false` when clamd does not answer, or
  `configured=false` when `CLAMAV_HOST` is blank.

A health call never talks to clamd itself: it answers the last result at once,
and a background probe (2 s budget) refreshes it at most every 30 seconds. So
a hung clamd never slows `/api/actuator/health`; the first call after a start
answers `UNKNOWN` ("checking") until that probe has finished.

It never reports `DOWN`, on purpose: `/api/actuator/health` is the Railway
deploy check and the "prod down" probe, and a clamd outage must not fail a
deploy or report the API down. It only stops uploads (503). Alert on the
component instead (`status != UP`), or on a burst of 503s on upload paths.

## Deploying clamd on Railway

One service per environment (dev, prod), **private networking only**.

1. In the environment's project: **New service → Docker image** →
   `clamav/clamav:stable` (or pin a version, `clamav/clamav:1.4`). The image
   runs both `freshclam` (signature updates) and `clamd` (the scanner, TCP 3310).
2. Name the service `clamav`. Its private address is then
   `clamav.railway.internal`.
3. **Networking: do not generate a public domain and add no TCP proxy.** clamd
   has no authentication; it must only be reachable on the private network.
   Check under Settings → Networking that only the private address is listed.
4. **Volume**: mount one at `/var/lib/clamav` (1 GB is enough). Without it every
   deploy downloads the full signature set again (about 300 MB) and clamd takes
   longer to come up; the signature mirror also rate-limits repeated full
   downloads from one address.
5. **Memory**: give the service **3 GB**. clamd holds the signatures in memory,
   about 1.2–1.6 GB with the default set, and on a signature reload it builds
   the new engine beside the old one, so it peaks near twice that for a minute.
   Below about 2 GB it is killed during a reload or at start. To stay near
   1.5 GB instead, set `ConcurrentDatabaseReload no` in `clamd.conf` (step 7): scans
   then wait during each reload (a few tens of seconds, a few times a day), and
   uploads that wait longer than `CLAMAV_TIMEOUT_MS` get the 503.
6. Wait for the first start: freshclam downloads the databases, then clamd
   loads them (one to three minutes). The log ends with
   `clamd[...]: Listening daemon` / `TCP: Bound to [...]:3310`.
7. Private networking on Railway may be IPv6 only. If the backend gets
   `Connection refused` or a timeout while the clamav log shows clamd
   listening, clamd is probably bound to IPv4 only: build the service from a
   two-line Dockerfile instead of the bare image, so it listens on IPv6 too:

   ```dockerfile
   FROM clamav/clamav:1.4
   RUN printf 'TCPAddr ::
StreamMaxLength 25M
' >> /etc/clamav/clamd.conf
   ```

   (`::` accepts IPv6 and, on a dual-stack host, IPv4.) The same file is where
   `ConcurrentDatabaseReload no` goes.
8. On the **backend** service of the same environment set:

   ```
   CLAMAV_HOST=clamav.railway.internal
   CLAMAV_PORT=3310
   CLAMAV_TIMEOUT_MS=10000
   ```

   and redeploy. The log line `[UPLOAD] uploads are scanned by clamd at ...`
   replaces the `CLAMAV_HOST is not set` warning.
9. Check: `/api/actuator/health/clamav` is `UP` with a recent signature date;
   upload a small PDF (accepted); upload a `.txt` file holding the EICAR test
   string as a patient document (see below): it is refused with the
   security-check message, and an audit row `SECURITY_ALERT_TRIGGERED` appears.

Roll out on dev first. Prod order: clamd service up and healthy, **then**
`CLAMAV_HOST` on the backend. Rollback: remove `CLAMAV_HOST` and redeploy the
backend (uploads keep working, unscanned).

### Testing with EICAR

EICAR is the standard anti-malware **test string**, harmless by design, that
every scanner reports (`Eicar-Test-Signature`). Use it to check the chain; never
use real malware. Write it into a file on the machine you upload from (your own
antivirus may quarantine the file, which is the point) — the string is on
eicar.org. The repository never holds it whole: the tests assemble it at run
time (`FakeClamd.eicar()`).

## Signature updates (freshclam)

- `freshclam` runs inside the same container as a daemon and checks for new
  signatures **12 times a day** by default (`Checks 12` in `freshclam.conf`).
  Do not raise it above 24: the mirror (a CDN) blocks clients that poll too
  often.
- It downloads small daily diffs (`.cdiff`), not the full set, as long as the
  volume keeps the previous databases.
- After an update freshclam tells clamd to reload (`NotifyClamd`); clamd swaps
  the engine without a restart (see the memory note above).
- The signature date in the health check is the way to see it working. An age
  over two days means freshclam is failing: look for `freshclam` errors in the
  service log (blocked by the mirror, disk full on the volume, DNS).
- New image versions: redeploy the service with the new tag; the volume keeps
  the databases.

## Files scanned before ClamAV

Files stored while no scanner was configured are recorded with
`scan_engine = 'none'`. To have them scanned, see "The scanner hook"
in [upload-malware-scanning.md](upload-malware-scanning.md): mark them
`PENDING`, and `UploadRescanScheduler` scans them (50 every 5 minutes). Those
files are not served until scanned, so do it off-hours or in slices.

## Troubleshooting

| Symptom | Likely cause |
|---|---|
| Every upload answers 503 "security check unavailable" | clamd down, still loading, or not reachable: health shows `reachable=false`; check the clamav service log and step 7 |
| 503s only around a few minutes a day | signature reload with `ConcurrentDatabaseReload no`, or clamd short of memory: raise to 3 GB |
| clamav service restarts in a loop | out of memory at start or reload: 3 GB |
| Signature date in health does not move | freshclam failing: service log; volume full; mirror rate limit |
| A clean file is refused (false positive) | the backend log names the signature; report it to ClamAV, and meanwhile the user can send the file in another format |
