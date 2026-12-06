const WORD = /\p{L}[\p{L}\p{M}\p{N}]*/gu;
const SEGMENT_BREAKS = new Set([
  '.',
  '!',
  '?',
  ':',
  ';',
  '«',
  '“',
  '‘',
  '"',
  '·',
  '—',
  '–',
  '|',
  '/',
  '(',
  '[',
]);

function entries(resource, path = '') {
  return Object.entries(resource ?? {}).flatMap(([key, value]) => {
    const full = path ? `${path}.${key}` : key;
    return typeof value === 'string' ? [[full, value]] : entries(value, full);
  });
}

function prose(value, policy) {
  const blank = (text) => ' '.repeat(text.length);
  let result = value
    .replace(/\{\{[^{}]*\}\}/gu, blank)
    .replace(/<\/?[A-Za-z][^<>]*>/gu, blank)
    .replace(/\S+/gu, (text) =>
      text.includes('@') || text.startsWith('https://') || text.startsWith('http://')
        ? blank(text)
        : text,
    );
  for (const phrase of policy.properPhrases) result = result.replaceAll(phrase, blank(phrase));
  return result;
}

function commonWords(rows, policy) {
  const counts = new Map();
  for (const [, value] of rows) {
    for (const match of prose(value, policy).matchAll(WORD)) {
      const word = match[0];
      if (word === word.toLocaleLowerCase('fr')) counts.set(word, (counts.get(word) ?? 0) + 1);
    }
  }
  return new Set([
    ...policy.commonWords,
    ...[...counts].filter(([, n]) => n >= 3).map(([word]) => word),
  ]);
}

function startsSegment(prefix) {
  if (!/\p{L}/u.test(prefix)) return true;
  const trimmed = prefix.trimEnd();
  if (trimmed.endsWith(' -')) return true;
  if (SEGMENT_BREAKS.has(trimmed.at(-1))) return true;
  // Opening prose quotes are boundaries; the apostrophe in d’Admission is not one.
  return ["'", '’'].includes(trimmed.at(-1)) && !/\p{L}/u.test(trimmed.at(-2) ?? '');
}

function titleCaseWord(word) {
  const [first, ...rest] = [...word];
  return (
    word.length > 1 &&
    first !== first.toLocaleLowerCase('fr') &&
    rest.join('') === rest.join('').toLocaleLowerCase('fr') &&
    word !== word.toLocaleUpperCase('fr')
  );
}

function capitalisedCommonWords(value, policy, common) {
  const text = prose(value, policy);
  const proper = new Set(policy.properWords.map((word) => word.toLocaleLowerCase('fr')));
  return [...text.matchAll(WORD)]
    .filter((match) => {
      const word = match[0];
      const lower = word.toLocaleLowerCase('fr');
      return (
        titleCaseWord(word) &&
        common.has(lower) &&
        !proper.has(lower) &&
        !startsSegment(text.slice(0, match.index))
      );
    })
    .map((match) => match[0]);
}

function isLabel(path, policy) {
  return (
    path.startsWith('NAV.') ||
    path.startsWith('PORTAL.ENUM.') ||
    /(?:^|_)(TITLE|HEADING|LABEL|EYEBROW)$/u.test(path.split('.').at(-1)) ||
    policy.strictPaths.includes(path)
  );
}

export function frenchSentenceCaseProblems(resource, policy) {
  const rows = entries(resource);
  const common = commonWords(rows, policy);
  return rows.flatMap(([path, value]) => {
    if (policy.excludedPaths[path]) return [];
    const words = capitalisedCommonWords(value, policy, common);
    const threshold = isLabel(path, policy) ? 1 : 2;
    return words.length >= threshold
      ? [`${path}: non-initial common words ${words.join(', ')}`]
      : [];
  });
}
