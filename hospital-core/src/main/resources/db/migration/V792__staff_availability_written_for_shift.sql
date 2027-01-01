-- V792: a day record (working hours) the rota wrote for a shift is told from one the hospital entered.
-- Planning a shift on a day its hospital had not entered writes that day's working hours. Nothing said which
-- records were written that way, so they were never brought in line when the shift was cancelled or changed:
-- the day stayed held to the hours of a shift no longer on the rota (a cancelled 22:00-06:00 night still refused
-- daytime bookings), and nothing could remove it. hospital.staff_availability.written_for_shift marks them; the
-- application now keeps a marked record in line with the shifts left on its day and never touches the others.
--
-- Existing rows are ALL left unmarked, that is, treated as entered by the hospital: never removed and never
-- changed by a shift. Nothing stored tells a record the rota wrote from hours the hospital entered and then
-- planned a shift on (same hours, no note, the same moment are possible both ways), and a record wrongly
-- marked would be removed with its shift, opening bookings outside the hospital's hours. So no existing row is
-- marked and none is removed: only records written from now on follow their shifts. A day already held by a
-- cancelled shift stays held until it is corrected by hand in the database.
-- Schema only. Idempotent. No automated rollback: forward-only.
ALTER TABLE hospital.staff_availability
    ADD COLUMN IF NOT EXISTS written_for_shift BOOLEAN NOT NULL DEFAULT FALSE;
