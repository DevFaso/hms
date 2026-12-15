-- =====================================================================
-- V683 — the hospital typeahead's index on the folded name (QA R101-01)
--
-- A typed hospital search now ignores accents: "segou" finds "Ségou".
-- HospitalRepository.searchHospitals compares the name folded as the
-- patient search folds a name (lower case, accented letters replaced by
-- their plain letter, the exact TRANSLATE of PatientRepository.FOLD_OPEN /
-- FOLD_CLOSE) with a prefix pattern. V90's index on LOWER(name) no longer
-- serves that comparison; this one is built on the same expression, so the
-- prefix match stays an index range scan. text_pattern_ops lets a btree
-- answer LIKE 'abc%' whatever the database collation.
--
-- V90's index stays: the exact-name lookups still compare LOWER(name).
-- The combining accents after the folded letters (U+0300 grave, U+0301
-- acute, U+0302 circumflex, U+0303 tilde, U+0304 macron, U+0308 diaeresis,
-- U+030A ring, U+0327 cedilla) have no counterpart and are removed, so a
-- name stored decomposed ("e" then U+0301) folds as its composed form does
-- (PatientMatchKeys.COMBINING_ACCENTS, PatientRepository.FOLD_CLOSE_DECOMPOSED).
--
-- If PatientMatchKeys.NAME_FOLD_FROM / NAME_FOLD_TO / COMBINING_ACCENTS ever
-- change, this expression must change with them
-- (OrganisationAccentSearchPostgresIT.theFoldedNamePrefixIsAnIndexScan).
--
-- Strictly additive: CREATE INDEX IF NOT EXISTS, no schema change.
-- Rollback (manual): DROP INDEX IF EXISTS hospital.idx_hospitals_folded_name;
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_hospitals_folded_name
    ON hospital.hospitals (translate(lower(name),
        U&'àáâãäåāèéêëēìíîïīòóôõöōùúûüūýÿçñ\0300\0301\0302\0303\0304\0308\030A\0327',
        'aaaaaaaeeeeeiiiiioooooouuuuuyycn') text_pattern_ops);
