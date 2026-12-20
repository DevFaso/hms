-- Serialize additions for all hospitals sharing an organisation subscription.
-- Deactivation and edits to an already active seat always remain possible.
CREATE FUNCTION platform.check_staff_capacity(org_id uuid, account_id uuid) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    capacity integer;
    used bigint;
BEGIN
    SELECT seat_limit INTO capacity FROM platform.organization_subscriptions
     WHERE organization_id = org_id AND status = 'ACTIVE'
       AND started_at <= now() AND (ends_at IS NULL OR ends_at > now())
     FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    SELECT count(DISTINCT s.user_id) INTO used
      FROM hospital.staff s JOIN hospital.hospitals h ON h.id = s.hospital_id
      JOIN "security".users u ON u.id = s.user_id
     WHERE h.organization_id = org_id AND s.active AND u.is_active AND NOT u.is_deleted
       AND s.user_id <> account_id;
    IF used >= capacity THEN
        RAISE EXCEPTION 'subscription.seats.full' USING ERRCODE = '23514';
    END IF;
END;
$$;

CREATE FUNCTION platform.check_staff_addition() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    org_id uuid;
BEGIN
    IF NOT NEW.active THEN RETURN NEW; END IF;
    IF TG_OP = 'UPDATE' AND OLD.active AND OLD.user_id = NEW.user_id
       AND OLD.hospital_id = NEW.hospital_id THEN RETURN NEW; END IF;
    SELECT organization_id INTO org_id FROM hospital.hospitals WHERE id = NEW.hospital_id;
    IF org_id IS NULL OR NOT EXISTS (SELECT FROM "security".users WHERE id = NEW.user_id
        AND is_active AND NOT is_deleted FOR UPDATE) THEN RETURN NEW; END IF;
    IF EXISTS (SELECT FROM hospital.staff s JOIN hospital.hospitals h ON h.id = s.hospital_id
               WHERE h.organization_id = org_id AND s.active AND s.user_id = NEW.user_id)
        THEN RETURN NEW; END IF;
    PERFORM platform.check_staff_capacity(org_id, NEW.user_id);
    RETURN NEW;
END;
$$;
CREATE TRIGGER subscription_staff_addition BEFORE INSERT OR UPDATE OF active, hospital_id, user_id
ON hospital.staff FOR EACH ROW EXECUTE FUNCTION platform.check_staff_addition();

CREATE FUNCTION platform.check_staff_reactivation() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    org_id uuid;
BEGIN
    FOR org_id IN SELECT DISTINCT h.organization_id FROM hospital.staff s
        JOIN hospital.hospitals h ON h.id = s.hospital_id
        WHERE s.user_id = NEW.id AND s.active ORDER BY h.organization_id LOOP
        PERFORM platform.check_staff_capacity(org_id, NEW.id);
    END LOOP;
    RETURN NEW;
END;
$$;
CREATE TRIGGER subscription_staff_reactivation BEFORE UPDATE OF is_active, is_deleted
ON "security".users FOR EACH ROW
WHEN (NEW.is_active AND NOT NEW.is_deleted AND (NOT OLD.is_active OR OLD.is_deleted))
EXECUTE FUNCTION platform.check_staff_reactivation();
