import en from '../../../assets/i18n/en.json';
import fr from '../../../assets/i18n/fr.json';
import es from '../../../assets/i18n/es.json';
import { withPharmacyGuidance } from './pharmacy-guidance';

describe('Pharmacy pricing and approval guidance', () => {
  for (const [lang, data, accountant, badge] of [
    ['en', en, 'accountant', 'No sale price'],
    ['fr', fr, 'comptable', 'Sans prix de vente'],
    ['es', es, 'contable', 'Sin precio de venta'],
  ] as const) {
    it('names the price setters and deferral approvers in ' + lang, () => {
      const labels = withPharmacyGuidance(data, lang) as typeof data;
      const money = labels.PHARMACY_MONEY;
      for (const text of [
        labels.PHARMACY_CHECKOUT.NO_PRICE,
        labels.PHARMACY_SALE.NO_PRICE,
        money.HANDOVER.STATUS.NOT_PRICED,
        money.DEFERRAL.REQUEST_HINT,
        money.DEFERRAL.UNPRICED_INTRO,
        money.DEFERRAL.UNPRICED_OPEN_STAY,
      ]) {
        expect(text).toContain(accountant);
      }
      expect(labels.R81_DISPENSING.FREE.UNPRICED).toBe(badge);
    });
  }
});
