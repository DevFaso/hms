-- V771 (QA R117-I-01): one open stay per patient PER HOSPITAL at the database level.
-- V209's index allowed one open stay per patient across all hospitals, so the hospital that receives a woman
-- transferred in labour could not admit her while the sending hospital's stay was still open: the service let
-- the admission through and the insert was refused as a duplicate. The cross-hospital rule (another hospital's
-- open stay refuses the admission, except the stay she left in labour for the admitting hospital) is the
-- service's, under the patient row lock; the database keeps what it can state exactly: never two open stays of
-- one patient at one hospital.
--
-- Existing data: nothing is deleted or changed. Where V209's index exists, no patient has two open stays at
-- all, so the new index is always created. Where V209 skipped its index because duplicates existed, the new
-- index is created unless a patient still has two open stays at the SAME hospital; in that case it is skipped
-- with a NOTICE and those stays are left for a person to close (the service still refuses new ones). The old
-- index is dropped in both cases. Idempotent. No automated rollback: forward-only.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM public.admissions
        WHERE status IN ('PENDING', 'ACTIVE', 'ON_LEAVE', 'AWAITING_DISCHARGE')
        GROUP BY patient_id, hospital_id
        HAVING COUNT(*) > 1
    ) THEN
        RAISE NOTICE 'V771: patients with more than one open admission at one hospital exist; unique index ux_admissions_one_open_per_patient_hospital not created';
    ELSE
        EXECUTE 'CREATE UNIQUE INDEX IF NOT EXISTS ux_admissions_one_open_per_patient_hospital '
             || 'ON public.admissions (patient_id, hospital_id) '
             || 'WHERE status IN (''PENDING'', ''ACTIVE'', ''ON_LEAVE'', ''AWAITING_DISCHARGE'')';
    END IF;
    EXECUTE 'DROP INDEX IF EXISTS public.ux_admissions_one_open_per_patient';
END $$;
