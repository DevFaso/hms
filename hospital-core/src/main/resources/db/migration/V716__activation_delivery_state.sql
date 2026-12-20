-- =====================================================================
-- V716: the last activation-message outcome per invitation and channel
-- (security.activation_delivery_state), defect R112-K3-02, go-live line K3.
--
-- The registration and re-send responses tell the registrar, once, whether
-- the activation SMS or e-mail went out. Nothing kept it: an administrator
-- could not see later that a member or a patient never received a code, nor
-- see the failure go away after « Renvoyer » or « Afficher le code ».
--
-- One row per (assignment, channel), overwritten by each attempt:
--   * assignment_id / hospital_id / user_id: plain ids, no foreign keys. The
--     row is written in its own transaction from the after-commit send while
--     the invitation row is locked; the listing reads it through the
--     assignment, which carries the hospital scope. The hard delete of an
--     assignment removes its rows.
--   * channel: SMS or EMAIL.
--   * outcome: SENT, QUEUED, FAILED, SKIPPED or UNKNOWN (sent, no answer).
--   * reason_code: a fixed code (RECIPIENT_NOT_ALLOWED, PROVIDER_UNREACHABLE,
--     TRANSPORT_NOT_CONFIGURED...), never a transport message.
--   * target_masked: the address or number as the desk may see it
--     (+226*****56, j***@example.org). The full contact is never stored here.
--   * attempted_at / attempt_count: the latest attempt and how many so far.
--   * resolved_at / resolution: CODE_SHOWN when the registrar showed the code
--     in person, ACTIVATED when the code was entered. A later attempt clears
--     them.
--   * created_at / updated_at: NOT NULL because the entity extends BaseEntity.
--
-- Strictly additive: CREATE TABLE / CREATE INDEX IF NOT EXISTS only. To undo,
-- DROP TABLE security.activation_delivery_state (only this history is lost).
-- =====================================================================

CREATE TABLE IF NOT EXISTS security.activation_delivery_state (
    id             UUID          NOT NULL,
    assignment_id  UUID          NOT NULL,
    hospital_id    UUID,
    user_id        UUID,
    channel        VARCHAR(10)   NOT NULL,
    outcome        VARCHAR(16)   NOT NULL,
    reason_code    VARCHAR(40),
    target_masked  VARCHAR(320),
    attempted_at   TIMESTAMP     NOT NULL,
    attempt_count  INTEGER       NOT NULL DEFAULT 1,
    resolved_at    TIMESTAMP,
    resolution     VARCHAR(16),
    created_at     TIMESTAMP     NOT NULL,
    updated_at     TIMESTAMP     NOT NULL,

    CONSTRAINT pk_activation_delivery_state PRIMARY KEY (id),
    CONSTRAINT uk_activation_delivery_state_channel UNIQUE (assignment_id, channel),
    CONSTRAINT ck_activation_delivery_state_channel CHECK (channel IN ('SMS', 'EMAIL')),
    CONSTRAINT ck_activation_delivery_state_outcome
        CHECK (outcome IN ('SENT', 'QUEUED', 'FAILED', 'SKIPPED', 'UNKNOWN'))
);

-- The « Messages d'activation » filter: unresolved problems of one hospital.
CREATE INDEX IF NOT EXISTS idx_activation_delivery_state_hospital
    ON security.activation_delivery_state (hospital_id, outcome)
 WHERE resolved_at IS NULL;
