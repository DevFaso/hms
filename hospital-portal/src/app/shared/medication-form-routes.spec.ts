import {
  defaultRouteForForm,
  defaultRouteForProduct,
  formFamilyOf,
  formStatedRoutes,
  productRoutes,
  routeContradictsForm,
  routeContradictsProduct,
  routesForForm,
} from './medication-form-routes';

/** QA R101-02: an injectable defaulted to « Orale (PO) » and went through unflagged. */
describe('medication form routes', () => {
  it('reads the family a form plainly names', () => {
    expect(formFamilyOf('INJECTION')).toBe('INJECTED');
    expect(formFamilyOf('Solution injectable')).toBe('INJECTED');
    expect(formFamilyOf('Solución inyectable')).toBe('INJECTED');
    expect(formFamilyOf('TABLET')).toBe('SWALLOWED');
    expect(formFamilyOf('Comprimé pelliculé')).toBe('SWALLOWED');
    expect(formFamilyOf('Gélule')).toBe('SWALLOWED');
    expect(formFamilyOf('SYRUP')).toBe('SWALLOWED');
    expect(formFamilyOf('SUPPOSITORY')).toBe('RECTAL');
  });

  it('does not judge a form that names no way of giving it, or more than one', () => {
    for (const form of [
      'CREAM',
      'DROPS',
      'SUSPENSION',
      'POWDER',
      'Solution injectable ou buvable',
      '',
      null,
    ]) {
      expect(formFamilyOf(form)).toBeNull();
      expect(routesForForm(form)).toBeNull();
    }
  });

  it('review of #1671: a route the form states wins over the kind of product', () => {
    // A route no family covers: not judged, so nothing defaults to PO and INH raises no warning.
    for (const form of [
      'Capsule for inhalation',
      'Gélule pour inhalation',
      'INHALER',
      'Comprimé vaginal',
      'Vaginal tablet',
      'Capsule ophtalmique',
      'Ophthalmic ampoule',
      'Comprimé pour solution cutanée',
    ]) {
      expect(formFamilyOf(form)).toBeNull();
      expect(defaultRouteForForm(form, 'INH')).toBe('INH');
      expect(routeContradictsForm('INH', form)).toBeFalse();
      // The server's alert does not judge it; the product check does (round 2).
      expect(routeContradictsForm('PO', form)).toBeFalse();
      expect(routeContradictsProduct('PO', form, null)).toBeTrue();
    }
    // A stated route decides.
    expect(formFamilyOf('Ampoule buvable')).toBe('SWALLOWED');
    expect(formFamilyOf('Comprimé pour solution injectable')).toBe('INJECTED');
    expect(formFamilyOf('Poudre pour solution injectable')).toBe('INJECTED');
    expect(formFamilyOf('Capsule rectale')).toBe('RECTAL');
    expect(defaultRouteForForm('Comprimé pour solution injectable', 'PO')).toBe('');
    // With no such word, the kind of product still decides.
    expect(formFamilyOf('CAPSULE')).toBe('SWALLOWED');
  });

  it('review of #1671 round 3: a subcutaneous injectable is injected, not a skin form', () => {
    expect(formFamilyOf('Solution injectable sous-cutanée')).toBe('INJECTED');
    expect(formFamilyOf('Stylo prérempli sous-cutané')).toBe('INJECTED');
    expect(formFamilyOf('Subcutaneous injection')).toBe('INJECTED');
    expect(formFamilyOf('Crème cutanée')).toBeNull();
    expect(formFamilyOf('Patch transdermique')).toBeNull();
    expect(formFamilyOf('Solution for injection or inhalation')).toBeNull();
    expect(routeContradictsForm('PO', 'Solution injectable sous-cutanée')).toBeTrue();
    expect(routeContradictsForm('SC', 'Solution injectable sous-cutanée')).toBeFalse();
  });

  it('offers IV, IM and SC for an injectable and leaves the choice to the prescriber', () => {
    expect(routesForForm('INJECTION')).toEqual(['IV', 'IM', 'SC']);
    expect(defaultRouteForForm('INJECTION', 'PO')).toBe('');
    expect(defaultRouteForForm('INJECTION', 'IM')).toBe('IM');
  });

  it('starts a form taken by mouth on PO and a suppository on PR', () => {
    expect(defaultRouteForForm('TABLET', 'IV')).toBe('PO');
    expect(defaultRouteForForm('TABLET', 'SL')).toBe('SL');
    expect(defaultRouteForForm('SUPPOSITORY', 'PO')).toBe('PR');
  });

  it('keeps the route of a form it does not judge', () => {
    expect(defaultRouteForForm('CREAM', 'TOP')).toBe('TOP');
    expect(defaultRouteForForm(undefined, 'PO')).toBe('PO');
  });

  it("review of #1671 round 2: the product's recorded route wins over its form", () => {
    expect(productRoutes('Solution pour perfusion', 'IV')).toEqual(['IV']);
    expect(defaultRouteForProduct('Solution pour perfusion', 'IV', 'PO')).toBe('IV');
    expect(defaultRouteForProduct('Solution pour perfusion', 'IV', 'IV')).toBe('IV');
    expect(routeContradictsProduct('IM', 'Solution pour perfusion', 'IV')).toBeTrue();
    expect(routeContradictsProduct('IV', 'Solution pour perfusion', 'IV')).toBeFalse();
    // A recorded route the server does not read says nothing: the form decides.
    expect(productRoutes('INJECTION', 'par la sonde')).toEqual(['IV', 'IM', 'SC']);
  });

  it('review of #1671 round 2: a form that names its injected route offers that route only', () => {
    expect(formStatedRoutes('Solution pour perfusion IV')).toEqual(['IV']);
    expect(productRoutes('Solution pour perfusion intraveineuse', null)).toEqual(['IV']);
    expect(productRoutes('Solution injectable IM/IV', null)).toEqual(['IV', 'IM']);
    // « sous-cutanée » is an injected route, not a form for the skin.
    expect(productRoutes('Solution injectable sous-cutanée', null)).toEqual(['SC']);
    expect(routeContradictsProduct('SC', 'Solution injectable sous-cutanée', null)).toBeFalse();
    expect(defaultRouteForProduct('Solution pour perfusion IV', null, 'PO')).toBe('IV');
    expect(routeContradictsProduct('IM', 'Solution pour perfusion IV', null)).toBeTrue();
    // Words that merely contain the letters do not name a route.
    expect(formStatedRoutes('Comprimé')).toEqual([]);
    expect(formStatedRoutes('Vial')).toEqual([]);
  });

  it('review of #1671 round 2: a form given by another route clears PO and leaves the choice', () => {
    expect(productRoutes('Capsule for inhalation', null)).toEqual([]);
    expect(defaultRouteForProduct('Capsule for inhalation', null, 'PO')).toBe('');
    expect(defaultRouteForProduct('Capsule for inhalation', null, 'INH')).toBe('INH');
    expect(routeContradictsProduct('PO', 'Capsule for inhalation', null)).toBeTrue();
    expect(routeContradictsProduct('IV', 'Comprimé vaginal', null)).toBeTrue();
    expect(routeContradictsProduct('INH', 'Capsule for inhalation', null)).toBeFalse();
    expect(routeContradictsProduct('', 'Capsule for inhalation', null)).toBeFalse();
  });

  it('flags a route the form cannot be given by, whatever way the route is written', () => {
    expect(routeContradictsForm('PO', 'INJECTION')).toBeTrue();
    expect(routeContradictsForm('Orale (PO)', 'Solution injectable')).toBeTrue();
    expect(routeContradictsForm('IV', 'TABLET')).toBeTrue();
    expect(routeContradictsForm('IV', 'INJECTION')).toBeFalse();
    expect(routeContradictsForm('', 'INJECTION')).toBeFalse();
    expect(routeContradictsForm('par la sonde', 'INJECTION')).toBeFalse();
    expect(routeContradictsForm('PO', 'CREAM')).toBeFalse();
  });
});
