/** Ledger movements store magnitudes, except adjustments which carry their own sign. */
export function signedStockQuantity(type: string, quantity: number): string {
  const incoming =
    type === 'ADJUSTMENT' ? quantity >= 0 : ['RECEIPT', 'RETURN', 'CONVERSION'].includes(type);
  return (incoming ? '+' : '-') + Math.abs(quantity);
}
