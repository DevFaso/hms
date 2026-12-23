import { unbrokenIdSegments } from './unbroken-ids.pipe';

describe('unbrokenIdSegments (QA R116 RT2-L2)', () => {
  it('cuts the identifiers out of a notice, leaving the text as written', () => {
    const text =
      'Analyse réflexe ajoutée automatiquement : NFS (LAB-000038), après le résultat validé de la demande LAB-000037.';
    const segments = unbrokenIdSegments(text);
    expect(segments.filter((s) => s.id).map((s) => s.text)).toEqual(['LAB-000038', 'LAB-000037']);
    expect(segments.map((s) => s.text).join('')).toBe(text);
  });

  it('keeps invoice and report numbers whole, and leaves hyphenated words alone', () => {
    const segments = unbrokenIdSegments(
      'Facture TKG-2026-000006 et compte rendu CR-20261223-2HJ4K ; bilan NFS-CRP.',
    );
    expect(segments.filter((s) => s.id).map((s) => s.text)).toEqual([
      'TKG-2026-000006',
      'CR-20261223-2HJ4K',
    ]);
  });

  it('gives nothing for no text and one plain segment for text without an identifier', () => {
    expect(unbrokenIdSegments(null)).toEqual([]);
    expect(unbrokenIdSegments('Rien à signaler')).toEqual([{ text: 'Rien à signaler', id: false }]);
  });
});
