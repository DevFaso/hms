-- =====================================================================
-- V690 — every visit an admission ended (owner decision 2026-12-12:
-- one consultation fee per care episode; follow-up to V675).
--
-- V675 records ONE originating visit on the admission (the latest begun
-- when the admission ended several). A consultation fee on an earlier
-- visit of the same episode was then not seen at the stay's checkout.
-- clinical.encounters.led_to_admission_id now records, on each visit the
-- admission ended, the admission it led to. A visit is ended (closed) by
-- at most one admission, so a column on the visit is the whole link.
--
-- Backfill: only the unambiguous rows. A visit named as the originating
-- visit by exactly one admission, of the same patient and hospital, not
-- itself a stay encounter, created no later than the admission was
-- recorded (a visit entered after the admission never led to it), and
-- not already linked. Idempotent (IS NULL guard); re-running changes
-- nothing. Other visits ended by an admission before this change cannot
-- be told apart from unrelated ones and are left unlinked.
--
-- Additive and nullable; guarded with IF NOT EXISTS. Forward-only: no
-- automated rollback is declared. V691–V694 are reserved for this
-- branch and unused.
-- =====================================================================
ALTER TABLE clinical.encounters
    ADD COLUMN IF NOT EXISTS led_to_admission_id UUID;

CREATE INDEX IF NOT EXISTS idx_encounter_led_to_admission
    ON clinical.encounters (led_to_admission_id);

UPDATE clinical.encounters e
   SET led_to_admission_id = a.id
  FROM public.admissions a
 WHERE a.originating_encounter_id = e.id
   AND e.led_to_admission_id IS NULL
   AND e.admission_id IS NULL
   AND e.patient_id = a.patient_id
   AND e.hospital_id = a.hospital_id
   AND e.created_at <= a.created_at
   AND (SELECT count(*) FROM public.admissions a2
         WHERE a2.originating_encounter_id = e.id) = 1;
