-- QA D4146 (r81, r82): a laboratory receives a new lot of a reagent while the old one is still on the shelf; an
-- inventory item held one lot number, one expiry and one quantity, so the second lot of a code was refused.
-- The lots of an item: lot number, expiry and quantity each. The item's quantity is the sum of its active lots,
-- and its lot and expiry are those of the lot that expires first (kept by the service).
--
-- Backfill: every item that names a lot gets that lot, with the item's quantity and expiry. An item with no lot
-- number keeps working as before, with no lot row.
-- Rollback: DROP TABLE lab.lab_inventory_lots; (the items keep their own lot, expiry and quantity).

CREATE TABLE IF NOT EXISTS lab.lab_inventory_lots (
    id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    item_id          UUID         NOT NULL
        CONSTRAINT fk_lab_inventory_lot_item
            REFERENCES lab.lab_inventory_items(id) ON DELETE CASCADE,
    lot_number       VARCHAR(100) NOT NULL,
    expiration_date  DATE,
    quantity         INTEGER      NOT NULL DEFAULT 0,
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_lab_inventory_lot_quantity CHECK (quantity >= 0),
    CONSTRAINT uq_lab_inventory_lot UNIQUE (item_id, lot_number)
);

CREATE INDEX IF NOT EXISTS idx_lab_inventory_lot_item ON lab.lab_inventory_lots(item_id);

INSERT INTO lab.lab_inventory_lots (item_id, lot_number, expiration_date, quantity, active, created_at, updated_at)
SELECT i.id, TRIM(i.lot_number), i.expiration_date, GREATEST(i.quantity, 0), TRUE, NOW(), NOW()
FROM lab.lab_inventory_items i
WHERE i.lot_number IS NOT NULL
  AND TRIM(i.lot_number) <> ''
  AND NOT EXISTS (SELECT 1 FROM lab.lab_inventory_lots l WHERE l.item_id = i.id);
