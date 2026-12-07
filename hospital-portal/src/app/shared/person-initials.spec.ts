import { personInitials } from './person-initials';
describe('personInitials', () => {
  for (const [name, expected] of [
    ['Patient Test 05', 'PT'],
    ['Patient Test', 'PT'],
    ['  Awa   Kaboré  ', 'AK'],
    ['Évelyne Démo Ouédraogo', 'ÉO'],
    ['Jean-Baptiste Traoré', 'JT'],
    ['Cher', 'C'],
    ['', '?'],
    ['05', '?'],
    ['E\u0301velyne Test', 'ÉT'],
  ] as const) {
    it(`keeps consistent name initials for ${name}`, () =>
      expect(personInitials(name).normalize('NFC')).toBe(expected));
  }
  it('handles an absent name', () => expect(personInitials(null)).toBe('?'));
});
