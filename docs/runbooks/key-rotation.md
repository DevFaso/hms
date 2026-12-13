# Encryption key rotation

How to rotate the two application encryption keys with the versioned key ring:

| Ring | Protects | Stored format |
|---|---|---|
| Field encryption | every `@Convert(converter = EncryptedStringConverter.class)` column, the sealed notification arguments, the mobile push tokens | `gcm2:<keyId>:…` (keyed) and `gcm1:…` (from before key ids) |
| TOTP secrets | `UserMfaEnrollment.totp_secret`, `pending_totp_secret` | `ENC2:<keyId>:…` (keyed) and `ENC:…` (from before key ids) |

The two rings are independent: rotate one, the other, or both.

A third ring, the **index key** ring, holds no encryption key and protects no ciphertext: its keys make
the blind index of identifiers (a keyed hash). It is configured the same way and rotated differently;
see "Index key" below.

This runbook names variables only. Never paste a key value into a ticket, a pull request, a chat, a
log or this file.

## How the ring works

- Each stored value carries the id of the key that encrypted it. Decryption picks the key by that id.
- Values written before key ids existed carry no id. They are read with the key that already existed
  (`APP_ENCRYPTION_KEY`, `TOTP_ENCRYPTION_KEY`), whose id in the ring is `legacy`.
- Encryption always uses the **active** key. Every other key in the ring is for decryption only.
- With no new variable set, the existing key is the only key and the active one, and the application
  reads and writes exactly what it did before. Nothing has to be configured to deploy this.
- While `legacy` is the active key, new values keep the format from before key ids, so a build from
  before the key ring can still read them. The keyed format appears only once another key is made active.

## Variables

| Variable | Ring | Meaning |
|---|---|---|
| `APP_ENCRYPTION_KEY` | field | The key that already exists (Base64 of 32 bytes). Its id is `legacy`. Unchanged. |
| `APP_ENCRYPTION_KEYS` | field | Further keys: `id:base64,id:base64`. Optional. |
| `APP_ENCRYPTION_ACTIVE_KEY_ID` | field | The id new values are encrypted under. Blank means `legacy`. Optional. |
| `TOTP_ENCRYPTION_KEY` | TOTP | The key that already exists (64 hex characters). Its id is `legacy`. Unchanged. |
| `TOTP_ENCRYPTION_KEYS` | TOTP | Further keys: `id:hex,id:hex`. Optional. |
| `TOTP_ENCRYPTION_ACTIVE_KEY_ID` | TOTP | The id new secrets are encrypted under. Blank means `legacy`. Optional. |
| `APP_ENCRYPTION_STARTUP_CHECK` | both | `warn` (default), `strict` or `off`. See "Startup check". |
| `APP_INDEX_KEY` | index | The index key (Base64 of 32 bytes). Its id is `legacy`. Optional until identifier encryption is switched on. |
| `APP_INDEX_KEYS` | index | Further index keys: `id:base64,id:base64`. Optional. |
| `APP_INDEX_ACTIVE_KEY_ID` | index | The id new index entries are made under. Blank means `legacy`. Optional. |
| `APP_ENCRYPTION_IDENTIFIERS_ENABLED` | field | `true` writes the identifier columns encrypted. Default `false`. Requires an index key. |

Key ids: 1 to 32 letters, digits or hyphens (for example `2026-12` or `k2`). `legacy` is reserved.
An id is never reused for a different key.

A malformed key, a duplicate id, or an active id that is not in the ring stops the application at
startup, with a message that names the variable and the id and never the key.

Generate a key on your own machine and put it straight into the secret store:

```bash
openssl rand -base64 32   # one field-encryption key
openssl rand -hex 32      # one TOTP key
openssl rand -base64 32   # one index key: a new value, never a copy of an encryption key
```

## Endpoints

Both are for `ROLE_SUPER_ADMIN` only and answer with key ids, table and column names and counts.

| Call | What it does |
|---|---|
| `GET /api/super-admin/encryption-keys/usage` | Scans the encrypted columns and reports, per ring: the active id, the configured ids, the ids the data names, `missingKeyIds` (named by data, not configured) and `staleKeyIds` (configured, not active, still used by data). |
| `POST /api/super-admin/encryption-keys/re-encrypt?maxRows=N` | Moves up to `N` values (default 5 000, at most 100 000) from older keys to the active key. Returns an `outcome`. |
| `GET /api/actuator/health/encryptionKeyRing` | The result of the last scan, in the health details (shown to `SUPER_ADMIN`). |

The usage scan reads every encrypted table. Run it outside peak hours on a large database.

## Rotation procedure

Do dev first, end to end, then prod. Take a database backup (or confirm the last point-in-time
recovery window) before step 3 on prod.

1. **Stage the new key.** Add it to the list, leave the active id alone, deploy.

   - `APP_ENCRYPTION_KEYS` = `<newId>:<new key>` (append to the list if it already has entries)
   - `APP_ENCRYPTION_KEY` stays as it is.
   - `APP_ENCRYPTION_ACTIVE_KEY_ID` stays unset.

   Every running instance can now decrypt with the new key, and none writes with it yet. This is
   what makes the next step safe during a rolling deploy.

2. **Check.** `GET …/encryption-keys/usage`: the new id is in `configuredKeyIds`, `missingKeyIds` is
   empty.

3. **Make it active.** Set `APP_ENCRYPTION_ACTIVE_KEY_ID` = `<newId>`, deploy. New and updated values
   are now written as `gcm2:<newId>:…`. Existing values still read with their own key.

4. **Re-encrypt.** Call `POST …/encryption-keys/re-encrypt` and repeat until the outcome is
   `COMPLETE`:

   | Outcome | Meaning | Do |
   |---|---|---|
   | `COMPLETE` | Every value is on the active key. | Go to step 5. |
   | `PARTIAL` | The row limit ended the run. | Call again. |
   | `INCOMPLETE` | Some values were not moved: `missingKey` (their key id is not configured) or `unreadable` (they do not decrypt with their key), or a column's pass failed. | Put the missing key back in the list and call again. For `unreadable`, see "Troubleshooting". |
   | `ALREADY_RUNNING` (HTTP 409) | A run is in progress on that instance. | Wait and call again. |

   The run is safe to stop, repeat and run on several instances: a value is selected only while it is
   on a key other than the active one, and it is replaced only if it has not changed since it was
   read. Each run writes one `CONFIGURATION_CHANGED` audit event (entity `ENCRYPTION_KEY_RING`) with
   its counts and key ids.

5. **Confirm.** `GET …/encryption-keys/usage`: `referencedKeyIds` is the active id only and
   `staleKeyIds` is empty. Check `columnsNotScanned` and `unsupportedMappings` are empty too; a column
   listed there was not read, so the answer does not cover it.

6. **Retire the old key.** Only after step 5, and after the retention period of any backup you may
   still need to restore (a restored backup needs the key its values were written with):

   - Remove the old entry from `APP_ENCRYPTION_KEYS`.
   - To retire the `legacy` key itself, see the note below first.
   - Deploy this one with `APP_ENCRYPTION_STARTUP_CHECK=strict`, so that a value still naming the
     retired key stops the deploy instead of failing later on a read. Set it back to `warn` afterwards.

The TOTP ring follows the same six steps with `TOTP_ENCRYPTION_KEYS` and
`TOTP_ENCRYPTION_ACTIVE_KEY_ID`. The re-encryption call and the usage scan cover both rings at once.

### Retiring the `legacy` field key

`APP_ENCRYPTION_KEY` has a second use: the lookup index of the patient national unique identifier
(`patients.national_unique_id_hash`) is derived from it. That index does not rotate with the ring.
Keep `APP_ENCRYPTION_KEY` configured, even after every value has moved to another key, until the
index is rebuilt under a new key; removing it makes the identifier search and its duplicate check
unavailable. Rebuilding the index is a separate change.

`TOTP_ENCRYPTION_KEY` has no second use. To retire the legacy TOTP key, set the variable to an empty
value (the variable itself must stay defined on prod and dev, where it has no default) once
`TOTP_ENCRYPTION_ACTIVE_KEY_ID` names a key of `TOTP_ENCRYPTION_KEYS`. The same holds for
`APP_ENCRYPTION_KEY` on prod once the national-identifier index no longer needs it.

### Index key

The index key (`APP_INDEX_KEY`) is not an encryption key. Identifier columns (names, phone numbers,
e-mail addresses, record and policy numbers) are encrypted with the field ring like every other
column; because ciphertext cannot be compared, each identifier that is looked up or must be unique
also gets a **blind index**: `HMAC-SHA256(index key, label, normalised value)`, stored next to it as
`<keyId>.<hash>`. The index key is the key of that hash.

Rules:

- **A key of its own.** Never the value of `APP_ENCRYPTION_KEY`, of a key in `APP_ENCRYPTION_KEYS` or
  of a TOTP key, and never derived from one. The application refuses to start when an index key equals
  an encryption key.
- **Custody as for the field key**: in the secret store and in the custodian's backup, per environment.
  What its loss or exposure means is in `docs/security/key-management.md`.
- **Unset is allowed** while `APP_ENCRYPTION_IDENTIFIERS_ENABLED` is not `true`: nothing is indexed.
  With the switch on and no index key, or no field-encryption key, the application refuses to start.
- A malformed index key, a duplicate id or an unknown active id stops the start, with a message that
  names the variable and the id, never the key.

What rotating each ring does to the other:

- **Rotating the field key** (the procedure above) re-encrypts the identifier columns with the rest:
  they are found through the entity mappings. It does not touch the index: the index is made from the
  plain value, which re-encryption does not change.
- **Rotating the index key is a rebuild**, not a re-encryption: a hash cannot be moved to another key
  without the value it was made from. The steps are the same four words, with a different third one:
  1. **Stage**: add the new key to `APP_INDEX_KEYS`, deploy. The old key stays active.
  2. **Activate**: set `APP_INDEX_ACTIVE_KEY_ID`, deploy. New entries are made under the new key;
     lookups compute the hash under every key in the ring, so search and sign-in keep working.
  3. **Rebuild**: rewrite every index entry under the active key, from the decrypted value:
     `POST /api/super-admin/encryption-keys/rebuild-identifier-indexes?maxRows=N` (below), repeated
     until the outcome is `COMPLETE`.
  4. **Retire**: when the status report shows no row and no token on the old key
     (`identifierIndexes[].onAnotherKey = 0`, `tokensOnAnotherKey = 0`, and the old id is not in the
     `INDEX` ring's `referencedKeyIds`), remove it from the ring.

  Keep the window between 2 and 4 short and run it in a quiet period: during it, a unique index cannot
  see a duplicate written under the other key, and only the application's own checks cover that.

#### What is indexed, and the rebuild run

Patients are the first indexed table (migration V530). While an index key is configured, every patient
that is created or updated gets, in the same transaction:

- an index entry for the e-mail address, for each phone number (the whole number, and its national
  digits), for the family name and for the whole name, in `_bidx` columns of `clinical.patients`, and
  the id of the index key in `search_index_key_id`;
- its name search tokens in `clinical.patient_search_tokens`: one per word of the name and one per
  start of a word of 3 to 10 characters.

With no index key configured nothing is written, and every search compares the columns as it always
did.

#### When the patient search reads the indexes

Patient searches and lookups (the pickers, the reception duplicate check, the patient lookup, the EMPI
matcher's name block, FHIR `Patient` search) read the indexes instead of the columns when **both** hold:

1. an index key is configured, and
2. a rebuild run **on that instance** has gone over every patient and ended `COMPLETE`. The run that
   starts with the application does this; the log then says « Identifier indexes are complete: patient
   lookups and searches now read them ».

Until then the columns answer, so a patient written before the key was set is never missed. An instance
started with `APP_IDENTIFIER_INDEX_REBUILD_ON_STARTUP=false` reads the columns until the endpoint below
has returned `COMPLETE` on it. With `APP_ENCRYPTION_IDENTIFIERS_ENABLED=true` the indexes are read
whatever the run has said: an encrypted column cannot be compared.

A run is `COMPLETE` only when its last time over the patients left none to index. A row another writer
changed while the run was writing it is read again by the same run (up to three times over); rows still
changing after that make the run `PARTIAL`, and the reads stay on the columns.

**« Complete » is checked again while the application runs.** On every instance, every
`APP_IDENTIFIER_INDEX_RECHECK_MS` (one minute by default):

- the patients not indexed under the active key are counted. If there is one, the instance goes back to
  comparing the columns at once, logs « Identifier indexes are no longer complete », starts a rebuild
  run, and reads the indexes again when that run ends `COMPLETE`;
- every fifteenth time, the whole pass is made again. It also finds the rows whose entries no longer
  match their values (a rename by something that does not index leaves the key id in place, so the
  count cannot see it) and indexes them;
- any run that ends `PARTIAL` or `INCOMPLETE`, whoever started it, puts the reads back on the columns.

An instance started with `APP_IDENTIFIER_INDEX_REBUILD_ON_STARTUP=false` counts and goes back to the
columns, but starts no run: the endpoint below is what brings it back.

**Before the reads switch, every instance must run a build that indexes, with the index key.** A patient
registered or renamed by an instance that does not index (an older build, or an instance started without
the key during a rolling deployment) has no entry, and a lookup through the indexes on another instance
does not find it until the re-check above has seen it: up to a minute for a new patient, up to fifteen
for a rename. So:

1. deploy the build that indexes to every instance, still with no index key, and wait until no instance
   of the older build serves;
2. set the index key on every instance in the same deployment, and wait until no instance without the
   key serves before relying on the indexed reads;
3. check `patientSearchReadsIndexes` in the key-ring health details of each instance, and `notIndexed`
   and `outOfDate` at 0 in the usage report;
4. do not write patients' names, phone numbers or e-mail addresses with a statement written by hand; if
   it cannot be avoided, run the rebuild endpoint afterwards.

What changes for the desk when the indexes are read (the search boxes say so under the field):

| Before | Through the indexes |
|---|---|
| any part of a name finds it | the **start of a word** of the name, from 3 letters, words in any order; 1 or 2 letters find only a name that is exactly those letters |
| part of a phone number | the whole number, or its 8 national digits |
| part of an e-mail address | the whole address |
| every match is listed, in name order | at most 200 matches are read, ranked and put in name order; beyond that the screen asks to refine the search. A list with no criterion is in order of registration, newest first |
| the EMPI matcher scores every patient whose first or last name contains the text | at most 200 are scored: those that hold both names first, then those whose names start like both, then those that hold either; when more share the names, the log says « EMPI name block cut » |

The record number has its own entry (migration V531, see below).

The coverage rows are the second indexed table (migration V533): every `clinical.patient_insurances` row
that is created or updated gets an index entry of its policy number in `policy_number_bidx` (the entry
names its key itself; there are no tokens). **Nothing reads these entries yet** (the patients' entries are read by the patient search, see above). With an index
key configured, the lookups of a patient's policy by its number take the patient's coverage rows in
their scope and compare the stored number itself, the whole number whatever its case, as before. So a
lookup answers the same with and without an index key, and whatever the state of the entries: missing,
out of date, or made under a key that has left the ring. With no index key the lookups are the SQL
comparisons they always were.

The same migration lets the insurance identifiers be stored encrypted behind
`APP_ENCRYPTION_IDENTIFIERS_ENABLED`: the policy number, group number and subscriber name of a coverage,
the guarantor's name, phone number, e-mail address and address, the record number and policy number
kept on a bordereau line, and the member id and payer's answer of an eligibility check. With the switch
on, a value is encrypted when its row is next written; a row already there stays as it is until then,
and is read in either form. Turning the switch off again is safe for the same reason. The bordereau
exports (CSV, PDF) and the invoice PDF read these values through the application and print them as
before in both positions.

Rows written before the key was set, rows on a key that is no longer the active one, and rows whose
entries no longer match the values they hold, are indexed by one run:

- **At startup**, in the background, off the readiness path, when an index key is configured
  (`APP_IDENTIFIER_INDEX_REBUILD_ON_STARTUP=false` turns that off).
- **On request**: `POST /api/super-admin/encryption-keys/rebuild-identifier-indexes?maxRows=N`
  (super-admin; default 5 000 rows, at most 100 000). It answers with counts only: `examined`,
  `indexed`, `changedMeanwhile` (rows the application wrote during the run, left as written),
  `unreadable`, `failed`, and an `outcome`: `COMPLETE`, `PARTIAL` (it stopped at its row limit after
  indexing rows: run again), `INCOMPLETE` (some rows could not be indexed, or it stopped without
  indexing any: running it again will not help, look at `unreadable` and `failed`),
  `ALREADY_RUNNING` or `NOT_CONFIGURED` (both HTTP 409).

The run reads every row, makes its entries again from the values it holds and compares them with the
stored ones: a row is left alone when they are the same and under the active key, and indexed
otherwise. `examined` counts the rows that needed work, not the rows read. So the run is resumable
with no cursor, and it also repairs a row whose name, phone number or e-mail address was changed by
something that does not index: a build from before this feature (see Rolling back), or a statement
run by hand. It writes a row only where it still holds the values that were read, and writes one
audit event per run that found something. Running it twice in a row changes nothing the second time.

The run goes through the patients, then the coverage rows, then the accounts (`security.users`,
migration V532), and after the other tables the registrations, within one row limit; its answer lists each table in which it found something.

An account's e-mail address entry and phone number entry are unique. Where two accounts hold the same
address once case is set aside, or one number written two ways, only one of them can be indexed: the run
leaves the other as it is and counts it under `conflicts`, and the outcome is `INCOMPLETE`. Such
accounts are resolved by hand (one of them changes its address or number), and the next run indexes
them. `conflicts` must be 0 before `app.encryption.identifiers.enabled` is turned on.

A registration's record number is the last indexed table (migration V531): every
`clinical.patient_hospital_registrations` row that is created or updated gets the entry of its record
number in `mrn_bidx`, made within its hospital (the same number at two hospitals gives two entries) and
whatever its letter case. With an index key configured, the lookups by record number (the patient
search and the pickers, the registration desk, the appointment lists and searches, the invoice and
pharmacy queue searches, the FHIR identifier search and conditional create) find the rows through the
entry, and, while the switch is off, through the column as well; each lookup then keeps the rule it
always had on the number it reads back (exact, or any letter case). So with the switch off a lookup
answers the same with and without an index key, whatever the state of the entries. With no index key
the lookups are the SQL comparisons they always were.

The same migration lets the record number and the registration's copy of the patient's name be stored
encrypted behind `APP_ENCRYPTION_IDENTIFIERS_ENABLED`. Once the switch is on:

- a record number is found **only through its entry**: the run must have answered `COMPLETE` for
  `clinical.patient_hospital_registrations`, with `notIndexed`, `outOfDate` and `conflicts` at 0,
  before the switch is turned on;
- a record number typed into a search box is found typed whole, in any letter case; a part of it no
  longer finds it;
- the registration name is found through the patient's name it is a copy of.

Two active registrations cannot hold the same record number at one hospital (any letter case): the
database refuses the second entry as it refuses the second number. Where the run meets two such rows
left by older data, it indexes one, counts the other under `conflicts` and answers `INCOMPLETE`; one of
the two is corrected by hand, and the next run indexes it.

HL7 messages are not looked up here: the PID-3 and MRG-1 numbers go through the EMPI alias entries
(trimmed, any letter case; leading zeros are part of the number, as before).

`GET /api/super-admin/encryption-keys/usage` reports, under `identifierIndexes`, per table: `rows`,
`onActiveKey`, `onAnotherKey`, `notIndexed`, `outOfDate` (rows on the active key whose entries no
longer match their values: the next run redoes them), per identifier column how many rows hold a value and how
many hold its entry, and the token counts. The `INDEX` ring's `referencedKeyIds` are the key ids the
entries and tokens name; an id there that is no longer configured is reported as missing, like a
missing encryption key.

If the index key is removed while rows are indexed, a patient updated meanwhile loses its entries and
tokens (they could no longer follow its values) and is indexed again by the next run once a key is
back.

### Rolling back

- Before step 3: remove the staged entry. Nothing was written with it.
- After step 3: set `APP_ENCRYPTION_ACTIVE_KEY_ID` back to the previous id (or unset it for `legacy`)
  and **keep the new key in the list**: values already written with it still need it. Running the
  re-encryption then moves them back to the active key.
- **Hard precondition before rolling back past this release.** Once any value was written under the
  key ring (after step 3), do not redeploy a build from before it until the re-encryption back to
  `legacy` has reported `COMPLETE`. Such a build does not merely fail to read `gcm2:` and `ENC2:`
  values: its startup backfill and any entity save wrap the new-format values a second time, which
  damages them, and TOTP secrets stored in the new format stop working. Until the move back is
  `COMPLETE`, roll back by setting the active key id back instead, never by redeploying the old build.

- **A build from before the identifier indexes** (migration V530) can be redeployed: it ignores the
  index columns and the token table. It also does not keep them up to date, so patients it creates or
  updates are left without entries, or with the entries of their former values. The same holds for the
  coverage rows and `policy_number_bidx` (migration V533): the policy lookups compare the stored number
  and never the entry, so they answer correctly in the meantime. The patient search reads the
  patients' entries only on an instance that holds them complete (« When the patient search reads the
  indexes », above): after coming back to a build with the indexes, its startup run indexes what the
  older build left before that instance reads them. Check `outOfDate` and `notIndexed` in the usage
  report, and let the rebuild run (startup, or the endpoint) until both are 0.

## Startup check

`APP_ENCRYPTION_STARTUP_CHECK` decides what happens at startup when the stored data names a key id
that is not configured:

| Value | Behaviour |
|---|---|
| `warn` (default) | The scan runs in the background after startup. A missing id is logged as an error and listed under `missingKeyIds` in `/api/actuator/health/encryptionKeyRing`. A column the scan could not read is logged as a warning, by name, and listed under `scanGaps`; the status is then `UNKNOWN`, not `UP`. The boot is never held and the health status is never `DOWN`. |
| `strict` | The scan runs before the application accepts traffic. A missing id stops the boot, and so does a scan that did not read every encrypted column (a failed query, an attribute under `unsupportedMappings`): a value under the retired key can sit in what was not read. The message names what was not read. Slower on a large database: use it for the deploy that retires a key. |
| `off` | No scan at startup. The usage endpoint still runs one on request. |

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| Startup fails naming `…ACTIVE_KEY_ID` | The active id is not in the ring. | Add the key to the list, or correct the id. |
| Startup fails with "must decode to exactly 32 bytes" | A key was truncated or pasted with extra characters. | Set the variable again from the secret store. |
| Startup fails naming `APP_INDEX_KEY` or `APP_INDEX_KEYS` with "is also an encryption key" | The index key has the value of a field-encryption or TOTP key. | Generate a new index key; never copy an encryption key. |
| Startup fails naming `app.encryption.identifiers.enabled` and `APP_INDEX_KEY` | The switch is on and no index key is configured. | Set `APP_INDEX_KEY`, or turn the switch off. |
| Startup fails naming `app.encryption.identifiers.enabled` and `APP_ENCRYPTION_KEY` | The switch is on and no field-encryption key is configured: identifiers could not be encrypted. | Set `APP_ENCRYPTION_KEY` (or an active key in `APP_ENCRYPTION_KEYS`), or turn the switch off. |
| `missingKeyIds` is not empty | A key was removed while values still name it. | Put the key back under the same id. |
| `missingKeyIds` contains `(malformed)` | A stored value has a `gcm2:` / `ENC2:` prefix and no readable key id. It was not written by the application. | Find the rows by their prefix and correct them by hand. |
| `unreadable` > 0 in a re-encryption run | The value does not decrypt with the key of its id: the key under that id is not the one that wrote it, or the value is damaged. | Check the key under that id. The run leaves such values untouched. |
| Log line "Encryption key ring failure at path …" and a 500 | A direct read (backfill, push service) met a value whose key is missing or wrong. | As above; the log names the key id. |
| 500s on screens that load records, log line "Unhandled runtime exception … Error attempting to apply AttributeConverter" | An entity read met a value whose key is missing or wrong (Hibernate wraps the key-ring error, so the line above does not appear). | Look for `EncryptionKeyRingException` among the stack trace's causes; it names the key id. Then as above. |

## What is logged

Key ids, table and column names and counts. Never a key, a stored value, a decrypted value or a row id.
