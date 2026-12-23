package com.example.hms.service.billing;

import com.example.hms.enums.BloodProductType;
import com.example.hms.enums.BloodUnitStatus;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.Encounter;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA R116-P2-01, the reverse path and the link: an order already cancelled when the visit is checked out is never
 * put on its invoice, and every line of a cancellable order names that order, so a later cancellation finds it.
 */
class CancelledOrderChargeSourceTest {

    private final Encounter encounter = new Encounter();
    private final VisitChargeSource.Visit visit;

    CancelledOrderChargeSourceTest() {
        encounter.setId(UUID.randomUUID());
        visit = new VisitChargeSource.Visit(encounter, LocalDateTime.now(), new VisitPriceList(List.of()), null);
    }

    @Test
    void whatTheCheckoutLeavesOutIsWhatACancellationWithdraws() {
        assertThat(LabOrderChargeSource.NOT_BILLED).containsAll(CancelledOrderBilling.LAB_WITHDRAWN);
        assertThat(ImagingOrderChargeSource.NOT_BILLED).containsAll(CancelledOrderBilling.IMAGING_WITHDRAWN);
        assertThat(ProcedureOrderChargeSource.NOT_BILLED).containsAll(CancelledOrderBilling.PROCEDURE_WITHDRAWN);
        assertThat(TransfusionChargeSource.BILLED).doesNotContainAnyElementsOf(CancelledOrderBilling.TRANSFUSION_WITHDRAWN);
    }

    @Test
    void aLabLineNamesItsOrderAndACancelledLabOrderIsNeverAsked() {
        LabOrderRepository repo = mock(LabOrderRepository.class);
        LabOrder order = new LabOrder();
        order.setId(UUID.randomUUID());
        LabTestDefinition test = new LabTestDefinition();
        test.setName("Glycémie à jeun");
        order.setLabTestDefinition(test);
        when(repo.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()),
                argThat(excluded -> excluded.containsAll(CancelledOrderBilling.LAB_WITHDRAWN))))
            .thenReturn(List.of(order.getId()));
        when(repo.findAllById(List.of(order.getId()))).thenReturn(List.of(order));

        List<VisitChargeSource.VisitCharge> charges = new LabOrderChargeSource(repo, null).charges(visit);

        assertThat(charges).singleElement().extracting(VisitChargeSource.VisitCharge::sourceOrderId)
            .isEqualTo(order.getId());
        InvoiceItem line = EncounterCheckoutChargeListener.line(charges.get(0), BillableOrderType.LAB_ORDER,
            new UserRoleHospitalAssignment());
        assertThat(line.getSourceOrderType()).isEqualTo("LAB_ORDER");
        assertThat(line.getSourceOrderId()).isEqualTo(order.getId());
    }

    @Test
    void aTransfusionLineNamesItsRequestAndACancelledRequestIsNeverAsked() {
        TransfusionRequestRepository repo = mock(TransfusionRequestRepository.class);
        BloodUnitRepository units = mock(BloodUnitRepository.class);
        TransfusionRequest request = new TransfusionRequest();
        request.setId(UUID.randomUUID());
        request.setProductType(BloodProductType.PACKED_RED_CELLS);
        when(repo.findByEncounter_IdAndStatusIn(eq(encounter.getId()),
                argThat((Collection<TransfusionRequestStatus> statuses)
                    -> !statuses.contains(TransfusionRequestStatus.CANCELLED))))
            .thenReturn(List.of(request));
        BloodUnit unit = new BloodUnit();
        unit.setStatus(BloodUnitStatus.ISSUED);
        when(units.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of(unit));

        List<VisitChargeSource.VisitCharge> charges = new TransfusionChargeSource(repo, units,
            mock(com.example.hms.repository.TransfusionAdministrationRepository.class)).charges(visit);

        assertThat(charges).singleElement().extracting(VisitChargeSource.VisitCharge::sourceOrderId)
            .isEqualTo(request.getId());
    }

    @Test
    void aProcedureLineNamesItsOrderAndACancelledOrderIsNeverAsked() {
        ProcedureOrderRepository repo = mock(ProcedureOrderRepository.class);
        ProcedureOrder order = new ProcedureOrder();
        order.setId(UUID.randomUUID());
        order.setProcedureName("Suture simple");
        when(repo.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()),
                argThat(excluded -> excluded.containsAll(CancelledOrderBilling.PROCEDURE_WITHDRAWN))))
            .thenReturn(List.of(order.getId()));
        when(repo.findAllById(List.of(order.getId()))).thenReturn(List.of(order));

        assertThat(new ProcedureOrderChargeSource(repo).charges(visit)).singleElement()
            .extracting(VisitChargeSource.VisitCharge::sourceOrderId).isEqualTo(order.getId());
    }

    @Test
    void anImagingLineNamesItsOrderAndACancelledOrderIsNeverAsked() {
        ImagingOrderRepository repo = mock(ImagingOrderRepository.class);
        ImagingOrder order = new ImagingOrder();
        order.setId(UUID.randomUUID());
        order.setStudyType("Radiographie thoracique");
        when(repo.findByEncounterIdAndStatusNotIn(eq(encounter.getId()),
                argThat(excluded -> excluded.containsAll(CancelledOrderBilling.IMAGING_WITHDRAWN))))
            .thenReturn(List.of(order));

        assertThat(new ImagingOrderChargeSource(repo).charges(visit)).singleElement()
            .extracting(VisitChargeSource.VisitCharge::sourceOrderId).isEqualTo(order.getId());
    }
}
