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
-- BACKFILL: the past has no dated history. Every existing stay that
-- holds or held a bed (bed_id or a typed room) gets one period for its
-- whole length; a stay with neither gets none. No invoice is touched.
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
  AND NOT EXISTS (SELECT 1 FROM clinical.admission_bed_stays s WHERE s.admission_id = a.id);
