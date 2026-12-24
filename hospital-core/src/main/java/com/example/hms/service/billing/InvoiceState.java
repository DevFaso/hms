package com.example.hms.service.billing;

import com.example.hms.exception.ConflictException;
import com.example.hms.model.BaseEntity;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.utility.MessageUtil;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Dev re-test RT-H (Medium): what a cashier had on screen, as one short value. An invoice opened in two tabs was saved
 * by each with what it still showed: a price change put back the quantity the other had just changed, and an issue
 * went out at a total its cashier never saw. The reads answer the state of a line and of the whole invoice; every write
 * sends back the one it was made from, and it is compared once the invoice is locked. Any difference is a 409 that asks
 * to reload, and nothing is written.
 *
 * <p>Computed from the values themselves, not from a version or a date: a line added by a checkout, an order or a
 * cancellation counts like one typed in another tab, whatever wrote it. {@code InvoiceSeenStateGuardTest} lists the
 * writes.
 */
public final class InvoiceState {

    static final String CHANGED_KEY = "billing.invoice.changedMeanwhile";
    static final String OLD_PAGE_KEY = "billing.invoice.oldPage";

    private InvoiceState() {
    }

    /** One line, as the cashier edits or removes it. */
    public static String of(InvoiceItem line) {
        return digest(line.getId(), line.getItemDescription(), line.getTextCode(), line.getTextArgs(), line.getQuantity(),
            unscaled(line.getUnitPrice()), line.getItemCategory(), line.getCoverageCategory(), line.getPriceListItemId(),
            unscaled(line.getTariffUnitPrice()), line.getOverrideReason());
    }

    /**
     * The invoice, its lines, and on a draft what the insurer would pay if it were issued now.
     *
     * @param coverage computes that estimate; null where there is none
     */
    public static String of(BillingInvoice invoice, InvoiceCoverageService coverage) {
        Collection<InvoiceItem> lines = invoice.getInvoiceItems() == null ? List.of() : invoice.getInvoiceItems();
        BigDecimal insurerPart = coverage == null ? null
            : coverage.previewForDraft(invoice).map(CoverageCalculator.Result::total).orElse(null);
        return digest(invoice.getId(), invoice.getStatus(), idOf(invoice.getPatient()), idOf(invoice.getEncounter()),
            invoice.getInvoiceDate(), invoice.getDueDate(), unscaled(invoice.getTotalAmount()),
            unscaled(invoice.getAmountPaid()), unscaled(invoice.getAmountRefunded()),
            unscaled(invoice.getPayerShareTotal()), invoice.getNotes(), unscaled(insurerPart),
            lines.stream().map(InvoiceState::of).sorted().toList());
    }

    /** At the endpoint: only a page loaded before this rule sends none; reading the invoice again would not help it. */
    public static void requireSent(String seen) {
        if (seen == null || seen.isBlank()) {
            throw new ConflictException(MessageUtil.resolve(OLD_PAGE_KEY));
        }
    }

    /** Under the invoice's lock, before anything is changed. */
    public static void requireSeen(String seen, InvoiceItem line) {
        if (seen != null && !seen.equals(of(line))) {
            throw changed();
        }
    }

    /** Under the invoice's lock, before anything is changed. */
    public static void requireSeen(String seen, BillingInvoice invoice, InvoiceCoverageService coverage) {
        if (seen != null && !seen.equals(of(invoice, coverage))) {
            throw changed();
        }
    }

    private static ConflictException changed() {
        return new ConflictException(MessageUtil.resolve(CHANGED_KEY));
    }

    private static UUID idOf(BaseEntity entity) {
        return entity == null ? null : entity.getId();
    }

    /** 5000 and 5000.00 are the same amount. */
    private static BigDecimal unscaled(BigDecimal amount) {
        return amount == null ? null : amount.stripTrailingZeros();
    }

    private static String digest(Object... values) {
        StringBuilder text = new StringBuilder();
        for (Object value : values) {
            String part = value == null ? "" : value.toString();
            // Its length first: two neighbouring texts never read as one.
            text.append(value == null ? "-" : part.length()).append(':').append(part).append('|');
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash).substring(0, 22);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
