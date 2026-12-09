-- Expand copied identifiers and recovery channels. Legacy rows remain readable; shared field backfill is PR 4.
ALTER TABLE clinical.birth_plans ALTER COLUMN patient_name TYPE TEXT;
ALTER TABLE clinical.in_basket_items ALTER COLUMN patient_name TYPE TEXT;
ALTER TABLE clinical.in_basket_items ALTER COLUMN title TYPE TEXT;
ALTER TABLE clinical.in_basket_items ALTER COLUMN body TYPE TEXT;
ALTER TABLE clinical.patient_family_history ALTER COLUMN relative_name TYPE TEXT;
ALTER TABLE clinical.patient_treatment_consents ALTER COLUMN signed_name TYPE TEXT;
ALTER TABLE clinical.advance_directives ALTER COLUMN witness_name TYPE TEXT;
ALTER TABLE clinical.obgyn_referrals ALTER COLUMN patient_contact_snapshot TYPE TEXT;
ALTER TABLE clinical.obgyn_referrals ALTER COLUMN midwife_contact_snapshot TYPE TEXT;
ALTER TABLE clinical.high_risk_plan_care_team_members ALTER COLUMN member_name TYPE TEXT;
ALTER TABLE clinical.high_risk_plan_care_team_members ALTER COLUMN contact TYPE TEXT;
ALTER TABLE clinical.high_risk_plan_support_resources ALTER COLUMN resource_name TYPE TEXT;
ALTER TABLE clinical.high_risk_plan_support_resources ALTER COLUMN contact_details TYPE TEXT;
ALTER TABLE security.email_change_requests ALTER COLUMN pending_email TYPE TEXT;
ALTER TABLE clinical.prescription_transmissions ALTER COLUMN payload TYPE TEXT USING payload::text;
ALTER TABLE security.user_recovery_contacts ALTER COLUMN contact_value TYPE TEXT;
ALTER TABLE security.phone_otp_challenges ALTER COLUMN phone_number TYPE TEXT;
ALTER TABLE security.user_recovery_contacts ADD COLUMN IF NOT EXISTS contact_value_bidx VARCHAR(76);
ALTER TABLE security.phone_otp_challenges ADD COLUMN IF NOT EXISTS phone_number_bidx VARCHAR(76);
CREATE INDEX IF NOT EXISTS idx_recovery_contact_entry ON security.user_recovery_contacts(user_id, contact_type, contact_value_bidx);
CREATE INDEX IF NOT EXISTS idx_potp_phone_bidx_purpose ON security.phone_otp_challenges(phone_number_bidx, purpose);

-- Each collection element needs a stable row key for bounded key-ring rotation.
ALTER TABLE clinical.high_risk_plan_care_team_members ADD COLUMN IF NOT EXISTS encryption_row_id UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS uq_high_risk_care_team_encryption_row ON clinical.high_risk_plan_care_team_members(encryption_row_id);
ALTER TABLE clinical.high_risk_plan_support_resources ADD COLUMN IF NOT EXISTS encryption_row_id UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS uq_high_risk_support_encryption_row ON clinical.high_risk_plan_support_resources(encryption_row_id);

CREATE INDEX IF NOT EXISTS idx_potp_live_phone
    ON security.phone_otp_challenges(phone_number, purpose, expires_at) WHERE consumed = false;
CREATE INDEX IF NOT EXISTS idx_potp_live_phone_entry
    ON security.phone_otp_challenges(phone_number_bidx, purpose, expires_at) WHERE consumed = false;
