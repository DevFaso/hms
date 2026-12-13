import { ParamMap } from '@angular/router';

/** What an account-link page needs of its route. */
export interface AccountLinkRoute {
  fragment?: string | null;
  queryParamMap: ParamMap;
}

/**
 * The single-use token of an e-mailed or texted account link (activation, password reset).
 *
 * The link carries it in the URL fragment (`…/verify#token=…`), which the browser never sends to
 * the host serving the portal. The page reads it here, clears the address bar and exchanges it by
 * POST. A link sent before this rule carried it in the query string and still works until it expires.
 *
 * D-SMS-5: a phone makes the link in a text message tappable by guessing where it ends, and can take
 * the punctuation of the sentence into it. No token is written with these characters (old ones:
 * letters, digits, `-` and `_`; new ones: letters and digits), so whatever trails the token is
 * dropped rather than sent as part of it.
 */
export function linkToken(route: AccountLinkRoute): string {
  const inFragment = new URLSearchParams(route.fragment ?? '').get('token');
  return withoutTrailingPunctuation(inFragment || route.queryParamMap.get('token') || '');
}

function withoutTrailingPunctuation(token: string): string {
  let end = token.length;
  while (end > 0 && TRAILING_PUNCTUATION.includes(token.charAt(end - 1))) {
    end--;
  }
  return token.slice(0, end);
}

/** Sentence punctuation, brackets, quotes and blanks: never part of a token. */
const TRAILING_PUNCTUATION = ' \t\n\r.,;:!?)]}>\'"»”’';
