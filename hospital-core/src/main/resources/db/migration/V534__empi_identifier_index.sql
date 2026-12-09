-- Additive preparation for encrypted EMPI identifiers; existing values remain unchanged.
ALTER TABLE empi.identity_aliases ADD COLUMN IF NOT EXISTS alias_value_bidx VARCHAR(76);
ALTER TABLE empi.identity_aliases ALTER COLUMN alias_value TYPE TEXT;
ALTER TABLE empi.master_identities ALTER COLUMN mrn_snapshot TYPE TEXT;
-- V321 defined this as VARCHAR(64). Widen only; retain any already wider or unbounded column.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'clinical' AND table_name = 'patients'
          AND column_name = 'national_unique_id_hash'
          AND character_maximum_length < 76) THEN
        ALTER TABLE clinical.patients ALTER COLUMN national_unique_id_hash TYPE VARCHAR(76);
    END IF;
END $$;
