-- V813: one DHIS2 organisation unit belongs to one hospital.
--
-- Every exported value is addressed to the hospital's organisation unit, and DHIS2 keeps a single
-- value per data element, category combo, unit and period: two hospitals holding the same unit
-- would each replace the other's figures. The DHIS2 configuration form (the first screen that
-- writes the column) refuses a unit another hospital holds; this index backs that refusal up
-- against two saves at the same moment.
--
-- Safe on existing data: if two hospitals already hold the same unit (set by hand before the
-- form existed), nothing is changed and no index is created. A notice says so, the form still
-- refuses any new duplicate, and the index can be created once the duplicate is resolved.
-- No row is updated or deleted. One DO block: registered with splitStatements="false".
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM hospital.hospitals
        WHERE dhis2_org_unit_uid IS NOT NULL
        GROUP BY dhis2_org_unit_uid
        HAVING COUNT(*) > 1
    ) THEN
        RAISE NOTICE 'V813: hospitals share a DHIS2 organisation unit; uq_hospitals_dhis2_org_unit_uid not created';
    ELSE
        CREATE UNIQUE INDEX IF NOT EXISTS uq_hospitals_dhis2_org_unit_uid
            ON hospital.hospitals (dhis2_org_unit_uid)
            WHERE dhis2_org_unit_uid IS NOT NULL;
    END IF;
END
$$;
