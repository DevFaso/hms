ALTER TABLE clinical.procedure_orders
    ADD COLUMN IF NOT EXISTS operative_note text,
    ADD COLUMN IF NOT EXISTS checklist_confirmed boolean NOT NULL DEFAULT false;
