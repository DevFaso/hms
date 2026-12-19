-- =====================================================================
-- V714 — busy screens: the indexes the pharmacy and laboratory reads need.
--
-- Measured on a made-up hospital of 50 000 patients, 100 000 prescriptions
-- and 80 000 lab orders (BusyHospitalPerformanceIT): the dispense work
-- queue walked every prescription of the year to find the few to fill,
-- and a lab order's results and a doctor's open orders read whole tables.
--
--   prescriptions (hospital_id, status, created_at): the work queue
--   lab_results (lab_order_id): the results of an order
--   lab_orders (ordering_staff_id, status): a doctor's orders awaiting the lab
--
-- Indexes only: no row and no result changes. Guarded with IF NOT EXISTS.
-- Forward-only: no automated rollback is declared.
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_rx_hospital_status_created
    ON clinical.prescriptions (hospital_id, status, created_at);

CREATE INDEX IF NOT EXISTS idx_lab_result_order
    ON lab.lab_results (lab_order_id);

CREATE INDEX IF NOT EXISTS idx_lab_order_staff_status
    ON lab.lab_orders (ordering_staff_id, status);
