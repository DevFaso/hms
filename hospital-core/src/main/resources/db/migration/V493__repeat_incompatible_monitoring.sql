ALTER TABLE clinical.incompatible_release_decisions ADD COLUMN monitoring_reminded_at timestamp;

CREATE TABLE clinical.blood_stock_alert_occurrences (
    hospital_id uuid NOT NULL REFERENCES hospital.hospitals(id) ON DELETE CASCADE,
    product varchar(30) NOT NULL,
    abo varchar(3) NOT NULL,
    rh varchar(10) NOT NULL,
    low_stock boolean NOT NULL,
    near_expiry boolean NOT NULL,
    occurrence_id uuid NOT NULL DEFAULT gen_random_uuid(),
    PRIMARY KEY (hospital_id, product, abo, rh)
);
