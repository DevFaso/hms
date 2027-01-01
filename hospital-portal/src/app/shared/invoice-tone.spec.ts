import { invoiceTone, shownInvoiceStatus } from './invoice-tone';

describe('invoiceTone (QA D1071)', () => {
  it('never shows a cancelled invoice as paid', () => {
    expect(invoiceTone({ status: 'CANCELLED' }, false)).toEqual({
      icon: 'block',
      tone: 'cancelled',
    });
  });

  it('shows the check only for a paid invoice', () => {
    expect(invoiceTone({ status: 'PAID' }, false).icon).toBe('check_circle');
    expect(invoiceTone({ status: 'SENT' }, false).icon).not.toBe('check_circle');
    expect(invoiceTone({ status: 'PARTIALLY_PAID' }, false).icon).not.toBe('check_circle');
  });

  // QA r129 B-07: credited whole, never paid: stored PAID, shown « Entièrement créditée », no check.
  it('never shows a fully credited invoice nobody paid as paid', () => {
    expect(shownInvoiceStatus({ status: 'PAID', fullyCredited: true })).toBe('FULLY_CREDITED');
    expect(invoiceTone({ status: 'PAID', fullyCredited: true }, false)).toEqual({
      icon: 'receipt_long',
      tone: 'neutral',
    });
  });

  it('keeps every other status as stored', () => {
    expect(shownInvoiceStatus({ status: 'PAID', fullyCredited: false })).toBe('PAID');
    expect(shownInvoiceStatus({ status: 'PAID' })).toBe('PAID');
    // The flag is the server's, for a PAID invoice only: it never relabels another status.
    expect(shownInvoiceStatus({ status: 'CANCELLED', fullyCredited: true })).toBe('CANCELLED');
    expect(shownInvoiceStatus({ status: 'SENT', fullyCredited: true })).toBe('SENT');
    expect(shownInvoiceStatus({ status: null })).toBe('');
    expect(shownInvoiceStatus(null)).toBe('');
  });

  it('shows what is due as pending', () => {
    expect(invoiceTone({ status: 'SENT' }, true)).toEqual({ icon: 'pending', tone: 'due' });
  });

  it('says a folded copay was carried over', () => {
    expect(invoiceTone({ status: 'CANCELLED', creditedTo: 'CHW-2026-000020' }, false).tone).toBe(
      'credited',
    );
  });
});
