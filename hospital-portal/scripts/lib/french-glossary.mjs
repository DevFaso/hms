export function glossaryProblems(messages, rules) {
  const problems = [];
  const compiled = rules.map((rule) => ({
    ...rule,
    keys: rule.keys ? new RegExp(rule.keys) : null,
    exceptKeys: rule.exceptKeys ? new RegExp(rule.exceptKeys) : null,
    forbidden: new RegExp(rule.forbidden, 'iu'),
    ignoreText: rule.ignoreText ? new RegExp(rule.ignoreText, 'giu') : null,
  }));
  function visit(object, prefix = '') {
    for (const [name, value] of Object.entries(object)) {
      const key = prefix ? `${prefix}.${name}` : name;
      if (typeof value === 'object' && value !== null) {
        visit(value, key);
      } else if (typeof value === 'string') {
        for (const rule of compiled) {
          if (rule.keys && !rule.keys.test(key)) continue;
          if (rule.exceptKeys?.test(key)) continue;
          const text = rule.ignoreText ? value.replace(rule.ignoreText, '') : value;
          if (rule.forbidden.test(text)) problems.push(`${key}: ${rule.concept}`);
        }
      }
    }
  }
  visit(messages);
  return problems;
}
