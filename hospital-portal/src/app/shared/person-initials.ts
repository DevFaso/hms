const nameGraphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' });

/** Initials from name words; numeric demo/account suffixes are not a name word. */
export function personInitials(name: string | null | undefined): string {
  const words = (name ?? '')
    .trim()
    .split(/\s+/u)
    .filter((word) => /\p{L}/u.test(word));
  if (!words.length) return '?';
  const initial = (word: string) => [...nameGraphemes.segment(word)][0]?.segment ?? '';
  return (
    initial(words[0]) + (words.length > 1 ? initial(words[words.length - 1]) : '')
  ).toUpperCase();
}
