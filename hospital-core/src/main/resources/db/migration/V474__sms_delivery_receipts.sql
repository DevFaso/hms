-- =====================================================================
-- V474: per-message SMS delivery state (platform.sms_delivery_receipts)
-- (QA D4712, follow-up of D4711).
--
-- An activation SMS used to count as sent as soon as Orange answered 201:
-- acceptance, not delivery. On 2026-11-28 one was accepted and never reached
-- the handset, and the desk was still told the code had gone out. Orange
-- reports what happened next through a delivery receipt (DR) posted to an
-- endpoint registered with Orange; it echoes the message's resource id in
-- callbackData. This table keeps one row per tracked message so a receipt
-- can update it and the desk can read it.
--
-- Columns:
--   * provider / provider_message_id: who sent it and the id the provider
--     returned (Orange: the last segment of the resourceURL). Null when the
--     provider gives none; such a row can only end as NO_RECEIPT. Unique when
--     present, so a receipt selects at most one row.
--   * purpose: what the message was for (ACTIVATION today).
--   * hospital_id / assignment_id: the scope of the send, when it has one.
--     The desk reads only the rows of an invitation at its own hospital.
--   * recipient_masked: the number as the desk may see it (+226*****56).
--     The full number and the message text are never stored here.
--   * state: ACCEPTED, MESSAGE_WAITING, DELIVERED_TO_NETWORK,
--     DELIVERY_UNCERTAIN, DELIVERED_TO_TERMINAL, DELIVERY_IMPOSSIBLE or
--     NO_RECEIPT (a sweep sets it when no receipt came in time).
--   * accepted_at / state_changed_at / last_receipt_at / receipt_count.
--   * created_at / updated_at: NOT NULL because the entity extends
--     BaseEntity (the V153 lesson).
--
-- Rows older than app.sms.delivery-receipts.retention-days are deleted by
-- the sweep.
--
-- Strictly additive: CREATE TABLE / CREATE INDEX IF NOT EXISTS only. No
-- automated rollback is declared; to undo, DROP TABLE
-- platform.sms_delivery_receipts (only delivery history is lost).
-- =====================================================================

CREATE TABLE IF NOT EXISTS platform.sms_delivery_receipts (
    id                   UUID          NOT NULL,
    provider             VARCHAR(20)   NOT NULL,
    provider_message_id  VARCHAR(64),
    purpose              VARCHAR(40)   NOT NULL,
    hospital_id          UUID,
    assignment_id        UUID,
    recipient_masked     VARCHAR(32),
    state                VARCHAR(32)   NOT NULL DEFAULT 'ACCEPTED',
    accepted_at          TIMESTAMP     NOT NULL,
    state_changed_at     TIMESTAMP     NOT NULL,
    last_receipt_at      TIMESTAMP,
    receipt_count        INTEGER       NOT NULL DEFAULT 0,
    created_at           TIMESTAMP     NOT NULL,
    updated_at           TIMESTAMP     NOT NULL,

    CONSTRAINT pk_sms_delivery_receipts PRIMARY KEY (id),
    CONSTRAINT fk_sms_delivery_receipts_hospital FOREIGN KEY (hospital_id)
        REFERENCES hospital.hospitals (id) ON DELETE CASCADE,
    CONSTRAINT fk_sms_delivery_receipts_assignment FOREIGN KEY (assignment_id)
        REFERENCES security.user_role_hospital_assignment (id) ON DELETE CASCADE
);

-- A receipt finds its message by the provider's id.
CREATE UNIQUE INDEX IF NOT EXISTS uk_sms_delivery_receipts_message
    ON platform.sms_delivery_receipts (provider, provider_message_id)
 WHERE provider_message_id IS NOT NULL
   AND btrim(provider_message_id) <> '';

-- The desk: the latest message of one invitation.
CREATE INDEX IF NOT EXISTS idx_sms_delivery_receipts_assignment
    ON platform.sms_delivery_receipts (assignment_id, accepted_at DESC);

-- The sweep: messages still waiting for a receipt, oldest first.
CREATE INDEX IF NOT EXISTS idx_sms_delivery_receipts_state
    ON platform.sms_delivery_receipts (state, accepted_at);
