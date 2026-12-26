import { reflexOrigin } from './reflex-origin';

describe('reflexOrigin (QA R116 RT2-L1)', () => {
  it('says « validated » only for an order added on a validated result', () => {
    expect(
      reflexOrigin({ reflexParentOrderCode: 'LAB-000037', reflexAfterValidatedResult: true }),
    ).toEqual({ key: 'LAB.REFLEX_ORDER.AFTER_ORDER', params: { code: 'LAB-000037' } });
    expect(reflexOrigin({ reflexParentOrderCode: null, reflexAfterValidatedResult: true })).toEqual(
      {
        key: 'LAB.REFLEX_ORDER.AFTER_OTHER_ORDER',
        params: {},
      },
    );
  });

  it('names the parent neutrally for an order from before the fix', () => {
    expect(
      reflexOrigin({ reflexParentOrderCode: 'LAB-000020', reflexAfterValidatedResult: false }),
    ).toEqual({ key: 'LAB.REFLEX_ORDER.FOLLOWS_ORDER', params: { code: 'LAB-000020' } });
    expect(reflexOrigin({ reflexParentOrderCode: 'LAB-000020' })).toEqual({
      key: 'LAB.REFLEX_ORDER.FOLLOWS_ORDER',
      params: { code: 'LAB-000020' },
    });
    expect(reflexOrigin({ reflexParentOrderCode: '' })).toEqual({
      key: 'LAB.REFLEX_ORDER.FOLLOWS_OTHER_ORDER',
      params: {},
    });
  });
});
