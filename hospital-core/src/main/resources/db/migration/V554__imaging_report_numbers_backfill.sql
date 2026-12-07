-- QA D6104 (r94): every imaging report carries a number to be cited by. The authoring form never asked for one,
-- so every report read « Non spécifié ». New reports are numbered by the service (CR-<yyyyMMdd>-<5 characters>);
-- the reports already written get CR-<day written>-<first 8 characters of their id>, which cannot collide with
-- the service's 5-character form nor with each other. Data only; a number already given is kept.
UPDATE clinical.imaging_reports
SET report_number = 'CR-' || to_char(COALESCE(created_at, CURRENT_TIMESTAMP), 'YYYYMMDD') || '-'
        || upper(substr(replace(id::text, '-', ''), 1, 8))
WHERE report_number IS NULL OR btrim(report_number) = '';
