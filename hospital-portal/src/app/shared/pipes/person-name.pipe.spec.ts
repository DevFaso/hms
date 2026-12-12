import { PersonNamePipe, personName } from './person-name.pipe';

describe('personName', () => {
  it('normalizes whitespace inside and between all name parts', () => {
    const parts = { firstName: '  Ada  ', middleName: '  Marie\tRose ', lastName: '  Kaboré  ' };
    expect(personName(parts)).toBe('Ada Marie Rose Kaboré');
    expect(new PersonNamePipe().transform(parts)).toBe('Ada Marie Rose Kaboré');
  });

  it('omits blank parts without leaving gaps', () => {
    expect(personName({ firstName: '  Ada ', middleName: ' ', lastName: ' ' })).toBe('Ada');
    expect(personName(null)).toBe('');
  });
});
