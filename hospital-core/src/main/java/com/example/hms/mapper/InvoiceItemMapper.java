package com.example.hms.mapper;

import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Treatment;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.InvoiceItemRequestDTO;
import com.example.hms.payload.dto.InvoiceItemResponseDTO;
import org.springframework.stereotype.Component;

@Component
public class InvoiceItemMapper {

    /**
     * QA r125 (RT-B-03): the credit notes in force on a line, so its patient part is what the line still bills less
     * the payer's part. Setter injected; a mapper built by hand in a unit test reads none.
     */
    private com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdjustmentRepository(com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository) {
        this.adjustmentRepository = adjustmentRepository;
    }

    /** The line's live credit notes; null on a draft (a credit note lowers an issued invoice) or when none. */
    private java.math.BigDecimal creditedOf(InvoiceItem item) {
        if (adjustmentRepository == null || item.getId() == null || item.getBillingInvoice() == null
                || item.getBillingInvoice().getStatus() == com.example.hms.enums.InvoiceStatus.DRAFT) {
            return null;
        }
        java.math.BigDecimal credited = adjustmentRepository.sumCreditNotesByInvoiceItemId(item.getId());
        return credited != null && credited.signum() > 0 ? credited : null;
    }

    public InvoiceItem toInvoiceItem(InvoiceItemRequestDTO dto, BillingInvoice invoice) {
        return toInvoiceItem(dto, invoice, null, null);
    }

    public InvoiceItem toInvoiceItem(InvoiceItemRequestDTO dto,
                                     BillingInvoice invoice,
                                     UserRoleHospitalAssignment assignment,
                                     Treatment relatedService) {
        if (dto == null) return null;
        InvoiceItem item = new InvoiceItem();
        item.setBillingInvoice(invoice);
        item.setItemDescription(dto.getItemDescription());
        item.setQuantity(dto.getQuantity());
        item.setUnitPrice(dto.getUnitPrice());
        item.setItemCategory(dto.getItemCategory());
        item.setAssignment(assignment);
        item.setRelatedService(relatedService);
        // Billing-money plan PR 3: a line typed at the till is priced by hand.
        item.setPriceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        return item;
    }

    public void updateEntityFromDto(InvoiceItem entity,
                                    InvoiceItemRequestDTO dto,
                                    BillingInvoice invoice,
                                    UserRoleHospitalAssignment assignment,
                                    Treatment relatedService) {
        if (entity == null || dto == null) return;
        entity.setBillingInvoice(invoice);
        entity.setItemDescription(dto.getItemDescription());
        entity.setQuantity(dto.getQuantity());
        entity.setUnitPrice(dto.getUnitPrice());
        entity.setItemCategory(dto.getItemCategory());
        entity.setAssignment(assignment);
        entity.setRelatedService(relatedService);
    }

    public InvoiceItemResponseDTO toInvoiceItemResponseDTO(InvoiceItem item) {
        if (item == null) return null;

        InvoiceItemResponseDTO dto = new InvoiceItemResponseDTO();
        dto.setId(item.getId());

        if (item.getBillingInvoice() != null) {
            dto.setBillingInvoiceId(item.getBillingInvoice().getId());
            dto.setInvoiceNumber(item.getBillingInvoice().getInvoiceNumber());
        }

        // QA D1901: a line the server worded, in the reader's language; a typed one as typed.
        dto.setItemDescription(com.example.hms.service.billing.BillingTextRenderer.render(item.getTextCode(), item.getTextArgs(),
            item.getItemDescription()));
        dto.setQuantity(item.getQuantity());
        dto.setUnitPrice(item.getUnitPrice());
        dto.setTotalPrice(item.getTotalPrice());
        dto.setItemCategory(String.valueOf(item.getItemCategory()));
        dto.setCoverageCategory(item.getCoverageCategory() != null ? item.getCoverageCategory().name() : null);

        if (item.getAssignment() != null) {
            dto.setAssignmentId(item.getAssignment().getId());
            dto.setStaffDisplay(buildAssigneeDisplay(item.getAssignment()));
        }

        if (item.getRelatedService() != null) {
            dto.setRelatedServiceId(item.getRelatedService().getId());
            dto.setRelatedServiceName(item.getRelatedService().getName());
        }

        com.example.hms.enums.InvoiceLinePriceSource source = item.getPriceSource();
        dto.setPriceSource(source != null ? source.name() : null);
        dto.setTariffUnitPrice(tariffUnitPriceOf(item));
        dto.setOverrideReason(item.getOverrideReason());
        dto.setQuantityReason(item.getQuantityReason());
        dto.setAddedByHand(item.isAddedByHand());
        dto.setState(com.example.hms.service.billing.InvoiceState.of(item));
        dto.setBilledTo(com.example.hms.service.billing.InvoiceState.billedTo(item.getBillingInvoice()));
        // QA D2434: each line's split, as stored when the coverage was applied at issue.
        // QA r125 (RT-B-03): the patient's part is counted on what the line still bills after its credit notes.
        dto.setCreditedAmount(creditedOf(item));
        withShares(dto, item.getPayerShareAmount(), false);
        // Insurer claims plan PR 1 (QA D3984): the insurer's pre-authorisation number and the order the line bills.
        dto.setPreAuthorisationNumber(item.getPreAuthorisationNumber());
        dto.setPreAuthorisationRecordedAt(item.getPreAuthorisationRecordedAt());
        dto.setSourceOrderType(item.getSourceOrderType());
        dto.setSourceOrderCancelledAt(item.getSourceOrderCancelledAt());

        dto.setCreatedAt(item.getCreatedAt());
        dto.setUpdatedAt(item.getUpdatedAt());
        return dto;
    }

    /**
     * Review #1197 M1 (D1105 class): the patient's copy of a line - the price charged, never the cashier's override
     * reason, the price-list price or where the price came from.
     */
    public static InvoiceItemResponseDTO forPatient(InvoiceItemResponseDTO line) {
        if (line != null) {
            line.setOverrideReason(null);
            line.setQuantityReason(null);
            line.setTariffUnitPrice(null);
            line.setPriceSource(null);
            line.setAddedByHand(null);
            line.setState(null);
            line.setBilledTo(null);
            // Who performed the service is named (staffDisplay); the role assignment behind it is the hospital's key.
            line.setAssignmentId(null);
        }
        return line;
    }

    /**
     * QA D2434 / D2437: the line's payer part and the patient's part (the line total less its credit notes in force
     * and less the payer's part, never below zero). {@code estimated}: a draft's preview, fixed only at issue.
     */
    public static void withShares(InvoiceItemResponseDTO dto, java.math.BigDecimal payerShare, boolean estimated) {
        java.math.BigDecimal payer = payerShare != null ? payerShare.max(java.math.BigDecimal.ZERO)
            : java.math.BigDecimal.ZERO;
        java.math.BigDecimal total = dto.getTotalPrice() != null ? dto.getTotalPrice() : java.math.BigDecimal.ZERO;
        dto.setPayerShareAmount(payer);
        java.math.BigDecimal credited = dto.getCreditedAmount() != null
            ? dto.getCreditedAmount().max(java.math.BigDecimal.ZERO) : java.math.BigDecimal.ZERO;
        dto.setPatientShareAmount(total.subtract(credited).subtract(payer).max(java.math.BigDecimal.ZERO));
        dto.setPayerShareEstimated(estimated);
    }

    /** The price list's price for the line: the stored tariff when overridden, the line's own price when TARIFF. */
    public static java.math.BigDecimal tariffUnitPriceOf(InvoiceItem item) {
        if (item.getTariffUnitPrice() != null) {
            return item.getTariffUnitPrice();
        }
        return item.getPriceSource() == com.example.hms.enums.InvoiceLinePriceSource.TARIFF ? item.getUnitPrice() : null;
    }

    private String buildAssigneeDisplay(UserRoleHospitalAssignment a) {
        if (a == null) return null;
        try {
            var u = a.getUser();
            if (u != null) {
                String first = u.getFirstName() == null ? "" : u.getFirstName().trim();
                String last  = u.getLastName()  == null ? "" : u.getLastName().trim();
                String full  = (first + " " + last).trim();
                if (!full.isEmpty()) return full;
                if (u.getUsername() != null) return u.getUsername();
            }
        } catch (RuntimeException ignored) {
            // Best-effort display name construction; ignore lookup issues.
        }
        return com.example.hms.utility.MessageUtil.resolve("common.display.staff");
    }
}
