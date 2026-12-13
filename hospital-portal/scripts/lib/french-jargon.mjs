// Standard clinical/administrative acronyms and French emphasis, not enum wire values.
const WORDS = new Set(
  `ACTIF ACVPU APGAR APPRENTISSAGE BITNEST CAMEG CARDIO CEMAC CHEVET CLIA CLSI CNIB CNSS CNTS
   CONSULTATION COORDINATION CORS CPON CRADLE CRITIQUE CRTS DICOM DISCORDANCE DOCUMENT EMPI
   FHIR FOIS GATPA HELLP HIPAA HMAC HTTPS JPEG JSON LDAP LECTURE LOINC MATERNELS MEWS MODE
   MONDE NHIS NORMAL OAPI ORIENTATIONS PACS PANELS PATIENT POLST PROGRAMMES RCCM RETARD RGPD
   SARL SBAR SEULE SIMR SMTP SOAP SOAPIE SOINS SRAS STAT TACO TECH TEST TOTP TOUS TOUT TRAITEMENT
   TRALI UEMOA URGENTES UTILISATEUR VARIANTE`.split(/\s+/),
);

// These fields ask an administrator to enter a literal machine code; translating the example would break it.
const CODE_EXAMPLES = {
  'REGION_POLICY.FIELD.EXPORT_PLACEHOLDER': new Set(['GDPR_PORTABILITY']),
  'ROLES.CODE_PLACEHOLDER_EXAMPLE': new Set(['ROLE_PHARMACIST']),
  'BILLING.PRICE_LIST.IMPORT.INTRO': new Set(['AAAA']), // French date-format example.
};

const JARGON =
  /\(UI\)|\b(?:UUID|JWT|FeatureFlag|feature|Stub|staging|dataElement)\b|ensembles?\s+d[’']ordres?|total serveur|min-iat|FORCE LOGOUT|RESET ALL MFA|\b(?:837|835)\b/iu;

function proseProblems(value, path) {
  const problems = [];
  const prose = value.replace(/\{\{[^}]*\}\}/gu, '');
  if (JARGON.test(prose)) problems.push(`${path}: technical jargon`);
  if (
    /chargé(?:e?s|\(e\)s|\(s\))/u.test(prose) &&
    !/n[’']ont pas pu être|précédemment/u.test(prose)
  ) {
    problems.push(`${path}: implementation wording for list scope`);
  }
  for (const token of prose.match(/(?<![\p{L}\p{N}_])[A-Z][A-Z_]{3,}(?![\p{L}\p{N}_])/gu) ?? []) {
    if (!WORDS.has(token) && !CODE_EXAMPLES[path]?.has(token))
      problems.push(`${path}: unlabelled token ${token}`);
  }
  return problems;
}

export function frenchJargonProblems(resource) {
  const problems = [];
  function visit(value, path) {
    if (value && typeof value === 'object') {
      for (const [key, child] of Object.entries(value)) visit(child, path ? `${path}.${key}` : key);
    } else if (typeof value === 'string') {
      problems.push(...proseProblems(value, path));
    }
  }
  visit(resource, '');
  return problems;
}
