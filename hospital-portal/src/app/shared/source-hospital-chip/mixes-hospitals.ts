/**
 * Whether a list of chart rows was recorded at more than one hospital. In such a list every row
 * names its hospital, the reader's own included: a row with no label among labelled ones would
 * leave the reader to guess (owner report on QA r125).
 */
export function mixesHospitals(
  ...lists: (readonly { hospitalId?: string | null }[] | null | undefined)[]
): boolean {
  const seen = new Set<string>();
  for (const list of lists) {
    for (const row of list ?? []) {
      if (row.hospitalId) seen.add(row.hospitalId);
      if (seen.size > 1) return true;
    }
  }
  return false;
}
