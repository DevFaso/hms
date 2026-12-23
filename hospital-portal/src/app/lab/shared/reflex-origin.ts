import { LabOrderResponse } from '../../services/lab.service';

/** The translation key and parameters that say which order a reflex order follows. */
export interface ReflexOrigin {
  key: string;
  params: { code?: string };
}

/**
 * QA R116 RT2-L1: where a reflex order came from, as the lab list, the lab drawer and the patient chart say
 * it. An order added since R116-P2-02 followed its parent's VALIDATED result and says so; one added before
 * (backfilled by V725) fired on a result only typed, so it names its parent without « validé ». The parent is
 * named by its number (LAB-000037), never by its id.
 */
export function reflexOrigin(
  order: Pick<LabOrderResponse, 'reflexParentOrderCode' | 'reflexAfterValidatedResult'>,
): ReflexOrigin {
  const code = order.reflexParentOrderCode || undefined;
  if (order.reflexAfterValidatedResult) {
    return code
      ? { key: 'LAB.REFLEX_ORDER.AFTER_ORDER', params: { code } }
      : { key: 'LAB.REFLEX_ORDER.AFTER_OTHER_ORDER', params: {} };
  }
  return code
    ? { key: 'LAB.REFLEX_ORDER.FOLLOWS_ORDER', params: { code } }
    : { key: 'LAB.REFLEX_ORDER.FOLLOWS_OTHER_ORDER', params: {} };
}
