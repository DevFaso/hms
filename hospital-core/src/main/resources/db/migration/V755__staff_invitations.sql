-- =====================================================================
-- V755: invitations from a hospital admin to a person who already holds a
-- staff account at another hospital (security.staff_invitations).
--
-- Owner decision 2026-12-22: instead of registering a second account, a
-- hospital admin names the person's EXACT e-mail, phone or username with a
-- role; the person accepts or declines from their own signed-in account, and
-- only an acceptance creates the assignment.
--
-- Every invitation request writes one row, whether or not an eligible account
-- matched, so the admin's list of sent invitations reads the same for an
-- unknown identifier as for a person who ignores the invitation (no
-- enumeration). Nothing typed is stored: only the resolved account id, and no
-- id at all when nothing eligible matched.
--
--   * hospital_id / role_id / department_id: where, as what, optionally in
--     which department. Plain ids, as V716: the rows are read and written by
--     the scheduled sweeps outside any persistence context.
--   * invited_by_user_id: the hospital admin who sent it (the rate limit
--     counts these per admin).
--   * invitee_user_id: the account that may accept; NULL when nothing
--     eligible matched (such a row can only expire).
--   * status: PENDING, ACCEPTED, DECLINED, EXPIRED or WITHDRAWN (by an admin
--     of the inviting hospital; withdrawn_by_user_id says who).
--   * expires_at: 7 days after the invitation.
--   * expiry_filed_at: when the inviting hospital was told that the invitation
--     expired. A declined one is filed the same way on the same day: a refusal
--     would tell the admin that the identifier has an account.
--   * notified_at: when the in-app / e-mail / SMS notice went out (sent by a
--     sweep, never on the request thread, so the answer's timing says nothing).
--   * responded_at / assignment_id: the answer, and the assignment an
--     acceptance created.
--   * created_at / updated_at: NOT NULL because the entity extends BaseEntity.
--
-- Strictly additive: CREATE TABLE / CREATE INDEX IF NOT EXISTS only. To undo,
-- DROP TABLE security.staff_invitations (only the invitations are lost; the
-- assignments accepted invitations created stay).
-- =====================================================================

CREATE TABLE IF NOT EXISTS security.staff_invitations (
    id                  UUID         NOT NULL,
    hospital_id         UUID         NOT NULL,
    role_id             UUID         NOT NULL,
    department_id       UUID,
    invited_by_user_id  UUID         NOT NULL,
    invitee_user_id     UUID,
    status              VARCHAR(16)  NOT NULL,
    expires_at          TIMESTAMP    NOT NULL,
    expiry_filed_at     TIMESTAMP,
    notified_at         TIMESTAMP,
    responded_at        TIMESTAMP,
    assignment_id       UUID,
    withdrawn_by_user_id UUID,
    created_at          TIMESTAMP    NOT NULL,
    updated_at          TIMESTAMP    NOT NULL,

    CONSTRAINT pk_staff_invitations PRIMARY KEY (id),
    CONSTRAINT ck_staff_invitations_status
        CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'WITHDRAWN'))
);

-- The admin's list of sent invitations, newest first, one hospital at a time.
CREATE INDEX IF NOT EXISTS idx_staff_invitations_hospital
    ON security.staff_invitations (hospital_id, created_at);

-- The invitee's pending invitations.
CREATE INDEX IF NOT EXISTS idx_staff_invitations_invitee
    ON security.staff_invitations (invitee_user_id, status);

-- The per-admin rate limit.
CREATE INDEX IF NOT EXISTS idx_staff_invitations_inviter
    ON security.staff_invitations (invited_by_user_id, created_at);

-- The expiry sweep.
CREATE INDEX IF NOT EXISTS idx_staff_invitations_pending_expiry
    ON security.staff_invitations (expires_at)
 WHERE expiry_filed_at IS NULL AND status IN ('PENDING', 'DECLINED');
