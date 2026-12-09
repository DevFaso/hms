-- Expand EMPI identifier storage and move public uniqueness to typed blind indexes.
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

-- Replace the public plaintext index with the typed blind index. Unindexed legacy
-- rows retain their original exact uniqueness until they are indexed.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_empi_public_alias_value'
        AND conrelid = 'empi.identity_aliases'::regclass) THEN
        ALTER TABLE empi.identity_aliases DROP CONSTRAINT uq_empi_public_alias_value;
    END IF;
    DROP INDEX IF EXISTS empi.uq_empi_public_alias_value;
    CREATE UNIQUE INDEX IF NOT EXISTS uq_empi_public_alias_value_bidx
        ON empi.identity_aliases(alias_type, alias_value_bidx)
        WHERE national_unique_id_patient_id IS NULL AND alias_value_bidx IS NOT NULL;
    CREATE UNIQUE INDEX IF NOT EXISTS uq_empi_public_alias_value_legacy
        ON empi.identity_aliases(alias_type, alias_value)
        WHERE national_unique_id_patient_id IS NULL AND alias_value_bidx IS NULL;
END $$;

-- Exact pre-index lookups use the public plaintext value without materialising unrelated aliases.
CREATE INDEX IF NOT EXISTS idx_empi_public_alias_plain_lookup
    ON empi.identity_aliases(alias_type, lower(alias_value))
    WHERE national_unique_id_patient_id IS NULL;
