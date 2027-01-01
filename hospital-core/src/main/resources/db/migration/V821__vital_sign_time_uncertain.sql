-- V821: offline capture of vital signs (phase 1).
--
-- A set kept on a device is dated by its age. When the device reports that its clock changed
-- between the measure and the sending, the time of the measure cannot be trusted: the set is
-- stored all the same, with this mark, and it moves no visit forward.
--
-- Additive: every existing row is unmarked (its time was the server's own).

ALTER TABLE clinical.patient_vital_signs
    ADD COLUMN IF NOT EXISTS time_uncertain BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN clinical.patient_vital_signs.time_uncertain IS
    'True when the capturing device could not vouch for the time of the measure (offline capture; its clock changed).';
