-- Limit public alias conflict probes to normalized matches and unindexed ciphertext.
CREATE INDEX IF NOT EXISTS idx_empi_public_alias_normalized
    ON empi.identity_aliases (alias_type, upper(trim(alias_value)))
    WHERE national_unique_id_patient_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_empi_public_alias_cipher_legacy
    ON empi.identity_aliases (alias_type, id)
    WHERE national_unique_id_patient_id IS NULL AND alias_value_bidx IS NULL
      AND (alias_value LIKE 'gcm1:%' OR alias_value LIKE 'gcm2:%');
