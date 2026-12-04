-- V473: every organization's `active` flag agrees with its lifecycle state
-- (QA r82 D4705, follow-up of V416 / r81 D4317).
--
-- The lifecycle state is what gates access; `active` only drives the default
-- organization lists. The code keeps the two together on every path:
--   - suspend / archive set active = FALSE, restore sets active = TRUE;
--   - deactivate() on an organization that is no longer ACTIVE only clears
--     the flag;
--   - reactivate() on an ACTIVE organization whose flag was cleared before the
--     two switches moved together sets it back to TRUE.
-- V416 realigned only the organizations that still held an active facility.
-- Rows written before the r81 fix with no active facility (active = FALSE,
-- lifecycle_state = 'ACTIVE') kept showing « Inactif » while their users could
-- still sign in. This applies the same rule as reactivate() / deactivate():
-- the flag follows the state. Nothing is suspended, nobody's access changes.
--
-- Idempotent: a second run finds no such row. No rollback declared.

UPDATE hospital.organizations
   SET active = TRUE
 WHERE active = FALSE
   AND lifecycle_state = 'ACTIVE';

UPDATE hospital.organizations
   SET active = FALSE
 WHERE active = TRUE
   AND lifecycle_state <> 'ACTIVE';
