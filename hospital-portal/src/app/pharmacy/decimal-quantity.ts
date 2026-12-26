/**
 * Review of #1798: quantities are decimals on the server (numeric columns, BigDecimal arithmetic) and binary
 * floating point here: 2.1 / 0.3 is 7.000000000000001 and its ceiling 8, where the server counts 7. What the
 * panel says will leave the stock, and the charge it estimates, are computed on the quotient or the product
 * rounded to more decimals than a quantity or a price carries, so they are the server's figures.
 */
const SCALE = 1_000_000;

/** A computed quantity without its floating-point residue. */
export function exactDecimal(value: number): number {
  return Math.round(value * SCALE) / SCALE;
}

/** The whole containers that give `measured` of the order: 150 mL from bottles of 100 mL is 2; 2.1 from 0.3 is 7. */
export function wholeContainers(measured: number, perContainer: number): number {
  return Math.ceil(exactDecimal(measured / perContainer));
}

/** `quantity` units at `unitPrice`, in whole francs, half up, as the server rounds it. */
export function wholeFrancs(unitPrice: number, quantity: number): number {
  return Math.round(exactDecimal(unitPrice * quantity));
}
