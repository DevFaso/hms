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
-- The name is read in composed form first (normalize(name, NFC), the
-- nfc() of NfcFunctionContributor), so a name stored decomposed ("e" then
-- U+0301) folds as its composed spelling, and as the typed side, which is
-- read in NFC, does. normalize() is immutable, so it can be indexed.
--
-- If PatientMatchKeys.NAME_FOLD_FROM / NAME_FOLD_TO ever change, this
-- expression must change with them
-- (OrganisationAccentSearchPostgresIT.theFoldedNamePrefixIsAnIndexScan).
--
-- Strictly additive: CREATE INDEX IF NOT EXISTS, no schema change.
-- Rollback (manual): DROP INDEX IF EXISTS hospital.idx_hospitals_folded_name;
-- =====================================================================
CREATE INDEX IF NOT EXISTS idx_hospitals_folded_name
    ON hospital.hospitals (translate(lower(normalize(name, NFC)),
        'àáâãäåāèéêëēìíîïīòóôõöōùúûüūýÿçñ',
        'aaaaaaaeeeeeiiiiioooooouuuuuyycn') text_pattern_ops);
