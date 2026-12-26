-- =====================================================================
-- V711 — review of #1732 (QA r111 P3-01): optimistic lock on appointments.
--
-- A deactivation flags the practitioner's open future visits "to reassign"
-- with a conditional statement. An edit that had read the visit before
-- (a confirmation, a reschedule) saved the whole row back with the old,
-- unflagged value and took the visit off reception's list. The version
-- column makes that edit fail (409, reload and retry) instead.
--
-- Existing rows start at 0: no row changes meaning.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
ALTER TABLE clinical.appointments
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
