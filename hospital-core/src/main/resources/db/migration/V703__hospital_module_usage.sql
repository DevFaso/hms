-- A change of subscription never rewrites the first evidence of use.
CREATE TABLE platform.hospital_module_usage (
    hospital_id uuid NOT NULL REFERENCES hospital.hospitals(id) ON DELETE CASCADE,
    module_key varchar(40) NOT NULL,
    observed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (hospital_id, module_key)
);

INSERT INTO platform.hospital_module_usage (hospital_id, module_key)
SELECT hospital_id, module_key FROM (
    SELECT hospital_id, 'admissions' AS module_key FROM admissions
    UNION SELECT hospital_id, 'billing' FROM billing.billing_invoices
    UNION SELECT hospital_id, 'blood-bank' FROM clinical.blood_units
    UNION SELECT hospital_id, 'emergency' FROM clinical.encounters WHERE encounter_type = 'EMERGENCY'
    UNION SELECT hospital_id, 'imaging' FROM clinical.imaging_orders
    UNION SELECT hospital_id, 'lab' FROM lab.lab_orders
    UNION SELECT performing_hospital_id, 'lab' FROM lab.lab_orders
    UNION SELECT hospital_id, 'maternity' FROM clinical.labor_episodes
    UNION SELECT hospital_id, 'microbiology' FROM lab.micro_culture_results
    UNION SELECT hospital_id, 'patient-portal' FROM clinical.patients p
        JOIN "security".users u ON u.id = p.user_id WHERE u.is_active AND NOT u.is_deleted
    UNION SELECT hospital_id, 'pharmacy' FROM clinical.pharmacy_sales
    UNION SELECT p.hospital_id, 'pharmacy' FROM clinical.dispenses d
        JOIN clinical.pharmacies p ON p.id = d.pharmacy_id
) prior
WHERE EXISTS (SELECT 1 FROM hospital.hospitals h WHERE h.id = prior.hospital_id);

-- Commercial follow-up only. No patient identifiers and no automatic invoicing.
CREATE TABLE platform.out_of_plan_usage (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    hospital_id uuid NOT NULL,
    module_key varchar(40) NOT NULL,
    plan_name varchar(120) NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX out_of_plan_by_hospital ON platform.out_of_plan_usage(hospital_id, occurred_at);
