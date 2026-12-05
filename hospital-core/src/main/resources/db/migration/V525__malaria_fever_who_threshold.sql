-- V525 (go-live C1): the malaria advisory applies the WHO fever threshold.
--
-- WHO, Guidelines for the treatment of malaria (3rd ed., 2015): in an endemic area malaria is suspected from
-- "a history of fever or temperature >= 37.5 C and no other obvious cause". The rule read 38.5 C. Its card
-- text comes from the message bundles; this row is their fallback and is what an administrator reads, so it
-- is corrected with the rule. Only the seeded text is replaced: a summary someone edited is left alone.

UPDATE clinical.bpa_protocols
   SET summary = 'Patient has a recorded temperature ≥37.5°C in the last 24h with no active anti-malarial therapy. Order rapid diagnostic test or thick-and-thin smear; treat per WHO guideline if positive.',
       updated_at = NOW()
 WHERE protocol_code = 'MALARIA_FEVER'
   AND summary = 'Patient has documented fever ≥38.5°C in the last 24h with no active anti-malarial therapy. Order rapid diagnostic test or thick-and-thin smear; treat per WHO guideline if positive.';
