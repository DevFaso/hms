-- =====================================================================
-- V680 — the days a stay held a bed (QA r101, R101-04).
--
-- An admission kept only the bed it holds now, so billing counted the
-- whole stay as bed days whether or not the patient ever had a bed: a
-- healthy newborn rooming in with the mother, with no cot of their own,
-- was billed hospital days. This table records each period a stay held
-- a bed (a structured bed, or the room typed as free text where the
-- hospital has no bed plan), so a newborn's bed-day line counts the
-- days in a cot of their own. Every other stay is billed as before.
--
-- BedAssignmentService stays the single writer: a period opens when the
-- stay takes a bed and closes when it leaves it (a move, an
-- unassignment, the discharge). At most one period is open per stay.
--
-- BACKFILL, from the dated history that exists:
--   1. A stay with completed transfer orders (clinical.transfer_orders,
--      V137) gets its periods from them: the bed it left from the
--      admission to the first move, then each destination bed from the
--      time its move was completed to the next one.
--   2. Every other stay that holds or held a bed (bed_id or a typed room)
--      has no dated history: it gets one period for its whole length.
--      Billing reads these for a newborn only, so this is harmless.
-- A NEWBORN's stay never gets an inferred cot period (review of #1672,
-- owner decision 2026-12-14): a cot period starts only at a dated event
-- (a completed transfer) and ends only at a dated one (the next move, a
-- recorded bed release, the discharge); a cot with no dated start, or
-- left with no dated end, gets no period and is not billed. A cot a
-- newborn still holds at the rollout with no open period is recorded
-- from the rollout (step 3), so its later nights are billed. The live
-- writer records every cot from the rollout on.
-- A stay with neither gets none. No invoice is touched.
--
-- Additive; guarded so a re-run adds nothing. Forward-only.
-- No DO block. V681–V682 are reserved for the same branch and unused.
-- =====================================================================
CREATE TABLE IF NOT EXISTS clinical.admission_bed_stays (
    id            UUID         NOT NULL,
    hospital_id   UUID         NOT NULL,
    admission_id  UUID         NOT NULL,
    -- NULL when the room was typed as free text (no structured bed).
    bed_id        UUID,
    bed_label     VARCHAR(100),
    started_at    TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    -- NULL while the stay still holds the bed.
    ended_at      TIMESTAMP WITHOUT TIME ZONE,
    created_at    TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    updated_at    TIMESTAMP WITHOUT TIME ZONE NOT NULL,

    CONSTRAINT pk_admission_bed_stays PRIMARY KEY (id),
    CONSTRAINT fk_bed_stay_hospital  FOREIGN KEY (hospital_id)
        REFERENCES hospital.hospitals (id),
    CONSTRAINT fk_bed_stay_admission FOREIGN KEY (admission_id)
        REFERENCES public.admissions (id),
    CONSTRAINT fk_bed_stay_bed       FOREIGN KEY (bed_id)
        REFERENCES hospital.beds (id)
);

CREATE INDEX IF NOT EXISTS idx_bed_stay_by_admission
    ON clinical.admission_bed_stays (admission_id, started_at);

-- A stay lies in one bed at a time.
CREATE UNIQUE INDEX IF NOT EXISTS uk_bed_stay_open_per_admission
    ON clinical.admission_bed_stays (admission_id)
    WHERE ended_at IS NULL;

-- 1. Stays with completed transfers: one period per bed, dated by the moves.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
WITH stays AS (
    SELECT a.id, a.hospital_id, a.bed_id,
           a.admission_type = 'NEWBORN' AS newborn,
           a.admission_date_time AS admitted_at,
           LEFT(NULLIF(BTRIM(a.room_bed), ''), 100) AS room,
           a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE') AS still_open,
           -- A dated end of the stay: the discharge or the cancellation, never an edit.
           COALESCE(a.actual_discharge_date_time, a.cancelled_at) AS dated_end,
           GREATEST(a.admission_date_time,
                    COALESCE(a.actual_discharge_date_time, a.cancelled_at, a.updated_at, a.admission_date_time))
               AS closed_at,
           GREATEST(a.admission_date_time, COALESCE(a.updated_at, a.admission_date_time)) AS touched_at
    FROM public.admissions a
    WHERE NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s WHERE s.admission_id = a.id)
), moves AS (
    SELECT t.admission_id, t.from_bed_id, t.to_bed_id, t.completed_at,
           ROW_NUMBER() OVER w AS seq,
           LEAD(t.completed_at) OVER w AS next_at
    FROM clinical.transfer_orders t
    WHERE t.status = 'COMPLETED' AND t.completed_at IS NOT NULL
    WINDOW w AS (PARTITION BY t.admission_id ORDER BY t.completed_at, t.id)
), dated AS (
    -- The bed the stay lay in before its first move: its start is the admission, which is not a
    -- dated placement, so a newborn gets no such period.
    SELECT s.hospital_id, s.id AS admission_id, m.from_bed_id AS bed_id, NULL::VARCHAR AS bed_label,
           s.admitted_at AS started_at, m.completed_at AS ended_at
    FROM moves m
    JOIN stays s ON s.id = m.admission_id
    WHERE m.seq = 1 AND m.from_bed_id IS NOT NULL AND m.completed_at > s.admitted_at AND NOT s.newborn
    UNION ALL
    -- Each destination, from its move to the next one; the last one to the end of the stay
    -- (still held when the stay is open and holds that bed).
    SELECT s.hospital_id, s.id, m.to_bed_id,
           CASE WHEN m.next_at IS NULL AND s.bed_id = m.to_bed_id THEN s.room END,
           GREATEST(s.admitted_at, m.completed_at),
           CASE
               -- A newborn's cot ends only at a dated event, the earliest of: the recorded release of
               -- the bed (ADMISSION_BED_RELEASED) after the move, the next move, the dated end of the
               -- stay. Decided before anything else: a release is not bypassed by a later move or by
               -- the same cot being assigned again. With none, the period is open (kept only when the
               -- stay still holds that cot, below).
               WHEN s.newborn THEN LEAST(
                   (SELECT MIN(r.event_timestamp) FROM support.audit_event_logs r
                     WHERE r.event_type = 'ADMISSION_BED_RELEASED'
                       AND r.target_resource_id = s.id::text
                       AND r.event_timestamp >= m.completed_at),
                   -- (LEAST and GREATEST ignore a NULL: each bound is NULL when it does not exist.)
                   CASE WHEN m.next_at IS NOT NULL THEN GREATEST(s.admitted_at, m.next_at) END,
                   CASE WHEN s.still_open OR s.dated_end IS NULL THEN NULL
                        ELSE GREATEST(m.completed_at, s.dated_end) END)
               WHEN m.next_at IS NOT NULL THEN GREATEST(s.admitted_at, m.next_at)
               WHEN s.still_open AND s.bed_id = m.to_bed_id THEN NULL
               WHEN s.still_open THEN GREATEST(s.admitted_at, m.completed_at, s.touched_at)
               ELSE GREATEST(s.admitted_at, m.completed_at, s.closed_at)
           END
    FROM moves m
    JOIN stays s ON s.id = m.admission_id
)
SELECT gen_random_uuid(), d.hospital_id, d.admission_id, d.bed_id, d.bed_label, d.started_at, d.ended_at,
       NOW(), NOW()
FROM dated d
JOIN stays s ON s.id = d.admission_id
-- A newborn's cot left with no dated end is not recorded (no line), rather than guessed.
WHERE d.ended_at IS NOT NULL OR NOT s.newborn OR (s.still_open AND s.bed_id = d.bed_id);

-- 2. Every other stay with a bed or a typed room: one period for its whole length. Not a newborn's:
--    its cot would start at the admission, which is not a dated placement, and its typed room is
--    the mother's.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
SELECT gen_random_uuid(), a.hospital_id, a.id, a.bed_id, LEFT(BTRIM(a.room_bed), 100),
       a.admission_date_time,
       CASE
           WHEN a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE') THEN NULL
           ELSE GREATEST(a.admission_date_time,
                         COALESCE(a.actual_discharge_date_time, a.cancelled_at, a.updated_at, a.admission_date_time))
       END,
       NOW(), NOW()
FROM public.admissions a
WHERE (a.bed_id IS NOT NULL OR NULLIF(BTRIM(a.room_bed), '') IS NOT NULL)
  AND a.admission_type <> 'NEWBORN'
  AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s WHERE s.admission_id = a.id);

-- 3. A cot held across the rollout (review of #1672): an open newborn stay that holds a structured
--    cot and has no open period after the backfill (a direct assignment, or a cot assigned again
--    after a release) is in that cot from now, never earlier. Its nights from the rollout on are
--    billed; no past night is inferred.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
SELECT gen_random_uuid(), a.hospital_id, a.id, a.bed_id, LEFT(NULLIF(BTRIM(a.room_bed), ''), 100),
       GREATEST(a.admission_date_time, LOCALTIMESTAMP), NULL, NOW(), NOW()
FROM public.admissions a
WHERE a.admission_type = 'NEWBORN'
  AND a.bed_id IS NOT NULL
  AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
  AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s
                   WHERE s.admission_id = a.id AND s.ended_at IS NULL);
