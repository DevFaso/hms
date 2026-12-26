-- V758: when the holder of a role accepted it, kept while a new activation code waits for them.
-- A new code clears confirmation_verified_at, which was the only trace that the person ever accepted the role: for
-- somebody who also works at another hospital, the hospital could then neither send the code again nor show it.
--   * previously_verified_at: the date of the acceptance before the present code; NULL when there was none.
-- Rows already waiting that way are given the date of the invitation they came from, when there is one.
-- Additive. Forward-only, no rollback declared.
ALTER TABLE security.user_role_hospital_assignment ADD COLUMN IF NOT EXISTS previously_verified_at TIMESTAMP;

UPDATE security.user_role_hospital_assignment a
   SET previously_verified_at = i.responded_at
  FROM security.staff_invitations i
 WHERE i.assignment_id = a.id
   AND i.invitee_user_id = a.user_id
   AND i.hospital_id = a.hospital_id
   AND i.role_id = a.role_id
   AND i.status = 'ACCEPTED'
   AND a.is_active = FALSE
   AND a.confirmation_verified_at IS NULL
   AND a.previously_verified_at IS NULL;
