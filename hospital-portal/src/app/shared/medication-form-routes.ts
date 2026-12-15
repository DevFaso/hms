import { canonicalRoute } from './pipes/medication-route.pipe';

/**
 * QA R101-02: how a product's form is given, where its name says so plainly.
 * Mirrors `OrderedRoute.FormFamily` on the server (the words, the qualifiers
 * and the routes), which raises the critical alert; `RouteFormPortalMirrorTest`
 * keeps the two equal. Here it only picks the route offered first and shows the warning
 * before the save.
 */
export type FormFamily = 'SWALLOWED' | 'INJECTED' | 'RECTAL';

/** The words that name the family's kind of product (a tablet, an ampoule, a suppository). */
export const FORM_FAMILY_WORDS: Readonly<Record<FormFamily, readonly string[]>> = {
  SWALLOWED: [
    'tablet',
    'comprim',
    'capsule',
    'capsula',
    'gelule',
    'syrup',
    'sirop',
    'jarabe',
    'sachet',
  ],
  INJECTED: ['ampoule', 'ampule'],
  RECTAL: ['suppos', 'suposit'],
};

/** The words that state the family's route outright; they win over the kind of product. */
export const FORM_FAMILY_QUALIFIERS: Readonly<Record<FormFamily, readonly string[]>> = {
  SWALLOWED: ['oral', 'buvable'],
  INJECTED: ['inject', 'inyec', 'perfus', 'infus', 'sous-cut', 'sous cut', 'subcut', 'sub-cut'],
  RECTAL: ['rectal'],
};

/**
 * Words that say the form is given by a route no family covers (inhaled,
 * vaginal, in the eye, the nose or the ear, on the skin): a form that carries
 * one is not judged, whatever else it says.
 */
export const OTHER_ROUTE_QUALIFIERS: readonly string[] = [
  'inhal',
  'nebul',
  'vagin',
  'ophtalm',
  'ophthalm',
  'oftalm',
  'nasal',
  'auricul',
  'cutan',
  'topi',
  'derm',
];

export const FORM_FAMILY_ROUTES: Readonly<Record<FormFamily, readonly string[]>> = {
  SWALLOWED: ['PO', 'SL'],
  INJECTED: ['IV', 'IM', 'SC'],
  RECTAL: ['PR'],
};

/** The subcutaneous words, read as injected before the skin word « cutan » is looked for. */
const SUBCUTANEOUS = /sous[- ]?cut|sub-?cut/g;

const FAMILIES: readonly FormFamily[] = ['SWALLOWED', 'INJECTED', 'RECTAL'];

function fold(form: string): string {
  return form
    .trim()
    .normalize('NFD')
    .replace(/\p{M}+/gu, '')
    .toLowerCase();
}

/**
 * The family a catalogue form plainly names, or null. What the form says about
 * its route wins over the kind of product: a route outside the families
 * (« capsule for inhalation ») is not judged, and a stated route decides
 * (« ampoule buvable » is taken by mouth). With no such word the kind of
 * product decides. A form that names no family (a cream, drops), or two at the
 * same level, is not judged.
 */
export function formFamilyOf(form: string | null | undefined): FormFamily | null {
  if (!form?.trim()) return null;
  const folded = fold(form);
  // Review of #1671: « sous-cutanée » is an injected route, not a form applied to the skin
  // (« cutan »); only those words are set aside before the words of other routes are read.
  const otherWords = folded.replace(SUBCUTANEOUS, ' ');
  if (OTHER_ROUTE_QUALIFIERS.some((word) => otherWords.includes(word))) return null;
  const stated = FAMILIES.filter((family) =>
    FORM_FAMILY_QUALIFIERS[family].some((word) => folded.includes(word)),
  );
  if (stated.length > 0) return stated.length === 1 ? stated[0] : null;
  const named = FAMILIES.filter((family) =>
    FORM_FAMILY_WORDS[family].some((word) => folded.includes(word)),
  );
  return named.length === 1 ? named[0] : null;
}

/** The route codes this form is given by, or null when the form is not judged. */
export function routesForForm(form: string | null | undefined): readonly string[] | null {
  const family = formFamilyOf(form);
  return family ? FORM_FAMILY_ROUTES[family] : null;
}

/**
 * Review of #1671: the words by which a form names one injected route outright
 * (« solution pour perfusion intraveineuse », « IV infusion », « injectable
 * sous-cutanée »). Read before the words of a route no family covers, so
 * « sous-cutanée » is not taken for a form applied to the skin. Portal only:
 * the server's alert still judges the family of the form.
 */
export const FORM_STATED_ROUTES: Readonly<Record<string, readonly string[]>> = {
  IV: ['intraven', 'intravein'],
  IM: ['intramusc'],
  SC: ['sous-cut', 'sous cut', 'subcut', 'sub-cut'],
};

/** The route abbreviations a form may carry as a word of its own (« Perfusion IV », « Solution IM/IV »). */
const FORM_STATED_ABBREVIATIONS: Readonly<Record<string, RegExp>> = {
  IV: /(^|[^a-z])i\.?v\.?([^a-z]|$)/,
  IM: /(^|[^a-z])i\.?m\.?([^a-z]|$)/,
  SC: /(^|[^a-z])s\.?c\.?([^a-z]|$)/,
};

/** The injected routes the form names outright, in IV, IM, SC order; empty when it names none. */
export function formStatedRoutes(form: string | null | undefined): readonly string[] {
  if (!form?.trim()) return [];
  const folded = fold(form);
  return Object.keys(FORM_STATED_ROUTES).filter(
    (code) =>
      FORM_STATED_ROUTES[code].some((word) => folded.includes(word)) ||
      FORM_STATED_ABBREVIATIONS[code].test(folded),
  );
}

/** True when the form states a route none of the families covers (inhaled, vaginal, in the eye...). */
export function formNamesAnotherRoute(form: string | null | undefined): boolean {
  if (!form?.trim()) return false;
  const folded = fold(form);
  return OTHER_ROUTE_QUALIFIERS.some((word) => folded.includes(word));
}

/**
 * Review of #1671: the routes a catalogue product is given by. Its recorded
 * route, when it reads as one route, wins; then the injected routes its form
 * names outright (an IV-labelled infusion offers IV only); a form that states
 * a route outside the families offers none of the families' routes (an empty
 * list: the prescriber chooses); else the routes of the form's family; null
 * when nothing says.
 */
export function productRoutes(
  form: string | null | undefined,
  productRoute: string | null | undefined,
): readonly string[] | null {
  const recorded = canonicalRoute(productRoute);
  if (recorded) return [recorded];
  const stated = formStatedRoutes(form);
  if (stated.length > 0) return stated;
  if (formNamesAnotherRoute(form)) return [];
  return routesForForm(form);
}

/**
 * True when the route is one the server reads and the product cannot be given
 * by it (its recorded route, the route its form names, or its form's family).
 */
export function routeContradictsProduct(
  route: string | null | undefined,
  form: string | null | undefined,
  productRoute: string | null | undefined,
): boolean {
  const routes = productRoutes(form, productRoute);
  const code = canonicalRoute(route);
  if (!routes || !code) return false;
  if (routes.length === 0) {
    // A form given by another route: none of the families' routes fits it.
    return FAMILIES.some((family) => FORM_FAMILY_ROUTES[family].includes(code));
  }
  return !routes.includes(code);
}

/**
 * True when the route is one the server reads and the form's family cannot be
 * given by it: the mismatch the server's critical alert raises, for which the
 * save asks for a reason.
 */
export function routeContradictsForm(
  route: string | null | undefined,
  form: string | null | undefined,
): boolean {
  const routes = routesForForm(form);
  const code = canonicalRoute(route);
  return !!routes && !!code && !routes.includes(code);
}

/**
 * The route the order starts with when a product is picked: the current one
 * when it fits, the product's only route when it has one (its recorded route,
 * PO for a form taken by mouth, PR for a suppository), and none when the
 * prescriber must choose (an injectable: IV, IM or SC; a form given by another
 * route). A product nothing is known about keeps the current route; an
 * incompatible current route (the initial PO) is cleared.
 */
export function defaultRouteForProduct(
  form: string | null | undefined,
  productRoute: string | null | undefined,
  current: string | null | undefined,
): string {
  const routes = productRoutes(form, productRoute);
  if (!routes) return current ?? '';
  const code = canonicalRoute(current);
  if (code && !routeContradictsProduct(current, form, productRoute)) return current ?? '';
  if (routes.length === 1) return routes[0];
  // A form taken by mouth starts on PO (SL is the exception); an injectable or a form given by
  // another route leaves the choice to the prescriber.
  return !canonicalRoute(productRoute) && formFamilyOf(form) === 'SWALLOWED' ? routes[0] : '';
}

/** `defaultRouteForProduct` for a product whose recorded route is not known. */
export function defaultRouteForForm(
  form: string | null | undefined,
  current: string | null | undefined,
): string {
  return defaultRouteForProduct(form, null, current);
}

/**
 * Review of #1671 round 5: the words of the other routes the prescription form
 * offers (inhaled, nebulised, on the skin). A form given by a route it does not
 * offer (vaginal, in the eye, the nose or the ear) may be saved with no route
 * recorded rather than forced onto a wrong one.
 */
const OFFERED_OTHER_ROUTE_WORDS: readonly string[] = ['inhal', 'nebul', 'cutan', 'topi', 'derm'];

/** True when the form names another route the route list offers, so a choice is asked for. */
export function formOtherRouteOffered(form: string | null | undefined): boolean {
  if (!form?.trim()) return false;
  const otherWords = fold(form).replace(SUBCUTANEOUS, ' ');
  return OFFERED_OTHER_ROUTE_WORDS.some((word) => otherWords.includes(word));
}
