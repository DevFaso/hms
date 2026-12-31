import {
  isGrowthAge,
  isRecordedMale,
  offersFundalHeight,
  offersHeadCircumference,
  offersMaternalConcerns,
} from './patient-measures';

describe('patient-measures (QA D1077)', () => {
  const now = new Date('2026-10-30T12:00:00').getTime();

  it('never offers a fundal height for a patient recorded as male', () => {
    expect(isRecordedMale('MALE')).toBeTrue();
    expect(isRecordedMale('m')).toBeTrue();
    // Round 19: the server's male values (ObstetricEligibility), not only MALE/M.
    expect(isRecordedMale('Homme')).toBeTrue();
    expect(isRecordedMale('masculin')).toBeTrue();
    expect(isRecordedMale('FEMALE')).toBeFalse();
    expect(offersFundalHeight('MALE')).toBeFalse();
    expect(offersFundalHeight('M')).toBeFalse();
    expect(offersFundalHeight('FEMALE')).toBeTrue();
    expect(offersFundalHeight(null)).toBeTrue();
  });

  it('offers head circumference on the growth tab age rule (under 20)', () => {
    expect(offersHeadCircumference('1961-05-01', now)).withContext('65 years old').toBeFalse();
    expect(offersHeadCircumference('2020-01-01', now)).toBeTrue();
    expect(offersHeadCircumference('2007-01-01', now)).withContext('19 years old').toBeTrue();
    expect(offersHeadCircumference('2006-01-01', now)).withContext('20 years old').toBeFalse();
    expect(offersHeadCircumference(null, now)).withContext('unknown DOB').toBeTrue();
    expect(isGrowthAge(null, now)).toBeFalse();
  });
});

describe('offersMaternalConcerns (QA r127 A-16)', () => {
  const today = new Date(2026, 11, 30);

  it('is not offered for a patient recorded male, whatever the age', () => {
    expect(offersMaternalConcerns('MALE', '1996-01-01', today)).toBeFalse();
    expect(offersMaternalConcerns('Homme', null, today)).toBeFalse();
  });

  it('is not offered for a woman known to be past the childbearing ages, or a young child', () => {
    expect(offersMaternalConcerns('FEMALE', '1967-11-30', today))
      .withContext('59')
      .toBeFalse();
    expect(offersMaternalConcerns('FEMALE', '1970-12-30', today))
      .withContext('56 today')
      .toBeFalse();
    expect(offersMaternalConcerns('FEMALE', '2020-05-09', today))
      .withContext('6')
      .toBeFalse();
  });

  it('is offered across the childbearing ages, both ends included', () => {
    expect(offersMaternalConcerns('FEMALE', '1970-12-31', today))
      .withContext('55')
      .toBeTrue();
    expect(offersMaternalConcerns('FEMALE', '2018-12-30', today))
      .withContext('8 today')
      .toBeTrue();
    expect(offersMaternalConcerns('FEMALE', '1996-06-15', today))
      .withContext('30')
      .toBeTrue();
    expect(offersMaternalConcerns('FEMALE', '1996-06-15T00:00:00', today)).toBeTrue();
  });

  it('stays offered when the sex or the date of birth is not known', () => {
    expect(offersMaternalConcerns(null, null, today)).toBeTrue();
    expect(offersMaternalConcerns('FEMALE', null, today)).toBeTrue();
    expect(offersMaternalConcerns('FEMALE', '', today)).toBeTrue();
    expect(offersMaternalConcerns('FEMALE', 'not a date', today)).toBeTrue();
    expect(offersMaternalConcerns(null, '1967-11-30', today))
      .withContext('sex unknown, 59')
      .toBeFalse();
    // A date of birth in the future is a wrong entry, not an age: the block stays.
    expect(offersMaternalConcerns('FEMALE', '2031-01-01', today)).toBeTrue();
  });
});
