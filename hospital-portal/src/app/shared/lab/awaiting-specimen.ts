/**
 * QA D1204 / D1176 (round 22): the server refuses a hand-entered result on an
 * order whose specimen was never taken or was rejected
 * (LabResultServiceImpl.requireSpecimenTaken: status ORDERED or PENDING,
 * "Aucun prélèvement n'a encore été enregistré…"). The picker offered them
 * and the refusal came only after "Créer". The server exempts point-of-care
 * tests (the bedside test is its own specimen), and QA D6501 sends that flag
 * with the order (`labTestPointOfCare`), so a point-of-care order is offered
 * in these statuses too.
 * `scripts/lib/lab-result-picker.test.mjs` holds this list to the server's.
 */
export const ORDER_STATUSES_AWAITING_SPECIMEN: ReadonlySet<string> = new Set([
  'ORDERED',
  'PENDING',
]);
