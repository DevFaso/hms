function at(resource, path) {
  return path.split('.').reduce((value, key) => value?.[key], resource);
}

function inclusiveProblems(resource, path = '') {
  if (typeof resource === 'string') {
    return /\p{L}·\p{L}/u.test(resource)
      ? [`${path}: use the established parenthetical inclusive form`]
      : [];
  }
  return Object.entries(resource ?? {}).flatMap(([key, value]) =>
    inclusiveProblems(value, path ? `${path}.${key}` : key),
  );
}

function familyProblems(resource, family, server) {
  const problems = [];
  const actual = at(resource, `PORTAL.ENUM.${family.group}`) ?? {};
  if (Object.keys(actual).sort().join('|') !== Object.keys(family.labels).sort().join('|')) {
    problems.push(`${family.group}: review agreement for every added or removed status`);
  }
  for (const [code, label] of Object.entries(family.labels)) {
    if (actual[code] !== label)
      problems.push(`${family.group}.${code}: expected ${label} (${family.noun})`);
    // UNKNOWN is the portal's fallback badge, not a persisted status or a server refusal label.
    if (family.server && code !== 'UNKNOWN') {
      const { file, prefix } = family.server;
      if (server[file]?.[prefix + code] !== label)
        problems.push(`${file}:${prefix}${code}: match the portal label`);
    }
  }
  return problems;
}

export function frenchStatusAgreementProblems(resource, policy, server = {}) {
  return [
    ...inclusiveProblems(resource),
    ...policy.families.flatMap((family) => familyProblems(resource, family, server)),
    ...Object.entries(policy.aliases).flatMap(([key, expected]) =>
      at(resource, key) === expected ? [] : [`${key}: expected ${expected}`],
    ),
  ];
}

export function statusProperties(source) {
  return Object.fromEntries(
    source.split(/\r?\n/u).flatMap((line) => {
      const match = /^([^#!\s][^=]*)=(.*)$/u.exec(line);
      return match ? [[match[1], match[2]]] : [];
    }),
  );
}
