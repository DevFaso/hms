import { medicineWrap, MedicineWrapPipe } from './medicine-wrap.pipe';

const NBSP = '\u00a0';
const ZWSP = '\u200b';

describe('medicineWrap (QA r117: « Paracétamo / l 500 mg »)', () => {
  it('keeps a number with its unit', () => {
    expect(medicineWrap('Paracétamol 500 mg comprimé')).toBe(`Paracétamol 500${NBSP}mg comprimé`);
    expect(medicineWrap('Paracétamol 1 g')).toBe(`Paracétamol 1${NBSP}g`);
    expect(medicineWrap('Chlorhexidine 2 % solution')).toBe(`Chlorhexidine 2${NBSP}% solution`);
    expect(medicineWrap('15 mg/kg')).toBe(`15${NBSP}mg/${ZWSP}kg`);
  });

  it('keeps the groups of a large number together, and the number with its unit', () => {
    expect(medicineWrap('Paracétamol 1 000 mg')).toBe(`Paracétamol 1${NBSP}000${NBSP}mg`);
    expect(medicineWrap('Vitamine A 200 000 UI')).toBe(`Vitamine A 200${NBSP}000${NBSP}UI`);
  });

  it('lets a line end after a slash or a plus between two words, and nowhere inside a word', () => {
    expect(medicineWrap('Amoxicilline/acide clavulanique 500 mg/125 mg')).toBe(
      `Amoxicilline/${ZWSP}acide clavulanique 500${NBSP}mg/${ZWSP}125${NBSP}mg`,
    );
    expect(medicineWrap('Fer+acide folique')).toBe(`Fer+${ZWSP}acide folique`);
  });

  it('leaves a ratio of numbers and a hyphenated name as they are', () => {
    expect(medicineWrap('Artéméther-luméfantrine 20/120 mg')).toBe(
      `Artéméther-luméfantrine 20/120${NBSP}mg`,
    );
  });

  it('does not join a number to an ordinary word', () => {
    expect(medicineWrap('Vitamine B 12 comprimés')).toBe('Vitamine B 12 comprimés');
    expect(medicineWrap('3 fois par jour')).toBe('3 fois par jour');
    expect(medicineWrap('4 gélules')).toBe('4 gélules');
  });

  it('gives an empty text for a missing name', () => {
    expect(new MedicineWrapPipe().transform(null)).toBe('');
    expect(new MedicineWrapPipe().transform(undefined)).toBe('');
  });
});
