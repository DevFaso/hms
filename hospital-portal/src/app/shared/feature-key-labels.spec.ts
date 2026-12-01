import en from '../../assets/i18n/en.json';
import es from '../../assets/i18n/es.json';
import fr from '../../assets/i18n/fr.json';
import { FEATURE_KEY_CATALOG, featureKeyTitleKey } from './feature-key-labels';

/** Reads a dotted key in a locale file; undefined when it is missing. */
function lookup(bundle: unknown, key: string): unknown {
  return key
    .split('.')
    .reduce<unknown>(
      (node, part) =>
        node && typeof node === 'object' ? (node as Record<string, unknown>)[part] : undefined,
      bundle,
    );
}

describe('feature key labels', () => {
  it('names the modules a plan sells, so a plan card never shows « lab » or « billing » (D4700)', () => {
    for (const key of ['lab', 'billing', 'pharmacy', 'imaging', 'maternity']) {
      expect(featureKeyTitleKey(key)).withContext(key).not.toBeNull();
    }
    expect(lookup(fr, featureKeyTitleKey('lab')!)).toBe('Laboratoire');
    expect(lookup(en, featureKeyTitleKey('lab')!)).toBe('Laboratory');
  });

  it('every name and description exists in French, English and Spanish', () => {
    for (const [key, entry] of Object.entries(FEATURE_KEY_CATALOG)) {
      for (const [lang, bundle] of [
        ['fr', fr],
        ['en', en],
        ['es', es],
      ] as const) {
        for (const label of [entry.title, entry.description]) {
          expect(typeof lookup(bundle, label))
            .withContext(`${lang} ${key} ${label}`)
            .toBe('string');
        }
      }
    }
  });
});
