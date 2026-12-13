/**
 * The tab a tabbed card opens on: the first one that has something to show, so the reader does not
 * land on an empty category while the next tab holds the rows. With every tab empty it is the first
 * tab. Call it only until the reader picks a tab: their choice then stands.
 */
export function firstNonEmptyTab<K extends string>(
  keys: readonly K[],
  countOf: (key: K) => number,
): K {
  return keys.find((key) => countOf(key) > 0) ?? keys[0];
}
