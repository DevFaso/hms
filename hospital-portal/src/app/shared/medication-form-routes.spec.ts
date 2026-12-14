import {
  defaultRouteForForm,
  formFamilyOf,
  routeContradictsForm,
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
    for (const form of ['CREAM', 'DROPS', 'SUSPENSION', 'POWDER', 'Ampoule buvable', '', null]) {
      expect(formFamilyOf(form)).toBeNull();
      expect(routesForForm(form)).toBeNull();
    }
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
