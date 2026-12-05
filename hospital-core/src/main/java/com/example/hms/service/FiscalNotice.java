package com.example.hms.service;

import com.example.hms.enums.TaxAttachment;
import org.springframework.context.MessageSource;

import java.util.Locale;

/**
 * Scorecard M6: the line every invoice, receipt and bordereau e-Keneya renders carries, so that none presents itself
 * as the certified invoice (FEC) of a hospital attached to the DGE or a DME. Every renderer of such a document calls
 * {@link #text}; {@code FiscalNoticeCoverageTest} fails when one does not.
 */
public final class FiscalNotice {

    private FiscalNotice() {
    }

    /** The notice for {@code attachment} in {@code locale}, from the application's message bundles (a CSV export). */
    public static String text(Locale locale, TaxAttachment attachment) {
        String key = TaxAttachment.orUnknown(attachment).noticeKey();
        return key == null ? null : com.example.hms.utility.MessageUtil.resolve(locale, key);
    }

    /** The notice in {@code locale} for {@code attachment}; null when the attachment prints none (RSI, CME). */
    public static String text(MessageSource messages, Locale locale, TaxAttachment attachment) {
        String key = TaxAttachment.orUnknown(attachment).noticeKey();
        if (key == null) {
            return null;
        }
        return messages.getMessage(key, null, locale != null ? locale : Locale.FRENCH);
    }
}
