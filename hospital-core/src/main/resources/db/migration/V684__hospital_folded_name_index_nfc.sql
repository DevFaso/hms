-- =====================================================================
-- V684 — the hospital typeahead's folded-name index, on the name read in
-- composed form (follow-up to V683, QA R101-01)
--
-- V683 indexed translate(lower(name), <letters and combining accents>,
-- <plain letters>): it removed the combining accents of a name stored
-- decomposed. That also removed the cedilla of a decomposed "Ş", which the
-- typed side (read in NFC) keeps, so such a name was no longer found.
-- HospitalRepository now reads the name in composed form first,
-- normalize(name, NFC) (the nfc() of NfcFunctionContributor), then folds
-- exactly the letters PatientMatchKeys.NAME_FOLD_FROM lists. This index is
-- built on that expression, so the typed prefix stays an index range scan.
-- normalize() is immutable, so it can be indexed.
--
-- V683 is left as it ran (its checksum is recorded); its index, which no
-- query reads any more, is replaced here under the same name.
--
-- If PatientMatchKeys.NAME_FOLD_FROM / NAME_FOLD_TO ever change, this
-- expression must change with them
-- (OrganisationAccentSearchPostgresIT.theFoldedNamePrefixIsAnIndexScan).
--
-- Rollback (manual): DROP INDEX IF EXISTS hospital.idx_hospitals_folded_name;
-- then re-run V683's CREATE INDEX.
-- =====================================================================
DROP INDEX IF EXISTS hospital.idx_hospitals_folded_name;

CREATE INDEX idx_hospitals_folded_name
    ON hospital.hospitals (translate(lower(normalize(name, NFC)),
        'àáâãäåāèéêëēìíîïīòóôõöōùúûüūýÿçñ',
        'aaaaaaaeeeeeiiiiioooooouuuuuyycn') text_pattern_ops);
