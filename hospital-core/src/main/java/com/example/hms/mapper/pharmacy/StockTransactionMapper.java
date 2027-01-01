package com.example.hms.mapper.pharmacy;

import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.StockTransactionRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockTransactionResponseDTO;
import org.springframework.stereotype.Component;

@Component
public class StockTransactionMapper {

    public StockTransactionResponseDTO toResponseDTO(StockTransaction entity) {
        if (entity == null) {
            return null;
        }

        InventoryItem moved = entity.getInventoryItem();
        com.example.hms.model.medication.MedicationCatalogItem medicine =
            moved == null ? null : moved.getMedicationCatalogItem();
        // QA R97-35: a pack conversion reads as one, whichever type its row was written with.
        java.util.Optional<com.example.hms.service.pharmacy.PackConversionMovement.Terms> conversion =
            com.example.hms.service.pharmacy.PackConversionMovement.termsOf(entity);
        if (conversion.isPresent()) {
            return conversionResponse(entity, conversion.get(), medicine);
        }
        return base(entity, medicine)
            .transactionType(entity.getTransactionType() != null ? entity.getTransactionType().name() : null)
            .reason(entity.getReason())
            .unit(entity.getUnitSnapshot())
            .build();
    }

    private StockTransactionResponseDTO conversionResponse(StockTransaction entity,
            com.example.hms.service.pharmacy.PackConversionMovement.Terms terms,
            com.example.hms.model.medication.MedicationCatalogItem medicine) {
        return base(entity, medicine)
            .transactionType(com.example.hms.enums.StockTransactionType.CONVERSION.name())
            .reason(com.example.hms.service.pharmacy.PackConversionMovement.statedReason(entity))
            // What the conversion added is counted in the unit it converted to, whatever the row was stamped with.
            .unit(terms.unit())
            .conversionPackUnit(terms.packUnit())
            .conversionPerPack(terms.perPack())
            .conversionUnit(terms.unit())
            .conversionPacks(com.example.hms.service.pharmacy.PackConversionMovement.packsOf(entity, terms))
            .build();
    }

    private StockTransactionResponseDTO.StockTransactionResponseDTOBuilder base(StockTransaction entity,
            com.example.hms.model.medication.MedicationCatalogItem medicine) {
        return StockTransactionResponseDTO.builder()
            // QA D4184: what moved, and in which unit.
            .medicationName(com.example.hms.service.pharmacy.StockProductLabel.nameOf(medicine))
            .strength(com.example.hms.service.pharmacy.StockProductLabel.strengthOf(medicine))
            .form(com.example.hms.service.pharmacy.StockProductLabel.formOf(medicine))
            .id(entity.getId())
            .inventoryItemId(entity.getInventoryItem() != null ? entity.getInventoryItem().getId() : null)
            .stockLotId(entity.getStockLot() != null ? entity.getStockLot().getId() : null)
            .quantity(entity.getQuantity())
            .referenceId(entity.getReferenceId())
            .performedBy(entity.getPerformedByUser() != null ? entity.getPerformedByUser().getId() : null)
            .performedByName(displayName(entity.getPerformedByUser()))
            .witnessedBy(entity.getWitnessedByUser() != null ? entity.getWitnessedByUser().getId() : null)
            .witnessedByName(displayName(entity.getWitnessedByUser()))
            .controlled(medicine != null && medicine.isControlled())
            .stockLotNumber(entity.getStockLot() != null ? entity.getStockLot().getLotNumber() : null)
            .createdAt(entity.getCreatedAt())
            // FU-2: first-class RECEIPT fields
            .lotNumber(entity.getLotNumber())
            .supplier(entity.getSupplier())
            .poReference(entity.getPoReference())
            .expiryDate(entity.getExpiryDate())
            .unitCost(entity.getUnitCost())
            .receiptDate(entity.getReceiptDate());
    }

    /** "First Last", else the username; null when there is no user. */
    static String displayName(User user) {
        if (user == null) {
            return null;
        }
        String first = user.getFirstName() == null ? "" : user.getFirstName().trim();
        String last = user.getLastName() == null ? "" : user.getLastName().trim();
        String full = (first + " " + last).trim();
        return full.isEmpty() ? user.getUsername() : full;
    }

    public StockTransaction toEntity(StockTransactionRequestDTO dto,
                                     InventoryItem inventoryItem,
                                     StockLot stockLot,
                                     User performedByUser) {
        if (dto == null) {
            return null;
        }

        return StockTransaction.builder()
            .inventoryItem(inventoryItem)
            .stockLot(stockLot)
            .transactionType(dto.getTransactionType())
            .quantity(dto.getQuantity())
            .reason(dto.getReason())
            .referenceId(dto.getReferenceId())
            .performedByUser(performedByUser)
            // FU-2: first-class RECEIPT fields
            .lotNumber(dto.getLotNumber())
            .supplier(dto.getSupplier())
            .poReference(dto.getPoReference())
            .expiryDate(dto.getExpiryDate())
            .unitCost(dto.getUnitCost())
            .build();
    }
}
