package com.example.hms.enums;

/**
 * Scorecard M6: the tax office a hospital is attached to. Private clinics attached to the DGE or a DME must issue
 * certified invoices (FEC) from their own approved billing unit; e-Keneya is not homologated, so what it prints for
 * them is a management document and says so. {@link #UNKNOWN} (the default) prints the softer notice; the RSI and
 * the CME print none.
 */
public enum TaxAttachment {
    DGE, DME, RSI, CME, UNKNOWN;

    /** How much a document printed for this attachment says about not being the certified invoice. */
    public enum Notice { FULL, SOFT, NONE }

    public Notice notice() {
        return switch (this) {
            case DGE, DME -> Notice.FULL;
            case UNKNOWN -> Notice.SOFT;
            case RSI, CME -> Notice.NONE;
        };
    }

    /** A missing attachment is an unknown one: never silently « no notice ». */
    public static TaxAttachment orUnknown(TaxAttachment attachment) {
        return attachment != null ? attachment : UNKNOWN;
    }
}
