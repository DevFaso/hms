import {
  LAB_ORDER_STATUSES,
  countLabOrdersIn,
  isLabOrderOpen,
  isOpenLabOrderState,
  labOrderState,
} from './lab-order-state';
import { labOpsStatusCounts } from '../../dashboard/dashboard';
import { LabOpsSummary } from '../../services/dashboard.service';

describe('lab order state counts (QA D6105)', () => {
  it('the dashboard counts « En cours » and « En attente de validation » by the lab page rule', () => {
    const summary = {
      statusOrdered: 10,
      statusPending: 5,
      statusCollected: 4,
      statusReceived: 2,
      statusInProgress: 0,
      statusResulted: 2,
      statusVerified: 1,
    } as LabOpsSummary;
    const counts = labOpsStatusCounts(summary);

    // The lab page counts an order « En cours » with isLabOrderOpen; the dashboard must agree on every status.
    const lab = Object.entries(counts).reduce(
      (sum, [status, n]) => (isLabOrderOpen(status) ? sum + n : sum),
      0,
    );
    expect(countLabOrdersIn(counts, isOpenLabOrderState)).toBe(lab);
    expect(countLabOrdersIn(counts, isOpenLabOrderState)).toBe(24);
    expect(countLabOrdersIn(counts, (s) => s === 'AWAITING_VALIDATION')).toBe(3);
  });

  it('every status the summary counts is one the lab page knows', () => {
    const counts = labOpsStatusCounts({} as LabOpsSummary);
    for (const status of Object.keys(counts)) {
      expect(LAB_ORDER_STATUSES).withContext(status).toContain(status);
      expect(labOrderState(status)).withContext(status).not.toBeNull();
    }
  });
});
