import { fromServerDateTime, localInputInstant } from '../date-utils';

/** Owner decision: a sample collected before its order was entered is accepted with a short reason. */
export const BEFORE_ORDER_REASON_MIN = 3;
export const BEFORE_ORDER_REASON_MAX = 500;

/**
 * Whether the collection time typed (`yyyy-MM-ddTHH:mm`, the reader's clock) precedes the order's server time.
 * To the minute, as the server compares (OrderTimeline.reasonBeforeOrder): a form time carries no seconds.
 */
export function collectedBeforeOrder(
  typed: string | null | undefined,
  orderDatetime: string | null | undefined,
): boolean {
  const collected = localInputInstant(typed);
  const ordered = fromServerDateTime(orderDatetime);
  if (!collected || !ordered) return false;
  const minute = 60_000;
  return collected.getTime() < Math.floor(ordered.getTime() / minute) * minute;
}

/** Whether `reason` is one the server takes. */
export function beforeOrderReasonGiven(reason: string): boolean {
  const length = reason.trim().length;
  return length >= BEFORE_ORDER_REASON_MIN && length <= BEFORE_ORDER_REASON_MAX;
}
