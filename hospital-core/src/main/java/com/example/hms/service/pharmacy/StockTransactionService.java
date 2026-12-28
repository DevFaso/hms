package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.payload.dto.pharmacy.StockTransactionRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockTransactionResponseDTO;
import com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public interface StockTransactionService {

    StockTransactionResponseDTO recordTransaction(StockTransactionRequestDTO dto);

    StockTransactionResponseDTO getTransaction(UUID id);

    /** QA D157: who in the active hospital may witness a controlled-substance movement. */
    List<StockWitnessCandidateDTO> listWitnessCandidates();

    /**
     * QA R117-D-13: the adjustment a confirmed stock count applies. The count has its own second person (whoever
     * confirms is not whoever counted, while anybody else can), so the adjustment asks for no other. Every other
     * rule of {@link #recordTransaction} holds, the witness of a controlled drug included. Called by
     * {@code StockCountService.confirm} alone; no endpoint reaches it.
     */
    StockTransactionResponseDTO recordConfirmedCountAdjustment(StockTransactionRequestDTO dto);

    /**
     * QA R117-D-13: the colleagues of the active hospital who may be the second person of the caller's manual
     * stock adjustment. Empty where nobody else holds a stock role there: the adjustment is then recorded alone.
     */
    List<StockWitnessCandidateDTO> listAdjustmentSecondPersons();

    /**
     * QA R117-D-13: the second person of the caller's next manual stock adjustments at the active hospital
     * confirms with their own password or authenticator code. Until they have, an adjustment naming them is
     * refused.
     */
    com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmAdjustmentSecondPerson(
            com.example.hms.payload.dto.pharmacy.SecondPersonConfirmationRequestDTO dto);

    /**
     * QA D932: the fills a return of this item (and lot) can be booked
     * against, newest first, each with what can still come back.
     */
    List<com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO> listReturnableDispenses(
            UUID inventoryItemId, UUID stockLotId);

    List<com.example.hms.payload.dto.pharmacy.ReturnableTransferDTO> listReturnableTransfers(
            UUID inventoryItemId, UUID stockLotId);

    Page<StockTransactionResponseDTO> listByInventoryItem(UUID inventoryItemId, Pageable pageable);

    Page<StockTransactionResponseDTO> listByPharmacy(UUID pharmacyId, Pageable pageable);

    Page<StockTransactionResponseDTO> listByPharmacyAndDateRange(
            UUID pharmacyId, LocalDateTime from, LocalDateTime to, Pageable pageable);

    Page<StockTransactionResponseDTO> listByPharmacyAndType(
            UUID pharmacyId, StockTransactionType type, Pageable pageable);

    /**
     * QA D2679: the witness of the caller's next controlled-drug movements at the active hospital confirms with
     * their own password or authenticator code. Until they have, a movement naming them is refused.
     */
    com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmWitness(
            com.example.hms.payload.dto.pharmacy.WitnessConfirmationRequestDTO dto);
}
