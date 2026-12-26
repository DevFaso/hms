-- V741 (QA r115, provisional rule PROCEDURE_CONSENT_TO_START): an act under sedation, regional or general anaesthesia,
-- or a surgical act, starts with a recorded consent or with the reason it starts without one. The reason is a clinical
-- narrative (stored encrypted by the application), kept with who gave it and when. Additive, all nullable.
ALTER TABLE clinical.procedure_orders
    ADD COLUMN IF NOT EXISTS start_without_consent_reason TEXT,
    ADD COLUMN IF NOT EXISTS start_without_consent_by     UUID,
    ADD COLUMN IF NOT EXISTS start_without_consent_at     TIMESTAMP;
