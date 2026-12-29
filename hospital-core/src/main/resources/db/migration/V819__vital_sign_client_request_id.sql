-- V819: offline capture of vital signs (phase 1).
--
-- A set of vital signs entered at the nurse station while the connection is down waits on the
-- device and is sent when the connection returns. The device gives each set an identifier of its
-- own; sending the same set twice (a lost answer, a retry) must store it once.
--
-- Additive: the column allows NULL, so every existing row and every caller that sends no
-- identifier behave exactly as before. The unique index (PostgreSQL never treats two NULLs as
-- equal, so rows without an identifier are unaffected) makes a concurrent second insert of the
-- same set fail, and the service answers with the stored one. The identifier is written once,
-- with the row, and never changed or released.

ALTER TABLE clinical.patient_vital_signs
    ADD COLUMN IF NOT EXISTS client_request_id UUID;

CREATE UNIQUE INDEX IF NOT EXISTS uq_patient_vitals_client_request
    ON clinical.patient_vital_signs (client_request_id);

COMMENT ON COLUMN clinical.patient_vital_signs.client_request_id IS
    'Identifier the capturing device gave this set (offline capture). NULL for a set sent without one.';
