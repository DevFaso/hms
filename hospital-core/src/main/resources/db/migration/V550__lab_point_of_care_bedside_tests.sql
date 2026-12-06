-- ============================================================
-- V550 (QA D6501): mark the bedside rapid tests point-of-care.
-- ============================================================
--
-- DECISION: platform decision of 2026-12-06, PROVISIONAL until each
-- hospital's laboratory director confirms (or changes) the list in the
-- catalogue, where only the director marks or unmarks a test (audited).
-- Basis: these are the rapid tests performed and read at the bedside by
-- the clinician (WHO-recommended RDTs, glucometer, urine dipstick, urine
-- hCG, HemoCue); every other test is performed in the laboratory.
--
-- Result entry now follows the lab roles rule by default
-- (hms.lab.point-of-care-enforcement.enabled=true): doctors, nurses and
-- midwives enter results only for tests marked point-of-care, the
-- laboratory enters everything. V144 added the flag but left every test
-- unmarked, so switching the rule on without this would stop the ward
-- charting the rapid tests it performs itself.
--
-- Marked, in every hospital's catalogue and the platform rows: the rapid
-- tests done at the bedside, recognised by code or by accent-folded name -
--   TDR / test rapide (paludisme, VIH, syphilis, ...), glycemie capillaire,
--   glucometre / dextro, test de grossesse URINAIRE only (never a serum,
--   plasma, blood or quantitative beta-hCG), bandelette urinaire
--   (albumine et sucre urinaires), hemoglobine capillaire / HemoCue.
-- Never marked, whatever the name says: a culture, a blood grouping, or a
-- blood-bank test (compatibility / crossmatch, RAI, Coombs). Those are the
-- laboratory's (the entry gate refuses them to bedside roles in any case).
-- A venous "glycemie a jeun" is a laboratory test and is not marked.
--
-- One direction only: nothing is unmarked, so a test a laboratory has
-- already marked stays marked. Idempotent; safe to re-run.
-- ============================================================

WITH candidates AS (
    SELECT id,
        upper(trim(coalesce(test_code, ''))) AS code_key,
        translate(lower(coalesce(name, '')), 'àáâãäåèéêëìíîïòóôõöùúûüçñ', 'aaaaaaeeeeiiiiooooouuuucn') AS name_key
    FROM lab.lab_test_definitions
    WHERE point_of_care = false
      AND culture = false
      AND blood_grouping = false
)
UPDATE lab.lab_test_definitions AS definition
SET point_of_care = true
FROM candidates
WHERE definition.id = candidates.id
  AND (candidates.code_key IN ('TDR-PALU', 'TWP-TDR-PALU',
                               'ALB-SUC', 'TWP-ALB-SUC', 'GLY-CAP', 'HB-CAP', 'TDR-VIH', 'TDR-SYPH')
       OR candidates.name_key ~ '\mtdr\M'
       OR candidates.name_key ~ '\mtests? (de diagnostic )?rapides?\M'
       OR candidates.name_key ~ '\m(glycemie|hemoglobine) capillaire\M'
       OR candidates.name_key ~ '\m(glucometre|hemocue|dextro)'
       -- A pregnancy test only when it is the urine strip: by its code or a name that says urine, and never
       -- a laboratory hCG (serum, plasma, blood, beta / quantitative), whatever the code says.
       OR ((candidates.code_key IN ('TEST-GROSS', 'TWP-TEST-GROSS')
            OR (candidates.name_key ~ '\mtest de grossesse\M' AND candidates.name_key ~ 'urin'))
           AND candidates.name_key !~ '(plasma|\mser|\msang|beta|β|quantitati)')
       OR candidates.name_key ~ '\mbandelettes?( urinaires?)?\M')
  AND candidates.name_key !~ '(compatib|cross[- ]?match|coombs|\mrai\M|agglutinin|groupage|groupe sanguin|blood group|culture|ecbu|antibiogram)';
