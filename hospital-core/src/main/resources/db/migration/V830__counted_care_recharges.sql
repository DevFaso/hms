-- V830 (QA r128, review of #1949): care a checkout counted as already billed on an invoice that names no visit is
-- charged to the visit again when that invoice is cancelled or a credit note takes acts off its line. That charge
-- runs after the cancellation or the credit note commits; when it failed, only a log line said so and the care
-- was billed nowhere and listed nowhere.
--
-- billing.counted_care_recharges keeps the charge owed: one row per line that stopped counting, written in the
-- transaction of the cancellation or the credit note, and stamped (charged_at) in the transaction that charges the
-- visit. A row still unstamped is charged again by a sweep. Ids and counts only: no name, no amount, no free text.
-- Additive: a new table, no existing row is changed. Idempotent, plain DDL.
CREATE TABLE IF NOT EXISTS billing.counted_care_recharges (
    id              UUID      NOT NULL DEFAULT gen_random_uuid(),
    hospital_id     UUID      NOT NULL,
    encounter_id    UUID      NOT NULL,
    invoice_item_id UUID      NOT NULL,
    acts_before     INTEGER   NOT NULL,
    charged_at      TIMESTAMP,
    attempts        INTEGER   NOT NULL DEFAULT 0,
    last_attempt_at TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT now(),
    updated_at      TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT pk_counted_care_recharges PRIMARY KEY (id),
    CONSTRAINT ck_counted_care_recharge_acts CHECK (acts_before > 0),
    CONSTRAINT fk_counted_care_recharge_hospital FOREIGN KEY (hospital_id) REFERENCES hospital.hospitals (id)
);

CREATE INDEX IF NOT EXISTS idx_counted_care_recharges_owed
    ON billing.counted_care_recharges (hospital_id, encounter_id)
    WHERE charged_at IS NULL;

COMMENT ON TABLE billing.counted_care_recharges IS
    'A visit to charge again for care a line counted for it (invoice_items.counted_for_encounter_id) stopped billing; charged_at NULL = still owed.';
