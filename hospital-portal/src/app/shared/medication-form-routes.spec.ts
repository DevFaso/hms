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
      expect(routeContradictsForm('PO', form)).toBeFalse();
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
