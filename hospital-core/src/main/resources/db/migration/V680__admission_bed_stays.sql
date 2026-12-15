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
-- BACKFILL.
-- A NEWBORN's stay gets no historical period at all (review of #1672,
-- owner decision 2026-12-15): billing reads these periods for a newborn,
-- and no past cot night is reconstructed or inferred. Only step 3
-- applies: a newborn who holds a structured cot at the rollout is in it
-- from the rollout. Newborn cot nights before the rollout are never
-- billed by the system (manual correction at the desk if ever needed).
-- Every other stay (billing never reads its periods) keeps its history:
--   1. A stay with completed transfer orders (clinical.transfer_orders,
--      V137) gets its periods from them: the bed it left from the
--      admission to the first move, then each destination bed from the
--      time its move was completed to the next one.
--   2. Every other stay that holds or held a bed (bed_id or a typed room)
--      gets one period for its whole length.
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

-- 1. Stays with completed transfers (never a newborn's): one period per bed, dated by the moves.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
WITH stays AS (
    SELECT a.id, a.hospital_id, a.bed_id,
           a.admission_date_time AS admitted_at,
           LEFT(NULLIF(BTRIM(a.room_bed), ''), 100) AS room,
           a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE') AS still_open,
           GREATEST(a.admission_date_time,
                    COALESCE(a.actual_discharge_date_time, a.cancelled_at, a.updated_at, a.admission_date_time))
               AS closed_at,
           GREATEST(a.admission_date_time, COALESCE(a.updated_at, a.admission_date_time)) AS touched_at
    FROM public.admissions a
    WHERE a.admission_type <> 'NEWBORN'
      AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s WHERE s.admission_id = a.id)
), moves AS (
    SELECT t.admission_id, t.from_bed_id, t.to_bed_id, t.completed_at,
           ROW_NUMBER() OVER w AS seq,
           LEAD(t.completed_at) OVER w AS next_at
    FROM clinical.transfer_orders t
    WHERE t.status = 'COMPLETED' AND t.completed_at IS NOT NULL
    WINDOW w AS (PARTITION BY t.admission_id ORDER BY t.completed_at, t.id)
)
-- The bed the stay lay in before its first move.
SELECT gen_random_uuid(), s.hospital_id, s.id, m.from_bed_id, NULL,
       s.admitted_at, m.completed_at, NOW(), NOW()
FROM moves m
JOIN stays s ON s.id = m.admission_id
WHERE m.seq = 1 AND m.from_bed_id IS NOT NULL AND m.completed_at > s.admitted_at
UNION ALL
-- Each destination, from its move to the next one; the last one to the end of the stay
-- (still held when the stay is open and holds that bed).
SELECT gen_random_uuid(), s.hospital_id, s.id, m.to_bed_id,
       CASE WHEN m.next_at IS NULL AND s.bed_id = m.to_bed_id THEN s.room END,
       GREATEST(s.admitted_at, m.completed_at),
       CASE
           WHEN m.next_at IS NOT NULL THEN GREATEST(s.admitted_at, m.next_at)
           WHEN s.still_open AND s.bed_id = m.to_bed_id THEN NULL
           WHEN s.still_open THEN GREATEST(s.admitted_at, m.completed_at, s.touched_at)
           ELSE GREATEST(s.admitted_at, m.completed_at, s.closed_at)
       END,
       NOW(), NOW()
FROM moves m
JOIN stays s ON s.id = m.admission_id;

-- 2. Every other stay with a bed or a typed room (never a newborn's): one period for its whole length.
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

-- 2b. An open stay (never a newborn's) whose current structured bed has no open period, e.g. moved
--     by a transfer and then directly assigned another bed: that bed is held from the end of its last
--     recorded period (or the admission), so the bed stays linked to the stay's history.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
SELECT gen_random_uuid(), a.hospital_id, a.id, a.bed_id, LEFT(NULLIF(BTRIM(a.room_bed), ''), 100),
       GREATEST(a.admission_date_time,
                COALESCE((SELECT MAX(p.ended_at) FROM clinical.admission_bed_stays p WHERE p.admission_id = a.id),
                         a.admission_date_time)),
       NULL, NOW(), NOW()
FROM public.admissions a
WHERE a.admission_type <> 'NEWBORN'
  AND a.bed_id IS NOT NULL
  AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
  AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s
                   WHERE s.admission_id = a.id AND s.ended_at IS NULL);

-- 3. A cot held across the rollout: the only period a newborn's stay gets here. An open newborn
--    stay that holds a structured cot is in that cot from now, never earlier. Its nights from the
--    rollout on are billed; no past night is recorded.
INSERT INTO clinical.admission_bed_stays
    (id, hospital_id, admission_id, bed_id, bed_label, started_at, ended_at, created_at, updated_at)
SELECT gen_random_uuid(), a.hospital_id, a.id, a.bed_id, LEFT(NULLIF(BTRIM(a.room_bed), ''), 100),
       GREATEST(a.admission_date_time, (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')), NULL, NOW(), NOW()
FROM public.admissions a
WHERE a.admission_type = 'NEWBORN'
  AND a.bed_id IS NOT NULL
  AND a.status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
  AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s
                   WHERE s.admission_id = a.id AND s.ended_at IS NULL);
