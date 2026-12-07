export type FrenchPreposition = 'de' | 'à' | 'auprès de';
const VOWEL_Y_NAME = /^(yves|yvette|yvonne|yvan|yvon)(?=$|[^\p{L}])/iu;

function withArticle(noun: string, kind: string, at: boolean): string {
  switch (kind) {
    case 'le':
      return `${at ? 'au' : 'du'} ${noun}`;
    case 'les':
      return `${at ? 'aux' : 'des'} ${noun}`;
    case 'la':
      return `${at ? 'à la' : 'de la'} ${noun}`;
    default:
      return `${at ? 'à l’' : 'de l’'}${noun}`;
  }
}

function atPlace(name: string, noun: string, at: boolean): string {
  if (['hôpital', 'hopital', 'unité', 'unite'].includes(noun)) {
    return `${at ? 'à l’' : 'de l’'}${name}`;
  }
  return withArticle(name, ['clinique', 'pharmacie'].includes(noun) ? 'la' : 'le', at);
}

/** Format a displayed name, without changing the stored name. */
export function frenchPhrase(
  value: string,
  preposition: FrenchPreposition,
  isPlace = false,
): string {
  const name = value.trim();
  const near = preposition.toLowerCase() === 'auprès de';
  const at = preposition.toLowerCase() === 'à';
  const prefix = near ? 'auprès ' : '';
  const article = /^(le|la|les)\s+|^(l[’'])/iu.exec(name);
  const place =
    /^(centre|hôpital|hopital|clinique|laboratoire|pharmacie|service|unité|unite)(?=$|[^\p{L}])/iu.exec(
      name,
    );
  let result: string;
  if (isPlace && article) {
    const noun = name.slice(article[0].length);
    const kind = (article[1] ?? article[2]).toLowerCase();
    result = prefix + withArticle(noun, kind, at);
  } else if (isPlace && place) {
    const noun = place[1].toLowerCase();
    result = prefix + atPlace(name, noun, at);
  } else if (
    !at &&
    (/^[aeiouàâäéèêëîïôöùûüœæ]/iu.test(name) ||
      VOWEL_Y_NAME.test(name) ||
      /^(henri|henriette|hélène|hélio|honoré|hugo|hubert|hôpital|hopital)(?=$|[^\p{L}])/iu.test(
        name,
      ))
  ) {
    result = `${prefix}d’${name}`;
  } else result = `${prefix}${at ? 'à' : 'de'} ${name}`;
  return preposition[0] === preposition[0].toUpperCase()
    ? result[0].toUpperCase() + result.slice(1)
    : result;
}
