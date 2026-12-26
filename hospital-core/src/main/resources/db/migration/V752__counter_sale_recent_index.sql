-- V752: the watch agents read the last minutes of this table every 15 s. Its own migration, on purpose: see V750.
CREATE INDEX IF NOT EXISTS idx_psale_created_at ON clinical.pharmacy_sales (created_at);
