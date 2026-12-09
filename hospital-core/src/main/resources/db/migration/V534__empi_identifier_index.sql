-- Additive preparation for encrypted EMPI identifiers; existing values remain unchanged.
ALTER TABLE empi.identity_aliases ADD COLUMN IF NOT EXISTS alias_value_bidx VARCHAR(76);
ALTER TABLE empi.identity_aliases ALTER COLUMN alias_value TYPE TEXT;
ALTER TABLE empi.master_identities ALTER COLUMN mrn_snapshot TYPE TEXT;
ALTER TABLE clinical.patients ALTER COLUMN national_unique_id_hash TYPE VARCHAR(76);
