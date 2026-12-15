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
  INJECTED: ['inject', 'inyec', 'perfus', 'infus'],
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
  if (OTHER_ROUTE_QUALIFIERS.some((word) => folded.includes(word))) return null;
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

/** True when the route is one the server reads and the form cannot be given by it. */
export function routeContradictsForm(
  route: string | null | undefined,
  form: string | null | undefined,
): boolean {
  const routes = routesForForm(form);
  const code = canonicalRoute(route);
  return !!routes && !!code && !routes.includes(code);
}

/**
 * The route the form starts with when a product is picked: the current one
 * when it fits, the only usual one for a form taken by mouth (PO) or a
 * suppository (PR), and none for an injectable, where the prescriber chooses
 * between IV, IM and SC. A form that is not judged keeps the current route.
 */
export function defaultRouteForForm(
  form: string | null | undefined,
  current: string | null | undefined,
): string {
  const family = formFamilyOf(form);
  if (!family) return current ?? '';
  const code = canonicalRoute(current);
  if (code && FORM_FAMILY_ROUTES[family].includes(code)) return current ?? '';
  return family === 'INJECTED' ? '' : FORM_FAMILY_ROUTES[family][0];
}
