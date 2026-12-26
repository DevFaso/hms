-- =====================================================================
-- V735: the packs of the order a fill gives (R116-P5-03).
--
-- Once an item's stock is converted from packs to units, a fill of an order
-- still written in packs (3 blister packs) leaves the shelf in units (30
-- tablets). The fill keeps both: quantity_dispensed and unit stay what left
-- the shelf (stock, price, returns), and these two say what it gives of the
-- order, so the quantity still owed is counted in the order's unit.
--
-- Null on every other fill, the existing ones included: their quantity is
-- already in the order's unit.
--
-- Additive. To undo, drop the two columns.
-- =====================================================================

ALTER TABLE clinical.dispenses ADD COLUMN IF NOT EXISTS order_quantity NUMERIC(12, 2);
ALTER TABLE clinical.dispenses ADD COLUMN IF NOT EXISTS order_unit VARCHAR(60);
