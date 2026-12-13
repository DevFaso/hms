# Patient search through the blind indexes: performance check

`PatientSearchPerformanceIT` (hospital-core), run on 2026-12-08 with the change that introduced it.

## What is measured

- 50 000 made-up patients over 5 hospitals, each with an account and one registration; 646 011 name
  search tokens (about 13 per patient).
- A skewed register: one family name on 12 % of the patients (1 229 of them at the measured
  hospital), eleven more common names, then a long tail of rare ones.
- PostgreSQL 16 built by the changelog (so with V536), statistics refreshed after seeding.
- Each figure is one search as the server makes it: a read-only transaction, the candidate lookups,
  the rows read, checked against what was typed, ranked and paged. 10 warm-up runs, then the median
  and the 95th percentile of 40 runs.

Run it with `HMS_PERF_TESTS=true ./gradlew :hospital-core:test --tests "*PatientSearchPerformanceIT"`.
It is not in the CI shards (seeding takes 8 to 25 minutes). With
`HMS_PERF_JDBC_URL=jdbc:postgresql://…` it runs against a database that is kept and seeds it once.

## The machine it ran on

A Windows developer machine, PostgreSQL in Docker Desktop (every statement crosses the port proxy),
all 20 logical processors at 100 % from other builds during the whole run. The check measures that
first: **an empty read-only transaction around `SELECT 1` took 17.7 ms (median) and 71.3 ms (p95)**.
That floor is in every figure below, once per search.

The check asserts the budgets only where that floor is at most 5 ms; here it reported and skipped
the assertions. The budgets are therefore **not confirmed by this run**: six of the nine lines are
inside their budget even with the floor, three are over by less than the floor's own spread or, for
the duplicate check, with a database time well inside it. They are to be confirmed by one run on a
quiet Linux host before the indexes are read anywhere real.

## Result

| Search | Budget (p95) | p95 | Median | Time inside the database (median, sum of its statements) |
|---|---|---|---|---|
| (no search: an empty read-only transaction) | | 71.3 ms | 17.7 ms | 0.1 ms |
| Start of the most common family name, « oue » (1 229 matches, capped at 200) | 300 ms | 144.2 ms | 90.1 ms | 17 ms |
| Rare whole name | 100 ms | **118.7 ms** | 48.9 ms | 16 ms |
| Two words, both common | 200 ms | 167.7 ms | 97.5 ms | 36 ms |
| Two words, both rare | 200 ms | 85.7 ms | 42.7 ms | 16 ms |
| Phone number, eight digits | 50 ms | 40.1 ms | 24.0 ms | under 1 ms |
| Record number | 50 ms | **63.9 ms** | 38.4 ms | 4 ms |
| E-mail address | 50 ms | 45.8 ms | 21.4 ms | under 1 ms |
| Duplicate check of a registration (two name searches, birth dates near, family and birth date, phone) | 300 ms | **414.4 ms** | 237.9 ms | 93 ms |

The time inside the database is the server's own duration of each statement
(`log_min_duration_statement = 0` during the run), added up per search:

| Statement | Median | p95 |
|---|---|---|
| Name lookup, one word (from its token) | 2.5 ms | 36.7 ms |
| Name lookup, two words | 21.0 ms | 66.3 ms |
| Record number typed into the name box (`LOWER(mrn) LIKE`, the registrations of the hospital) | 13.6 ms | 22.2 ms |
| Record number, exact | 3.9 ms | 4.1 ms |
| The 200 candidate rows, read by id | 1.2 ms | 1.7 ms |
| Duplicate check: born within a day (unchanged by this work) | 16.8 ms | 21.9 ms |
| Duplicate check: family entry and birth date | 6.6 ms | 11.0 ms |

## What the check changed

Three things were found by it and fixed in the same change.

1. **No index on a registration's patient.** The entity declares `idx_phr_patient`; no migration
   created it. Every patient search looks a registration up by its patient, so a database built by
   the migrations read the whole registration table once per candidate: the start of the most
   common name took 8 to 28 seconds. V536 creates the index. The search that compares the columns
   has the same lookup and gains the same way.
2. **One statement with a switch per criterion.** The first form was a single query with
   `(:x IS NULL OR …)` for each optional criterion. PostgreSQL plans a prepared statement once for
   every value after a few runs; with the criteria that were off still in the text it expected next
   to no patient and read all 50 000 before looking at a token (350 ms median for « oue », 205 ms
   for a rare name). The lookup is now put together from the criteria that were asked
   (`PatientIndexCandidates`) and starts from the row that is looked up: the token, the
   registration, or the patient.
3. **Candidates in order of registration.** Asked for the newest 200, the database had to read
   every holder of a common name before keeping 200. The name lookup now takes them in id order,
   which is the order the token index gives: it stops at 200 matches in scope (1 025 token rows read
   for « oue » instead of 12 200). Which 200 are shown when a search is capped is of no meaning; the
   screen asks to refine. A record-number lookup is not ordered at all, because an order made the
   database walk every registration.

The plan the database keeps for the name lookup, run for « oue » (asserted by the check: from the
token's primary key, the registration by `idx_phr_patient`, no table read whole):

```
Limit (actual rows=201)
  -> Group
       -> Nested Loop Semi Join (actual rows=201)
            -> Nested Loop (actual rows=1025)
                 -> Index Only Scan using pk_patient_search_tokens on patient_search_tokens t0 (actual rows=1025)
                 -> Index Scan using patients_pkey on patients p (loops=1025)
            -> Index Scan using idx_phr_patient on patient_hospital_registrations r (loops=1025)
Execution Time: 4.995 ms
```

## Known costs left

- **The record number typed into the name box** is still compared as text on every registration of
  the hospital (13.6 ms here, growing with the register). It is the largest part of a name search's
  database time. It goes when the record number gets its own index entry (a later PR of the same
  work).
- **Two common words** (21 ms): the lookup starts from the longer word's token and keeps the
  patients that hold the other; it does not know which word is the rarer.
- **During an index-key rotation** a word has one token per key; the lookup then cannot stop at 200
  and reads every holder (76 ms inside the database for « oue »), until the rebuild ends.
- **Rows are not encrypted yet.** Reading 200 candidate rows costs 1.2 ms; when the identifier
  columns are encrypted, decrypting them is added to every search and is to be measured then.
- **Seeding** 50 000 patients through the entities took 494 s for the last 10 500 on this machine
  (about 21 patients a second), each save writing its index entries and about 13 tokens.
