-- K4-M3: partner-pharmacy SMS privacy rules (decided 2026-12-05, pending legal confirmation).
-- (a) the patient's consent to one SMS offer of one prescription to one pharmacy;
-- (b) the prescriber's "sensitive" tick, which keeps a prescription off the SMS route.
-- Additive only.

ALTER TABLE clinical.prescriptions
    ADD COLUMN IF NOT EXISTS sms_sensitive BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS clinical.partner_sms_consents (
    id                           UUID         PRIMARY KEY,
    prescription_id              UUID         NOT NULL,
    pharmacy_id                  UUID         NOT NULL,
    patient_id                   UUID         NOT NULL,
    hospital_id                  UUID         NOT NULL,
    line_fingerprint             VARCHAR(64)  NOT NULL,
    template_version             VARCHAR(40)  NOT NULL,
    free_choice_statement_read   BOOLEAN      NOT NULL,
    sms_risk_statement_read      BOOLEAN      NOT NULL,
    statement_version            VARCHAR(40)  NOT NULL,
    method                       VARCHAR(20)  NOT NULL,
    patient_reply_message_id     VARCHAR(120),
    attested_by_user_id          UUID         NOT NULL,
    attested_by_role             VARCHAR(60),
    attested_at                  TIMESTAMP    NOT NULL,
    language                     VARCHAR(20)  NOT NULL,
    interpreter_used             BOOLEAN      NOT NULL DEFAULT FALSE,
    representative_name          TEXT,
    representative_relationship  VARCHAR(60),
    sensitive_check_result       VARCHAR(30)  NOT NULL,
    sensitive_catalogue_version  VARCHAR(40)  NOT NULL,
    created_at                   TIMESTAMP    NOT NULL,
    updated_at                   TIMESTAMP    NOT NULL,
    CONSTRAINT fk_partner_sms_consent_prescription FOREIGN KEY (prescription_id)
        REFERENCES clinical.prescriptions (id) ON DELETE CASCADE,
    CONSTRAINT fk_partner_sms_consent_pharmacy FOREIGN KEY (pharmacy_id)
        REFERENCES clinical.pharmacies (id),
    CONSTRAINT fk_partner_sms_consent_patient FOREIGN KEY (patient_id)
        REFERENCES clinical.patients (id),
    CONSTRAINT fk_partner_sms_consent_hospital FOREIGN KEY (hospital_id)
        REFERENCES hospital.hospitals (id),
    CONSTRAINT fk_partner_sms_consent_attested_by FOREIGN KEY (attested_by_user_id)
        REFERENCES security.users (id),
    CONSTRAINT ck_partner_sms_consent_method CHECK (method IN ('VERBAL_ATTESTED', 'PATIENT_REPLY')),
    CONSTRAINT ck_partner_sms_consent_statements CHECK (free_choice_statement_read AND sms_risk_statement_read)
);

CREATE INDEX IF NOT EXISTS idx_partner_sms_consent_rx_pharmacy
    ON clinical.partner_sms_consents (prescription_id, pharmacy_id);
CREATE INDEX IF NOT EXISTS idx_partner_sms_consent_patient
    ON clinical.partner_sms_consents (patient_id);
