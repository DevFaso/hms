package com.example.hms.service;

import com.example.hms.enums.TaxAttachment;
import com.example.hms.utility.MessageUtil;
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
        return switch (TaxAttachment.orUnknown(attachment).notice()) {
            case FULL -> MessageUtil.resolve(locale, "pdf.fiscalNotice.notCertified");
            case SOFT -> MessageUtil.resolve(locale, "pdf.fiscalNotice.managementDocument");
            case NONE -> null;
        };
    }

    /** The notice in {@code locale} for {@code attachment}; null when the attachment prints none (RSI, CME). */
    public static String text(MessageSource messages, Locale locale, TaxAttachment attachment) {
        Locale reader = locale != null ? locale : Locale.FRENCH;
        return switch (TaxAttachment.orUnknown(attachment).notice()) {
            case FULL -> messages.getMessage("pdf.fiscalNotice.notCertified", null, reader);
            case SOFT -> messages.getMessage("pdf.fiscalNotice.managementDocument", null, reader);
            case NONE -> null;
        };
    }
}
